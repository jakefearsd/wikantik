#!/usr/bin/env bash
# Tells WikantikWork about a deployment that has finished, so its delivery figures are real. bin/deploy.sh calls it last;
# run it by hand for what a deploy could not say itself. Design: docs/superpowers/specs/2026-12-26-deployment-reporting-design.md
#
#   bin/report-deployment.sh --version V --outcome verified|failed --started TIME --finished TIME
#                            [--evidence TEXT] [--note TEXT] [--commit SHA --since TAG] [--fixes V]
#                            [--deployment ID] [--items KEY,KEY] [--environment E] [--product P]
#   bin/report-deployment.sh --resend                      send what could not be sent before
#   bin/report-deployment.sh --rolled-back V [--at TIME] [--note TEXT] [--environment E] [--product P]
#
#   --version     what was deployed; v0.2.0 is written 0.2.0
#   --started, --finished   ISO-8601 with a zone, e.g. 2026-12-26T10:05:00Z
#   --evidence    how it was checked; required with verified. --note: what went wrong, with failed
#   --commit, --since   the commit deployed and the last good version before it: the commits between them (no merges) are
#                 reported for lead time. When they cannot be told (no last good version, not an ancestor, more than
#                 2,000) they are left out, which means "not known", and it says so
#   --fixes       the version this one repairs. --deployment: an approved deployment that this report finishes
#
# Address and token: WORK_API_URL and WORK_API_TOKEN together, or else ~/.config/wikantikwork/report.env (KEY=VALUE lines, read as data,
# refused unless mode 600). WORK_REPORT_PRODUCT (either place) is the product's key, default wikantikwork. Without a
# token nothing is reported. The token is never an argument, never printed and never in a kept report.
# Either address (this one and On-Call's below) must be https, or http only to a private IP address, a name without a dot, or a
# name ending .lan, .internal, .local or .home.arpa (SA-131): a key is not sent in the clear to anywhere else.
# A report that cannot be sent is kept in ~/.local/state/wikantikwork/reports (mode 700), one file per report, and sent by the next
# run, oldest first; sending one twice does no harm. One the server refuses for what it says goes to refused/ there, with
# the reason, and is not sent again. WORK_REPORT_TIMEOUT: seconds for one answer (default 10); a run takes at most 3 times that (5 with On-Call set up).
#
# Wikantik On-Call: when ONCALL_CHANGE_URL (the full address, ending /in/change) and ONCALL_CHANGE_KEY (a wos_ key) are
# both set, in the environment or both in the same report.env, a report also tells On-Call that the version went live (or
# failed), so a responder sees it beside an alert: service is the product's key, id the report's id, at the finish time,
# outcome ok for verified, else failed (docs/superpowers/specs/2026-12-26-oncall-contract-design.md). It is sent after the
# report, whatever became of that. A change that could not be sent is kept in changes/ of the same folder and sent by the
# next run or --resend, oldest first (sending one twice does no harm: On-Call stores an id once); one On-Call refuses for
# what it says, or older than 7 days, is dropped with one line. It never changes the exit code. The key is never an
# argument, never printed and never in a kept change. Without the two settings nothing is sent or said.
#
# Exit codes: 0 reported (or nothing to do) · 1 not reported · 2 a mistake in the call
set -euo pipefail
set +x   # the token is only ever inside the program below, but nothing here is worth tracing either

