#!/usr/bin/env bash
# Tests for docker-compose.bluegreen.yml, docker/proxy/Caddyfile and the Dockerfile lease label.
# Uses `docker compose config` only — never starts a container. Hermetic like test-remote.sh:
# --project-directory points at a scratch dir with an empty .env, so the real .env is never read.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${REPO_ROOT}"
COMPOSE_TMP="$(mktemp -d)"
trap 'rm -rf "${COMPOSE_TMP}"' EXIT
: > "${COMPOSE_TMP}/.env"

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }
command -v jq >/dev/null || fail "jq is required"

BASE=(-f "${REPO_ROOT}/docker-compose.yml" -f "${REPO_ROOT}/docker-compose.prod.yml")
BG=("${BASE[@]}" -f "${REPO_ROOT}/docker-compose.bluegreen.yml")

# render <json|...> -- compose args...  (WIKANTIK_HOST_PORT may be exported by the caller)
render() {
    docker compose --project-directory "${COMPOSE_TMP}" "$@" config --format json 2>&1 \
        || fail "docker compose config rejected: $*"
}

base_json="$(render "${BASE[@]}")"
bg_json="$(render "${BG[@]}")"

# (d) base+prod alone: no proxy or slots, wikantik publishes 8080.
[[ "$(jq -r '.services | has("proxy") or has("wikantik-blue") or has("wikantik-green")' <<<"${base_json}")" == false ]] \
    || fail "base+prod must not define proxy or slots"
[[ "$(jq -r '.services.wikantik.ports[0].published' <<<"${base_json}")" == 8080 ]] \
    || fail "base+prod: wikantik must publish 8080"
ok "base+prod has no proxy/slots and wikantik publishes 8080"

# (d2) the backup sidecar never creates its host folder: when BACKUP_DIR sits on a disk that failed to mount
# (an fstab nofail entry leaves an empty mount point), Docker must refuse to start the sidecar rather than back up
# onto the system disk unseen; the stale-backup alert then reports it.
jq -e '[.services.backup.volumes[] | select(.target == "/backups")] | length == 1 and .[0].type == "bind" and .[0].bind.create_host_path == false' \
    <<<"${base_json}" >/dev/null || fail "backup's /backups bind must set create_host_path: false"
ok "backup sidecar refuses a missing BACKUP_DIR (create_host_path: false)"

# (d) with the overlay wikantik is single-profile only.
# Without --profile single compose leaves it out of the rendered config entirely.
[[ "$(jq -r '.services | has("wikantik")' <<<"${bg_json}")" == false ]] \
    || fail "overlay: wikantik must not start without --profile single"
single_json="$(render --profile single "${BG[@]}")"
[[ "$(jq -c '.services.wikantik.profiles' <<<"${single_json}")" == '["single"]' ]] \
    || fail "overlay: wikantik must have profiles [single]"
ok "wikantik is profile single with the overlay"

# (a) each slot equals prod wikantik after removing the allowed differences.
strip='del(.image, .build, .ports, .expose, .profiles, .container_name)
       | .volumes |= map(select(.target | IN("/var/wikantik/work", "/var/wikantik/logs", "/var/wikantik/profiling") | not))
       | .environment |= del(.JAVA_OPTS, .WIKANTIK_MIGRATIONS, .PROXY_ADDRESS)
       | .volumes |= sort_by(.target)'
