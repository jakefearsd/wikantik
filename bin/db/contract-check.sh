#!/usr/bin/env bash
# Wikantik migration contract check ("expand, then contract").
#
# Two app versions share one database during a release, so a migration that
# drops, renames or tightens something must say which released version had
# already stopped depending on the old shape. Such a migration is called
# "contracting" and carries a header line anywhere in the file:
#
#   -- contract-since: X.Y.Z
#
# X.Y.Z must be a tagged release (vX.Y.Z) older than the version being built.
#
# Usage:
#   contract-check.sh classify FILE [--new-tables FILE]
#       One line "KIND<TAB>statement" per contracting statement; exit 0.
#   contract-check.sh since FILE
#       The version named in FILE's contract-since header, or nothing.
#   contract-check.sh verify DIR
#       The build rule over V100 and later in DIR (a git checkout with
#       release tags, pom.xml at the top). Exit 1 listing each violation. A
#       migration already in the latest release tag was judged before that
#       release and may not be edited, so it is not judged again.
#   contract-check.sh against VERSION DIR VERSIONS_FILE [deploy|rollback]
#       VERSIONS_FILE lists migration names, one per line (as
#       `migrate.sh --pending` prints them). Exit 1 if a listed migration
#       carrying a header names a release newer than VERSION. VERSION
#       "unknown" exits 1 if any listed migration carries a header. The last
#       word only chooses the message: deploy (default; the list is pending,
#       VERSION is running, "deploy X.Y.Z first") or rollback (the list is
#       applied, VERSION is about to run). A listed migration that is not in
#       DIR is ignored: ask `carries` first when the list is the applied one.
#   contract-check.sh carries DIR VERSIONS_FILE
#       Exit 4, naming each, if VERSIONS_FILE lists a migration at V100 or
#       later that is not in DIR: DIR cannot judge that database. A missing
#       migration below V100 never matters.
#   contract-check.sh --help
#
# Kinds: DROP_TABLE DROP_OBJECT DROP_COLUMN RENAME TYPE_CHANGE SET_NOT_NULL
#        NOT_NULL_NO_DEFAULT CONSTRAINT UNIQUE_INDEX
#
# What the classifier sees: comments and quoted strings are removed, then
# statements are matched ignoring case and line breaks. The bodies of
# DO $$ ... $$ blocks and function bodies are classified like any other text.
# Dynamic SQL inside a quoted string (EXECUTE 'DROP TABLE ...') is OUTSIDE
# what it sees: put the header on such a migration yourself.
# An unterminated string, quoted identifier, comment or dollar quote is an
# error (classify exits 2, verify reports a violation), never a clean result.
# DROP_OBJECT covers DROP VIEW, MATERIALIZED VIEW, SCHEMA, SEQUENCE, FUNCTION
# and TYPE; DROP INDEX, DROP TRIGGER, REVOKE and DROP CONSTRAINT are not
# contracting. ADD EXCLUDE counts as CONSTRAINT.
# CONSTRAINT and UNIQUE_INDEX do not apply to a table created in the same
# file or in a migration absent from the latest release tag (nothing old can
# write it). An ADD COLUMN with an inline UNIQUE, PRIMARY KEY or REFERENCES
# counts as CONSTRAINT only when it has a DEFAULT (an older writer then
# repeats the default); an inline CHECK always counts. Without those, an
# older writer leaves the new column NULL and cannot violate it.
#
# Portable on purpose: this script is copied into the image with bin/db, so
# classify, since, against and carries use only bash and POSIX awk/sed (mawk works).
# Only verify uses git.

set -euo pipefail

usage() { sed -n '2,/^set -euo/p' "$0" | sed '$d' | sed 's/^# \{0,1\}//'; }

die() { echo "contract-check: $*" >&2; exit 2; }

VERSION_RE='^[0-9]+\.[0-9]+\.[0-9]+$'