[[ "${1:-}" != -h && "${1:-}" != --help ]] || { awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"; exit 0; }
command -v python3 >/dev/null || { echo "report-deployment: NOT REPORTED: python3 is not installed" >&2; exit 1; }
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# -I: no user site, no imports from the current folder.
exec python3 -I - "${ROOT}" "$@" <<'PY'
import argparse, datetime, fcntl, ipaddress, json, os, pathlib, re, signal, stat, subprocess, sys, time
import types, urllib.error, urllib.parse, urllib.request, uuid

ROOT = sys.argv[1]
MAX_COMMITS = 2000
VERSION = re.compile(r"[A-Za-z0-9._+-]{1,60}")
HTTP_RULE = ("must be https, or http only to a private IP address, a name without a dot, "
             "or a name ending .lan, .internal, .local or .home.arpa")
INSIDE_ENDINGS = (".lan", ".internal", ".local", ".home.arpa")


def address_checks(url):
    """(a plain http(s) address, and one a key may travel to): https to any host; http only inside (SA-131)."""
    try:
        u = urllib.parse.urlsplit(url)
        host = (u.hostname or "").lower()
        u.port   # a port that is not a number raises here
        good = u.scheme in ("http", "https") and host and not u.username and not u.query and not re.search(r"\s", url)
    except ValueError:
        return False, False
    if not good:
        return False, False
    if u.scheme == "https":
        return True, True
    try:
        ip = ipaddress.ip_address(host)
    except ValueError:
        ip = None
    if ip is not None:
        ip = getattr(ip, "ipv4_mapped", None) or ip
        if ip.version == 4:   # loopback and the three private ranges; never link-local, where cloud metadata is
            return True, any(ip in ipaddress.ip_network(n) for n in ("127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"))
        return True, ip.is_loopback or ip in ipaddress.ip_network("fc00::/7")
    if host.endswith(".") or re.fullmatch(r"[0-9.]+", host):   # a trailing dot; digits and dots are an address, however short
        return True, False
    if "." not in host:
        return True, host[0].isalpha()   # a bare number is an address
    return True, host.endswith(INSIDE_ENDINGS)


KEEP_STATUSES = {401, 403, 404, 408, 429}   # not (only) about the report itself: right later, once set up or up again


def say(text):
    print("report-deployment: " + text, flush=True)


class NotReported(Exception):
    """Why nothing could be sent; the text is shown."""


class Unanswered(Exception):
    """No answer worth the name: no connection, or none in time."""


# ---- the call ------------------------------------------------------------------------------------------------------
def version(text):
    text = re.sub(r"^v(?=[0-9])", "", text)
    if not VERSION.fullmatch(text):
        raise argparse.ArgumentTypeError("a version is 1 to 60 letters, digits, dots, plus signs, hyphens or underscores")
    return text


def moment(text):
    try:
        at = datetime.datetime.fromisoformat(text)
    except ValueError:
        at = None
    if at is None or at.tzinfo is None:
        raise argparse.ArgumentTypeError("a time is ISO-8601 with a zone, such as 2026-12-26T10:05:00Z")
    return at


def wire(at):
    return at.astimezone(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def parsed(argv):
    p = argparse.ArgumentParser(prog="report-deployment.sh", add_help=False, allow_abbrev=False)
    p.add_argument("--resend", action="store_true")
    p.add_argument("--rolled-back", type=version)
    p.add_argument("--at", type=moment)
    p.add_argument("--version", type=version)
    p.add_argument("--outcome", choices=("verified", "failed"))
    p.add_argument("--started", type=moment)
    p.add_argument("--finished", type=moment)
    for name in ("--evidence", "--note", "--commit", "--since", "--items", "--environment", "--product"):
        p.add_argument(name)
    p.add_argument("--fixes", type=version)
    p.add_argument("--deployment", type=int)
    a = p.parse_args(argv)
    if a.resend or a.rolled_back:
        if a.resend and a.rolled_back or a.version or a.outcome:
            p.error("--resend, --rolled-back and a report are three different calls")
        return a
    missing = [n for n in ("version", "outcome", "started", "finished") if getattr(a, n) is None]
    if missing:
        p.error("missing: " + ", ".join("--" + n for n in missing) + " (--help explains)")
    if a.finished < a.started:
        p.error("--finished is before --started")
    if a.outcome == "verified" and not (a.evidence or "").strip():
        p.error("--evidence is required with verified: how was it checked?")
    if a.deployment is not None and (a.fixes or a.items):
        p.error("--deployment finishes an approved deployment, whose request already said its items and what it fixes")
    return a


# ---- the settings ----------------------------------------------------------------------------------------------------
def from_file():
    path = pathlib.Path(os.environ.get("WORK_REPORT_ENV_FILE") or pathlib.Path.home() / ".config/wikantikwork/report.env")
    try:
        with open(path, encoding="utf-8") as f:
            if stat.S_IMODE(os.fstat(f.fileno()).st_mode) != 0o600:
                raise NotReported(f"{path} holds a token and must have mode 600 (chmod 600 {path})")
            lines = f.read().splitlines()
    except FileNotFoundError:
        return {}
    except (OSError, UnicodeDecodeError) as e:
        raise NotReported(f"{path} cannot be read ({type(e).__name__})") from None
    values = {}
    for line in lines:
        m = re.fullmatch(r"\s*(WORK_API_URL|WORK_API_TOKEN|WORK_REPORT_PRODUCT|ONCALL_CHANGE_URL|ONCALL_CHANGE_KEY)=(.*?)\s*", line)
        if m:
            value = m[2]
            values[m[1]] = value[1:-1] if len(value) > 1 and value[0] == value[-1] and value[0] in "'\"" else value
    return values


class Settings:
    def __init__(self):
        env = {k: os.environ.get(k) or "" for k in ("WORK_API_URL", "WORK_API_TOKEN", "WORK_REPORT_PRODUCT")}
        self.problem, found = None, {}
        if not env["WORK_API_TOKEN"]:   # address and token always come from the same place
            try:
                found = from_file()
            except NotReported as e:
                self.problem = str(e)
        else:
            found = env
        self.product = env["WORK_REPORT_PRODUCT"] or found.get("WORK_REPORT_PRODUCT") or "wikantikwork"
        self.token = found.get("WORK_API_TOKEN") or ""
        self.url = (found.get("WORK_API_URL") or "").rstrip("/")
        self.off = not self.problem and not self.token
        if self.problem or self.off:
            return
        good, inside = address_checks(self.url)
        if not good:
            self.problem = "WORK_API_URL is missing or not a plain http(s) address"
        elif not inside:
            self.problem = "WORK_API_URL " + HTTP_RULE
        elif not re.fullmatch(r"[\x21-\x7e]+", self.token):
            self.problem = "WORK_API_TOKEN is malformed (a space, a line break or a character that is not plain ASCII)"

    def oncall(self):
        """(address, key) of Wikantik On-Call's change intake, or None unless both are set in the same place."""
        url, key = (os.environ.get(n) or "" for n in ("ONCALL_CHANGE_URL", "ONCALL_CHANGE_KEY"))
        if not (url and key):
            try:
                found = from_file()
            except NotReported:   # the report has said what is wrong with the file, if it needed it
                return None
            url, key = found.get("ONCALL_CHANGE_URL") or "", found.get("ONCALL_CHANGE_KEY") or ""
        return (url, key) if url and key else None

    def require(self):
        if self.off:
            raise NotReported("no token is set")
        if self.problem:
            raise NotReported(self.problem)


# ---- the server --------------------------------------------------------------------------------------------------------
# Every request of one run says which program sends it, and carries one id that both products write on their log lines
# (trace.id), so a run can be followed from WikantikWork to On-Call. It is random and says nothing about the deployment.
TRACE = uuid.uuid4().hex
WHO = {"User-Agent": "wikantikwork-report-deployment", "X-Correlation-Id": TRACE,
       "traceparent": f"00-{TRACE}-{uuid.uuid4().hex[:15]}1-00"}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):   # the token goes to the address it was given for and nowhere else
        return None


class Server:
    def __init__(self, settings):
        self.s = settings
        self.opener = urllib.request.build_opener(NoRedirect)
        try:
            self.timeout = max(1, int(os.environ.get("WORK_REPORT_TIMEOUT") or 10))
        except ValueError:
            self.timeout = 10
        self.deadline = time.monotonic() + 3 * self.timeout

    def out_of_time(self):
        return time.monotonic() >= self.deadline

    def call(self, method, path, body=None):
        """(status, JSON or None). The time limit is for the whole answer, not for one byte of it."""
        headers = {"Authorization": "Bearer " + self.s.token, "Accept": "application/json", **WHO}
        data = None
        if body is not None:
            data, headers["Content-Type"] = json.dumps(body).encode(), "application/json"
        request = urllib.request.Request(self.s.url + path, data=data, headers=headers, method=method)

        def late(*_):
            raise TimeoutError
        signal.signal(signal.SIGALRM, late)
        signal.alarm(self.timeout)
        try:
            try:
                with self.opener.open(request, timeout=self.timeout) as r:
                    status, raw = r.status, r.read(5_000_000)
            except urllib.error.HTTPError as e:
                status, raw = e.code, e.read(100_000)
        except Exception as e:   # every way a connection fails; the type is enough to act on
            reason = getattr(e, "reason", None)
            raise Unanswered(f"no answer from {getattr(self.s, 'label', self.s.url)} "
                             f"({type(reason if isinstance(reason, Exception) else e).__name__})") from None
        finally:
            signal.alarm(0)
        try:
            return status, json.loads(raw)
        except ValueError:
            return status, None

    def words(self, status, answer):
        """What a refusal says, fit to print and to keep: one line, no control characters, never the token."""
        text = ""
        if isinstance(answer, dict) and isinstance(answer.get("message"), str):
            field = answer.get("field")
            text = ": " + (field + ": " if isinstance(field, str) else "") + answer["message"]
        for secret in (self.s.token, *getattr(self.s, "hide", ())):
            text = text.replace(secret, "***")
        return f"HTTP {status}" + "".join(c if c.isprintable() else " " for c in text)[:300]


# ---- the kept reports -----------------------------------------------------------------------------------------------------
class Kept:
    """A private folder with one file per report not sent yet, named for its reportId, and refused/ for those never to be sent."""

    def __init__(self):
        self.dir = pathlib.Path(os.environ.get("WORK_REPORT_STATE_DIR")
                                or pathlib.Path.home() / ".local/state/wikantikwork/reports")
        self.refused = self.dir / "refused"
        self.changes = self.dir / "changes"   # what Wikantik On-Call has not been told yet

    def make(self):
        for d in (self.refused, self.changes):
            d.mkdir(parents=True, exist_ok=True, mode=0o700)
        for d in (self.dir, self.refused, self.changes):
            d.chmod(0o700)

    def file(self, report_id):
        return self.dir / f"{report_id}.json"

    @staticmethod
    def write(path, content):
        tmp = path.with_suffix(f".tmp{os.getpid()}")
        with open(os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w", encoding="utf-8") as f:
            json.dump(content, f, indent=1)
            f.flush()
            os.fsync(f.fileno())
        tmp.rename(path)

    def waiting(self):
        """Oldest first: a fix is reported after what it fixes."""
        def age(p):
            try:
                return p.stat().st_mtime_ns
            except FileNotFoundError:
                return 0
        return sorted(self.dir.glob("*.json"), key=age)

    def waiting_changes(self):
        def age(p):
            try:
                return p.stat().st_mtime_ns
            except FileNotFoundError:
                return 0
        return sorted(self.changes.glob("*.json"), key=age)

    def aside(self, path, status, reason, report):
        self.write(self.refused / path.name, {"status": status, "reason": reason, "setAsideAt":
                   wire(datetime.datetime.now(datetime.timezone.utc)), "report": report})
        path.unlink(missing_ok=True)

    def aside_count(self):
        return len(list(self.refused.glob("*.json")))

    def locked(self, until):
        """One sender at a time, or two deploys would send the same reports. None when the other does not finish in time."""
        handle = open(os.open(self.dir / ".lock", os.O_WRONLY | os.O_CREAT, 0o600), "w")
        while True:
            try:
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
                return handle
            except BlockingIOError:
                if time.monotonic() >= until:
                    handle.close()
                    return None
                time.sleep(0.1)


def name_of(report):
    return f"{report.get('product')} {report.get('version')} ({report.get('outcome')})"


def flush(server, kept):
    """Sends what is kept, oldest first. Returns {file name: why it was not taken}."""
    problems = {}
    lock = kept.locked(server.deadline)
    if lock is None:
        return {p.name: "another run is still sending" for p in kept.waiting()}
    with lock:
        waiting = kept.waiting()
        for i, path in enumerate(waiting):
            if server.out_of_time():
                problems.update((p.name, "the server is too slow") for p in waiting[i:])
                break
            try:
                report = json.loads(path.read_text(encoding="utf-8"))
                if not isinstance(report, dict) or not report.get("reportId"):
                    raise ValueError
            except FileNotFoundError:
                continue
            except ValueError:
                kept.aside(path, None, "this file is not a report", None)
                say(f"{path.name} is not a report; set aside in {kept.refused}")
                continue
            try:
                status, answer = server.call("POST", "/api/work/deployments/report", report)
            except Unanswered as e:   # nobody is there: the others would only wait for the same silence
                problems.update((p.name, str(e)) for p in waiting[i:])
                break
            if status in (200, 201) and isinstance(answer, dict) and isinstance(answer.get("id"), int):
                path.unlink(missing_ok=True)
                say(f"reported {name_of(report)} as deployment {answer['id']}")
            elif 400 <= status < 500 and status not in KEEP_STATUSES:
                why = server.words(status, answer)
                kept.aside(path, status, why, report)
                problems[path.name] = f"the server refused it ({why}); it is set aside in {kept.refused} and will not be sent again"
            else:
                problems[path.name] = "the server answered " + (server.words(status, answer) if status >= 300
                                                                 else f"HTTP {status} with something that is not a deployment")
    return problems


# ---- the commits -------------------------------------------------------------------------------------------------------------
def git(*args):
    r = subprocess.run(["git", "-C", ROOT, *args], stdin=subprocess.DEVNULL, capture_output=True, text=True)
    return r.stdout if r.returncode == 0 else None


def commits(commit, since):
    """The commits deployed since the last good version, or None for "not known" (said here)."""
    def unknown(why):
        say(f"{why}: the commits are left out of the report")
    if not commit:
        return None
    if not since:
        return unknown("there is no last good version to count from")
    if since.startswith("-") or commit.startswith("-") or git("rev-parse", "--verify", "--quiet", since + "^{commit}") is None:
        return unknown(f"the last good version {since} is not a commit of this clone")
    if git("merge-base", "--is-ancestor", since, commit) is None:
        return unknown(f"the last good version {since} is not an ancestor of {commit[:12]}")
    listed = git("log", "--no-merges", "--format=%H %cI", f"{since}..{commit}")
    if listed is None:
        return unknown(f"git could not list {since}..{commit[:12]}")
    found = [line.split(" ", 1) for line in listed.splitlines()]
    if len(found) > MAX_COMMITS:
        return unknown(f"{len(found)} commits are more than one report takes ({MAX_COMMITS})")
    return [{"sha": sha, "committedAt": wire(datetime.datetime.fromisoformat(at))} for sha, at in found]


# ---- the three calls ----------------------------------------------------------------------------------------------------------
def report(a, settings, kept):
    report_id = str(uuid.uuid4())
    code = send_report(a, settings, kept, report_id)
    tell_oncall(a, settings, kept, report_id)
    return code


CHANGE_DAYS = 7   # a change older than this helps nobody answering an alert


def oncall_server(settings):
    """A Server for On-Call's change intake; None when it is not set up, or (said once) when its settings are malformed."""
    target = settings.oncall()
    if target is None:
        return None
    url, key = target
    good, inside = address_checks(url)
    if not good or not re.fullmatch(r"[\x21-\x7e]+", key):
        say("On-Call was not told of the change: ONCALL_CHANGE_URL or ONCALL_CHANGE_KEY is malformed")
        return None
    if not inside:
        say("On-Call was not told of the change: ONCALL_CHANGE_URL " + HTTP_RULE)
        return None
    server = Server(types.SimpleNamespace(url=url, token=key, label="On-Call", hide=(url,)))
    server.deadline = time.monotonic() + server.timeout   # kept changes wait for the next run, not for a slow On-Call
    return server


def tell_oncall(a, settings, kept, report_id):
    """Keeps the change, then sends what is kept. Never an exit code: a convenience for whoever answers an alert."""
    server = oncall_server(settings)
    if server is None:
        return
    body = {"service": a.product or settings.product, "version": a.version, "at": wire(a.finished),
            "outcome": "ok" if a.outcome == "verified" else "failed", "id": report_id,
            "environment": a.environment or "production"}
    try:
        kept.make()
        kept.write(kept.changes / f"{report_id}.json", body)
    except OSError as e:
        say(f"On-Call was not told of the change: {kept.changes} cannot be written ({type(e).__name__})")
        return
    flush_changes(server, kept)


def flush_changes(server, kept):
    """Sends the kept changes, oldest first. One On-Call refuses for what it says, or older than CHANGE_DAYS, is dropped."""
    lock = kept.locked(server.deadline)
    if lock is None:
        return
    with lock:
        waiting = kept.waiting_changes()
        for i, path in enumerate(waiting):
            try:
                body = json.loads(path.read_text(encoding="utf-8"))
                kept_at = path.stat().st_mtime
                if not isinstance(body, dict):
                    raise ValueError
            except FileNotFoundError:
                continue
            except ValueError:
                path.unlink(missing_ok=True)
                continue
            name = f"{body.get('service')} {body.get('version')} {body.get('outcome')}"
            if time.time() - kept_at > CHANGE_DAYS * 86400:
                path.unlink(missing_ok=True)
                say(f"On-Call was never told of {name}: it waited more than {CHANGE_DAYS} days and is no longer kept")
                continue
            if server.out_of_time():
                say(f"On-Call was not told of {len(waiting) - i} change(s) (it is too slow); kept in {kept.changes} for the next run")
                break
            try:
                status, answer = server.call("POST", "", body)
            except Unanswered as e:
                say(f"On-Call was not told of {len(waiting) - i} change(s) ({e}); kept in {kept.changes} for the next run")
                break
            if 200 <= status < 300:
                path.unlink(missing_ok=True)
                say(f"told On-Call: {name}")
            elif 400 <= status < 500 and status not in KEEP_STATUSES:
                path.unlink(missing_ok=True)
                say(f"On-Call refused the change {name} ({server.words(status, answer)}); it is not kept")
            else:
                say(f"On-Call was not told of {name} ({server.words(status, answer)}); kept in {kept.changes} for the next run")


def send_report(a, settings, kept, report_id):
    if settings.off:
        say("not reported: no token is set (docs/operations.md, \"Reporting deployments\")")
        return 1
    body = {"reportId": report_id, "product": a.product or settings.product, "version": a.version,
            "outcome": a.outcome, "startedAt": wire(a.started), "finishedAt": wire(a.finished)}
    for key, value in (("environment", a.environment), ("evidence", a.evidence if a.outcome == "verified" else None),
                       ("note", a.note if a.outcome == "failed" else None), ("fixesVersion", a.fixes), ("deployment", a.deployment),
                       ("items", [i.strip() for i in a.items.split(",") if i.strip()] if a.items else None),
                       ("commits", commits(a.commit, a.since))):
        if value is not None:
            body[key] = value
    # Kept first and sent from there: a run cut short loses nothing.
    try:
        kept.make()
        path = kept.file(body["reportId"])
        kept.write(path, body)
    except OSError as e:
        say(f"NOT REPORTED: {kept.dir} cannot be written ({type(e).__name__})")
        return 1
    try:
        settings.require()
        problems = flush(Server(settings), kept)
    except NotReported as e:
        problems = {path.name: str(e)}
    others = [n for n in problems if n != path.name and (kept.dir / n).exists()]
    if others:
        say(f"{len(others)} earlier report(s) could not be sent either and stay in {kept.dir}")
    mine = problems.get(path.name)
    if mine is None and not path.exists() and not (kept.refused / path.name).exists():
        return 0
    say(f"NOT REPORTED: {name_of(body)}: {mine or 'another run could not send it'}")
    if path.exists():
        say(f"it is kept in {kept.dir}; the next deploy sends it, or: bin/report-deployment.sh --resend")
    return 1


def resend(settings, kept):
    oncall = oncall_server(settings) if kept.changes.is_dir() and kept.waiting_changes() else None
    if oncall is not None:
        kept.make()
        flush_changes(oncall, kept)
    settings.require()
    if not kept.dir.is_dir() or not kept.waiting():
        say("nothing to send")
        problems = {}
    else:
        kept.make()
        problems = flush(Server(settings), kept)
        for name, why in problems.items():
            say(f"NOT REPORTED: {name}: {why}")
    if kept.aside_count():
        say(f"{kept.aside_count()} report(s) the server refused are set aside in {kept.refused}: read the reason, then delete them")
    return 1 if problems else 0


def rolled_back(a, settings, kept):
    settings.require()
    server = Server(settings)
    if kept.dir.is_dir() and kept.waiting():   # it may be about a deployment that is not reported yet
        flush(server, kept)
    product, environment = a.product or settings.product, a.environment or "production"
    query = urllib.parse.urlencode({"product": product, "limit": 100})
    status, answer = server.call("GET", "/api/work/deployments?" + query)
    rows = answer.get("deployments") if isinstance(answer, dict) else None
    if status != 200 or not isinstance(rows, list):
        raise NotReported("the server answered " + server.words(status, answer) + " when asked for the deployments")
    # The list is newest first.
    ran = [d for d in rows if isinstance(d, dict) and d.get("version") == a.rolled_back and d.get("environment") == environment
           and d.get("state") in ("verified", "failed", "rolled_back") and isinstance(d.get("id"), int)]
    if not ran:
        raise NotReported(f"no deployment of {product} {a.rolled_back} to {environment} is recorded that could be rolled back")
    if ran[0]["state"] == "rolled_back":
        say(f"deployment {ran[0]['id']} ({product} {a.rolled_back}) is already recorded as rolled back")
        return 0
    body = {k: v for k, v in (("note", a.note), ("at", wire(a.at) if a.at else None)) if v is not None}
    status, answer = server.call("POST", f"/api/work/deployments/{ran[0]['id']}/roll-back", body)
    if status != 200 or not isinstance(answer, dict):
        raise NotReported("the server answered " + server.words(status, answer))
    say(f"recorded: deployment {ran[0]['id']} ({product} {a.rolled_back}) was rolled back")
    return 0


def main():
    a = parsed(sys.argv[2:])
    settings, kept = Settings(), Kept()
    try:
        if a.rolled_back:
            return rolled_back(a, settings, kept)
        return resend(settings, kept) if a.resend else report(a, settings, kept)
    except (NotReported, Unanswered) as e:
        say(f"NOT REPORTED: {e}")
        return 1


sys.exit(main())
PY