prod_norm="$(jq -S ".services.wikantik | ${strip}" <<<"${base_json}")"
for slot in blue green; do
    svc="wikantik-${slot}"
    [[ "$(jq -r --arg s "${svc}" '.services | has($s)' <<<"${bg_json}")" == true ]] || fail "${svc} missing"
    slot_norm="$(jq -S ".services[\"${svc}\"] | ${strip}" <<<"${bg_json}")"
    [[ "${slot_norm}" == "${prod_norm}" ]] \
        || { diff <(echo "${prod_norm}") <(echo "${slot_norm}") >&2 || true; fail "${svc} drifted from prod wikantik"; }
    ok "${svc} equals prod wikantik apart from the allowed differences"

    # (b) lease settings
    [[ "$(jq -r --arg s "${svc}" '.services[$s].environment.JAVA_OPTS' <<<"${bg_json}")" \
        == "-Dwikantik.ha.mode=lease -Dwikantik.ha.holderId=${slot}" ]] || fail "${svc} JAVA_OPTS wrong"
    [[ "$(jq -r --arg s "${svc}" '.services[$s].environment.WIKANTIK_MIGRATIONS' <<<"${bg_json}")" == check ]] \
        || fail "${svc} WIKANTIK_MIGRATIONS must be check"
    [[ "$(jq -r --arg s "${svc}" '.services[$s].environment.PROXY_ADDRESS' <<<"${bg_json}")" == proxy ]] \
        || fail "${svc} must believe the proxy service only (PROXY_ADDRESS)"
    [[ "$(jq -r --arg s "${svc}" '.services[$s].image' <<<"${bg_json}")" == "wikantik:${slot}" ]] \
        || fail "${svc} image wrong"
    [[ "$(jq -r --arg s "${svc}" '.services[$s] | has("build")' <<<"${bg_json}")" == false ]] || fail "${svc} must not build"
    [[ "$(jq -c --arg s "${svc}" '.services[$s].expose' <<<"${bg_json}")" == '["8080"]' ]] || fail "${svc} must expose 8080"
    ok "${svc} lease settings, image and expose"

    # per-slot volumes, shared pages mount
    for v in work logs profiling; do
        jq -e --arg s "${svc}" --arg v "wikantik-${v}-${slot}" \
            '.services[$s].volumes | map(select(.source == $v or (.source // "" | endswith("_" + $v)))) | length == 1' \
            <<<"${bg_json}" >/dev/null || fail "${svc} missing own volume wikantik-${v}-${slot}"
    done
    ok "${svc} has its own work/logs/profiling volumes"
done
[[ "$(jq -r '[.services["wikantik-blue"], .services["wikantik-green"]] | map(.volumes[] | select(.target == "/var/wikantik/pages") | .source) | unique | length' <<<"${bg_json}")" == 1 ]] \
    || fail "slots must share one pages mount"
ok "slots share the pages bind mount"

# (b2) production's JAVA_OPTS (private clusters, noindex, collab flags...) survives in both slots, ahead of the
# slot's lease options; a shell-exported JAVA_OPTS is irrelevant to env_file but must not break the empty case.
JO_TMP="$(mktemp -d)"
trap 'rm -rf "${COMPOSE_TMP}" "${JO_TMP}"' EXIT
printf '%s\n' 'JAVA_OPTS=-Dwikantik.access.privateClusters=secretcl -Xmx1g' > "${JO_TMP}/.env"
jo_json="$(docker compose --project-directory "${JO_TMP}" "${BG[@]}" config --format json 2>&1)" \
    || fail "docker compose config rejected the JAVA_OPTS fixture"
for slot in blue green; do
    got="$(jq -r --arg s "wikantik-${slot}" '.services[$s].environment.JAVA_OPTS' <<<"${jo_json}")"
    want="-Dwikantik.access.privateClusters=secretcl -Xmx1g -Dwikantik.ha.mode=lease -Dwikantik.ha.holderId=${slot}"
    [[ "${got}" == "${want}" ]] || fail "wikantik-${slot} JAVA_OPTS with a .env JAVA_OPTS is '${got}', want '${want}'"
done
ok "slots keep the .env JAVA_OPTS and append their lease options"

# (c) only proxy publishes a host port.
published="$(jq -r '.services | to_entries[] | select(.value.ports != null) | .key' <<<"${bg_json}" | grep -v -e '^db$' -e '^proxy$' || true)"
[[ -z "${published}" ]] || fail "only proxy (and db) may publish ports, also: ${published}"
[[ "$(jq -r '.services.proxy.ports[0].published' <<<"${bg_json}")" == 8080 ]] || fail "proxy must publish 8080 by default"
alt="$(WIKANTIK_HOST_PORT=18080 render "${BG[@]}")"
[[ "$(jq -r '.services.proxy.ports[0].published' <<<"${alt}")" == 18080 ]] || fail "proxy must honour WIKANTIK_HOST_PORT"
ok "only proxy publishes the app port; WIKANTIK_HOST_PORT honoured"