# version_gt A B: true when A is numerically newer than B.
version_gt() {
    local IFS=.; local -a a b; read -ra a <<<"$1"; read -ra b <<<"$2"
    local i
    for i in 0 1 2; do
        if (( 10#${a[i]:-0} > 10#${b[i]:-0} )); then return 0; fi
        if (( 10#${a[i]:-0} < 10#${b[i]:-0} )); then return 1; fi
    done
    return 1
}

# The classifier. mode=classify prints KIND<TAB>statement; mode=tables prints
# the tables the file creates. nt= names a file of new-table names.
AWK_PROGRAM='
function norm(x) { gsub(/"/, "", x); sub(/^.*\./, "", x); return tolower(x) }
function emit(k) { print k "\t" substr(orig[si], 1, 160) }
function exempt(x) { return (x in created) || (x in newt) }
{ buf = buf $0 "\n" }
END {
    if (nt != "") { while ((getline line < nt) > 0) { sub(/[ \t\r]+$/, "", line); if (line != "") newt[tolower(line)] = 1 } }
    n = length(buf); out = ""; i = 1; state = 0; depth = 0
    while (i <= n) {
        c = substr(buf, i, 1); c2 = substr(buf, i, 2)
        if (state == 0) {
            if (c2 == "--") { state = 1; i += 2; out = out " "; continue }
            if (c2 == "/*") { state = 2; depth = 1; i += 2; out = out " "; continue }
            if (c == "\047") {
                pc = substr(buf, i - 1, 1); pc2 = substr(buf, i - 2, 1)
                esc = (pc ~ /[Ee]/ && pc2 !~ /[A-Za-z0-9_$]/)
                state = 3; i++; out = out " \047\047 "; continue
            }
            if (c == "\"") { state = 4; i++; out = out c; continue }
            if (c == "$") {
                rest = substr(buf, i, 64)
                if (match(rest, /^\$([A-Za-z_][A-Za-z_0-9]*)?\$/)) {
                    tag = substr(rest, 1, RLENGTH)
                    if (dsp > 0 && dstack[dsp] == tag) dsp--
                    else dstack[++dsp] = tag
                    i += RLENGTH; out = out " "; continue
                }
            }
            if (c == ";") out = out "\n"
            else if (c == "\n" || c == "\t" || c == "\r") out = out " "
            else if (c == "(" || c == ")" || c == ",") out = out " " c " "
            else out = out c
            i++
        } else if (state == 1) {
            if (c == "\n") state = 0
            i++
        } else if (state == 2) {
            if (c2 == "/*") { depth++; i += 2 }
            else if (c2 == "*/") { depth--; i += 2; if (depth == 0) state = 0 }
            else i++
        } else if (state == 4) {
            if (c2 == "\"\"") { out = out "\"\""; i += 2 }
            else {
                if (c == "\"") state = 0
                if (c == " " || c == ";" || c == "(" || c == ")" || c == "," || c == "\t" || c == "\n" || c == "\r") out = out "_"
                else out = out c
                i++
            }
        } else {
            if (esc && c == "\\") i += 2
            else if (c2 == "\047\047") i += 2
            else { if (c == "\047") state = 0; i++ }
        }
    }
    if (state == 2 || state == 3 || state == 4 || dsp > 0) {
        what = (state == 2) ? "comment" : (state == 3) ? "string" : (state == 4) ? "quoted identifier" : "dollar quote"
        print "contract-check: unterminated " what " at end of file" > "/dev/stderr"
        exit 2
    }
    ns = split(out, raw, "\n"); cnt = 0
    for (k = 1; k <= ns; k++) {
        s = raw[k]; gsub(/[ ]+/, " ", s); sub(/^ /, "", s); sub(/ $/, "", s)
        if (s == "") continue
        cnt++; orig[cnt] = s; up[cnt] = toupper(s)
    }
    # pass 1: tables created in this file
    for (si = 1; si <= cnt; si++) {
        m = split(up[si], t, " ")
        for (k = 1; k <= m; k++) if (t[k] == "CREATE") {
            j = k + 1
            while (j <= m && (t[j] == "GLOBAL" || t[j] == "LOCAL" || t[j] == "TEMP" || t[j] == "TEMPORARY" || t[j] == "UNLOGGED")) j++
            if (t[j] != "TABLE") continue
            j++
            if (t[j] == "IF" && t[j+1] == "NOT" && t[j+2] == "EXISTS") j += 3
            created[norm(t[j])] = 1
        }
    }
    if (mode == "tables") { for (x in created) print x; exit 0 }
    # pass 2: classify
    for (si = 1; si <= cnt; si++) {
        m = split(up[si], t, " ")
        hasAlter = 0; hasRename = 0; pAT = 0
        for (k = 1; k <= m; k++) if (t[k] == "ALTER" && t[k+1] == "TABLE") { pAT = k; break }
        for (k = 1; k <= m; k++) {
            if (t[k] == "DROP" && t[k+1] == "TABLE") emit("DROP_TABLE")
            if (t[k] == "DROP" && !(pAT && k > pAT) && (t[k+1] == "VIEW" || t[k+1] == "SCHEMA" || t[k+1] == "SEQUENCE" || t[k+1] == "FUNCTION" || t[k+1] == "TYPE" || (t[k+1] == "MATERIALIZED" && t[k+2] == "VIEW"))) emit("DROP_OBJECT")
            if (t[k] == "ALTER") hasAlter = 1
            if (t[k] == "RENAME") hasRename = 1
            if (t[k] == "CREATE" && t[k+1] == "UNIQUE" && t[k+2] == "INDEX") {
                j = k + 3
                while (j <= m && t[j] != "ON") j++
                j++; if (t[j] == "ONLY") j++
                if (!exempt(norm(t[j]))) emit("UNIQUE_INDEX")
            }
        }
        if (hasAlter && hasRename) emit("RENAME")
        if (!pAT) continue
        j = pAT + 2
        if (t[j] == "IF" && t[j+1] == "EXISTS") j += 2
        if (t[j] == "ONLY") j++
        tbl = norm(t[j]); j++
        if (t[j] == "*") j++
        # split the actions at top-level commas
        na = 1; ast[1] = j; d = 0
        for (k = j; k <= m; k++) {
            if (t[k] == "(") d++
            else if (t[k] == ")") d--
            else if (t[k] == "," && d == 0) { aen[na] = k - 1; na++; ast[na] = k + 1 }
        }
        aen[na] = m
        for (a = 1; a <= na; a++) {
            s0 = ast[a]; e0 = aen[a]
            if (s0 > e0) continue
            A = " "; for (k = s0; k <= e0; k++) A = A t[k] " "
            f = t[s0]
            if (f == "DROP") {
                if (t[s0+1] != "CONSTRAINT") emit("DROP_COLUMN")
            } else if (f == "ALTER") {
                p = s0 + 1; if (t[p] == "COLUMN") p++
                q = p + 1
                if (t[q] == "SET" && t[q+1] == "DATA") q += 2
                if (t[q] == "TYPE") emit("TYPE_CHANGE")
                else if (t[q] == "SET" && t[q+1] == "NOT" && t[q+2] == "NULL") emit("SET_NOT_NULL")
            } else if (f == "ADD") {
                p = s0 + 1
                if (t[p] == "COLUMN") p++
                if (t[p] == "IF" && t[p+1] == "NOT" && t[p+2] == "EXISTS") p += 3
                w = t[p]
                if (t[s0+1] == "CONSTRAINT" || w == "CHECK" || w == "UNIQUE" || w == "FOREIGN" || w == "PRIMARY" || w == "EXCLUDE") {
                    if (!exempt(tbl)) emit("CONSTRAINT")
                } else {
                    # DEFAULT NULL is no default; a serial column brings its own (nextval).
                    hasDef = (A ~ / DEFAULT / && A !~ / DEFAULT NULL(::[^ ]+)? /)
                    hasGen = (A ~ / GENERATED / || t[p+1] ~ /^(SMALL|BIG)?SERIAL[248]?$/)
                    if (A ~ / NOT NULL / && !hasDef && !hasGen) emit("NOT_NULL_NO_DEFAULT")
                    if (!exempt(tbl) && ((A ~ / CHECK /) || (hasDef && ((A ~ / UNIQUE /) || (A ~ / PRIMARY KEY /) || (A ~ / REFERENCES /))))) emit("CONSTRAINT")
                }
            }
        }
    }
}
'

cmd_classify() {
    local file="" nt=""
    while (( $# )); do
        case "$1" in
            --new-tables) [[ $# -ge 2 ]] || die "--new-tables needs a file"; nt="$2"; shift 2 ;;
            *) [[ -z "$file" ]] || die "classify: unexpected argument $1"; file="$1"; shift ;;
        esac
    done
    [[ -n "$file" && -f "$file" ]] || die "classify: no such file: ${file:-<none>}"
    [[ -z "$nt" || -f "$nt" ]] || die "classify: no such file: $nt"
    awk -v mode=classify -v nt="$nt" "$AWK_PROGRAM" "$file"
}

cmd_tables() { awk -v mode=tables "$AWK_PROGRAM" "$1"; }

cmd_since() {
    [[ $# -eq 1 && -f "$1" ]] || die "since: no such file: ${1:-<none>}"
    awk '
        /^[ \t]*--[ \t]*contract-since:/ {
            v = $0; sub(/^[^:]*:/, "", v); gsub(/^[ \t]+|[ \t\r]+$/, "", v)
            print v; exit
        }' "$1"
}

cmd_against() {
    [[ $# -eq 3 || $# -eq 4 ]] || die "against: usage: against VERSION DIR VERSIONS_FILE [deploy|rollback]"
    local running="$1" dir="$2" list="$3" mode="${4:-deploy}" name file since bad=0
    [[ "$mode" == deploy || "$mode" == rollback ]] || die "against: unknown mode: $mode"
    [[ -f "$list" ]] || die "against: no such file: $list"
    while IFS= read -r name || [[ -n "$name" ]]; do
        name="${name%$'\r'}"; name="${name%.sql}"
        [[ -n "$name" ]] || continue
        file="$dir/$name.sql"
        [[ -f "$file" ]] || continue
        since="$(cmd_since "$file")"
        [[ -n "$since" ]] || continue
        if [[ "$running" == "unknown" || ! "$running" =~ $VERSION_RE ]]; then
            if [[ "$mode" == rollback ]]; then
                echo "$name is applied and needs $since or newer, but the version to run is unknown ('$running')" >&2
            else
                echo "$name needs contract-since $since but the running version is unknown ('$running')" >&2
            fi
            bad=1
        elif [[ ! "$since" =~ $VERSION_RE ]]; then
            echo "$name has a malformed contract-since header: $since" >&2
            bad=1
        elif version_gt "$since" "$running"; then
            if [[ "$mode" == rollback ]]; then
                echo "$name is applied and needs $since or newer: $running cannot run on this schema" >&2
            else
                echo "$name needs $since but $running is running: deploy $since first" >&2
            fi
            bad=1
        fi
    done < "$list"
    return "$bad"
}

cmd_carries() {
    [[ $# -eq 2 ]] || die "carries: usage: carries DIR VERSIONS_FILE"
    local dir="$1" list="$2" name missing=0
    [[ -d "$dir" ]] || die "carries: no such directory: $dir"
    [[ -f "$list" ]] || die "carries: no such file: $list"
    while IFS= read -r name || [[ -n "$name" ]]; do
        name="${name%$'\r'}"; name="${name%.sql}"
        [[ "$name" =~ ^V([0-9]+)__ ]] || continue
        (( 10#${BASH_REMATCH[1]} >= 100 )) || continue
        if [[ ! -f "$dir/$name.sql" ]]; then
            echo "$name is applied but is not among the migrations here" >&2
            missing=1
        fi
    done < "$list"
    (( missing == 0 )) || return 4
}

cmd_verify() {
    [[ $# -eq 1 && -d "$1" ]] || die "verify: no such directory: ${1:-<none>}"
    local dir="$1" root prefix pom projver tags tag latest="" f base num bad=0
    root="$(git -C "$dir" rev-parse --show-toplevel)" || die "verify: $dir is not in a git checkout"
    prefix="$(git -C "$dir" rev-parse --show-prefix)"
    pom="$root/pom.xml"
    [[ -f "$pom" ]] || die "verify: no pom.xml at $root"
    projver="$(awk '
        /<parent>/ { inp = 1 }
        /<\/parent>/ { inp = 0; next }
        !inp && match($0, /<version>[^<]+<\/version>/) {
            v = substr($0, RSTART + 9, RLENGTH - 19); print v; exit
        }' "$pom")"
    projver="${projver%%-*}"
    [[ "$projver" =~ $VERSION_RE ]] || die "verify: cannot read the project version from $pom"

    tags=" "
    while IFS= read -r tag; do
        [[ "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || continue
        tags+="${tag#v} "
        if [[ -z "$latest" ]] || version_gt "${tag#v}" "$latest"; then latest="${tag#v}"; fi
    done < <(git -C "$root" tag -l 'v*')
    if [[ -z "$latest" ]]; then
        echo "no release tags; fetch tags first" >&2
        return 1
    fi

    # Tables created by migrations that are not in the latest tag are new.
    local nt tracked
    nt="$(mktemp)"; trap 'rm -f "$nt"' RETURN
    tracked="$(git -C "$root" ls-tree --name-only "v$latest" -- "$prefix" | sed 's|.*/||')"
    for f in "$dir"/V*.sql; do
        [[ -f "$f" ]] || continue
        base="$(basename "$f")"
        if ! grep -qxF "$base" <<<"$tracked"; then cmd_tables "$f" >> "$nt" 2>/dev/null || true; fi  # an unparseable file is reported by the classify pass below
    done

    for f in "$dir"/V*.sql; do
        [[ -f "$f" ]] || continue
        base="$(basename "$f")"
        [[ "$base" =~ ^V([0-9]+)__ ]] || continue
        num=$((10#${BASH_REMATCH[1]}))
        (( num >= 100 )) || continue
        if grep -qxF "$base" <<<"$tracked"; then continue; fi   # released; see verify in --help
        local kinds since classified
        if ! classified="$(cmd_classify "$f" --new-tables "$nt" 2>&1)"; then
            echo "$base: cannot be classified: $classified" >&2
            bad=1
            continue
        fi
        kinds="$(printf '%s\n' "$classified" | cut -f1 | sort -u | paste -sd' ' -)"
        since="$(cmd_since "$f")"
        if [[ -n "$kinds" && -z "$since" ]]; then
            echo "$base: contracting ($kinds) without a '-- contract-since: X.Y.Z' header" >&2
            bad=1
        fi
        if [[ -n "$since" ]]; then
            if [[ ! "$since" =~ $VERSION_RE ]]; then
                echo "$base: malformed contract-since header: '$since'" >&2
                bad=1
            elif [[ "$tags" != *" $since "* ]] || ! version_gt "$projver" "$since"; then
                echo "$base: contract-since $since is not a released version (tagged and older than $projver)" >&2
                bad=1
            fi
        fi
    done
    return "$bad"
}

case "${1:-}" in
    -h|--help|help|"") usage; [[ -n "${1:-}" ]] && exit 0 || exit 2 ;;
    classify) shift; cmd_classify "$@" ;;
    since) shift; cmd_since "$@" ;;
    verify) shift; cmd_verify "$@" ;;
    against) shift; cmd_against "$@" ;;
    carries) shift; cmd_carries "$@" ;;
    *) die "unknown command: $1 (try --help)" ;;
esac