# (e0) who may name the reader: the tunnel connector of .env; without the setting, as before it existed.
[[ "$(jq -r '.services.proxy.environment.WIKANTIK_TUNNEL_CONNECTOR' <<<"${bg_json}")" == private_ranges ]] \
    || fail "without WIKANTIK_TUNNEL_CONNECTOR the proxy must get private_ranges"
con="$(WIKANTIK_TUNNEL_CONNECTOR=192.0.2.50 render "${BG[@]}")"
[[ "$(jq -r '.services.proxy.environment.WIKANTIK_TUNNEL_CONNECTOR' <<<"${con}")" == 192.0.2.50 ]] \
    || fail "proxy must get WIKANTIK_TUNNEL_CONNECTOR"
ok "the proxy gets the tunnel connector's address"

# (e) proxy image pinned by tag and digest.
img="$(jq -r '.services.proxy.image' <<<"${bg_json}")"
[[ "${img}" =~ ^caddy:2\.[0-9]+\.[0-9]+-alpine@sha256:[0-9a-f]{64}$ ]] || fail "proxy image not pinned by tag and digest: ${img}"
[[ "$(jq -r '.services.proxy.restart' <<<"${bg_json}")" == always ]] || fail "proxy restart must be always"
ok "proxy image pinned: ${img}"
jq -e '.services.proxy.volumes | map(select(.target == "/var/log/caddy" and (.source == "wikantik-proxy-logs" or (.source // "" | endswith("_wikantik-proxy-logs"))))) | length == 1' \
    <<<"${bg_json}" >/dev/null || fail "proxy must keep its access log on the wikantik-proxy-logs volume at /var/log/caddy"
ok "proxy access log is on its own volume"

# (f) Dockerfile label.
grep -q '^LABEL com.wikantik.ha.lease-supported="true"' Dockerfile || fail "Dockerfile lacks the lease-supported label"
ok "Dockerfile carries the lease label"

# (g) Caddyfile directives.
CF=docker/proxy/Caddyfile
[[ -f "${CF}" ]] || fail "${CF} missing"
for d in 'admin off' 'auto_https off' 'trusted_proxies static {$WIKANTIK_TUNNEL_CONNECTOR:private_ranges}' 'header_up CF-Connecting-IP {client_ip}' ':8080 {' \
         'reverse_proxy wikantik-blue:8080 wikantik-green:8080' 'lb_policy first' 'health_uri /api/health/ready' \
         'health_interval 500ms' 'health_timeout 1s' 'health_fails 2' 'health_passes 2' 'health_status 200' 'lb_try_duration 60s' \
         'lb_try_interval 250ms' 'flush_interval -1' 'output file /var/log/caddy/access.log' 'format filter {' 'wrap json' \
         'log wiki {' 'output stdout' 'include http.log.access.wiki' 'log_skip /api/health*' \
         'client_ip_headers CF-Connecting-IP' 'exclude http.handlers.reverse_proxy.health_checker.active'; do
    grep -qF "${d}" "${CF}" || fail "Caddyfile lacks: ${d}"
done
ok "Caddyfile has every required directive"

# (g2) Access log fields (SA-41 W1, jakemon's site dashboard): both sinks drop the response headers, and neither
#      ever drops a request header jakemon reads (User-Agent, Referer) or SA-41 names (Cf-Ipcountry), nor the two
#      that join a proxy line to the audit row (X-Request-Id, the audit correlationId) and to Cloudflare (Cf-Ray).
[[ "$(grep -c 'resp_headers delete' "${CF}")" == 2 ]] || fail "both access-log sinks must drop resp_headers"
[[ "$(grep -c 'format filter {' "${CF}")" == 2 ]] || fail "both access-log sinks must use the field filter"
for kept in User-Agent Referer Cf-Ipcountry Cf-Ray X-Request-Id; do
    grep -qiE "request>headers>${kept} " "${CF}" && fail "the access log must keep request header ${kept}"
done
grep -qE 'request>(client_ip|method|host|uri) |[[:space:]](status|size|duration|upstream) delete' "${CF}" \
    && fail "the access log must keep client_ip, method, host, uri, status, size, duration and upstream"
ok "Caddyfile access log keeps the SA-41 fields and drops the response headers"
