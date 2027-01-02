#!/usr/bin/env bash
# What docker/proxy/Caddyfile believes about a caller's address (ICL-05), asked of the real, pinned Caddy: the tunnel
# connector names the reader, and nobody else can. Starts three small containers on a network of its own; skips
# without Docker, except in CI. About 10 s.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }
docker info >/dev/null 2>&1 || { [[ -z "${CI:-}" ]] || fail "no Docker"; echo "SKIP: no Docker"; exit 0; }

IMAGE="$(sed -n 's/^ *image: \(caddy:.*\)$/\1/p' docker-compose.bluegreen.yml)"
NET="wikantik-fwd-$$"
TMP="$(mktemp -d)"
cleanup() {
    docker rm -f "${NET}-proxy" "${NET}-wiki" "${NET}-caller" >/dev/null 2>&1 || true
    docker network rm "${NET}" >/dev/null 2>&1 || true
    rm -rf "${TMP}"
}
trap cleanup EXIT

# The wiki's stand-in: says it is ready, and echoes what the proxy passed on.
cat > "${TMP}/echo" <<'C'
{
	admin off
	auto_https off
}
:8080 {
	respond "ip={header.CF-Connecting-IP} xff={header.X-Forwarded-For} proto={header.X-Forwarded-Proto}"
}
C
chmod 755 "${TMP}"; chmod 644 "${TMP}/echo"
docker network create "${NET}" >/dev/null
docker run -d --name "${NET}-wiki" --network "${NET}" --network-alias wikantik-blue --network-alias wikantik-green \
    -v "${TMP}/echo:/etc/caddy/Caddyfile:ro" "${IMAGE}" >/dev/null
docker run -d --name "${NET}-caller" --network "${NET}" --entrypoint sleep "${IMAGE}" 300 >/dev/null
CALLER="$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "${NET}-caller")"

# proxy [CONNECTOR] — (re)starts the proxy with the repository's Caddyfile
proxy() {
    local setting=(); [[ $# == 0 ]] || setting=(-e "WIKANTIK_TUNNEL_CONNECTOR=$1")
    docker rm -f "${NET}-proxy" >/dev/null 2>&1 || true
    docker run -d --name "${NET}-proxy" --network "${NET}" --network-alias proxy "${setting[@]}" \
        -v "${PWD}/docker/proxy/Caddyfile:/etc/caddy/Caddyfile:ro" "${IMAGE}" >/dev/null
    for _ in $(seq 50); do
        docker exec "${NET}-caller" wget -q -T 2 -O /dev/null http://proxy:8080/ 2>/dev/null && return 0
        sleep 0.2
    done
    docker logs "${NET}-proxy" >&2; fail "the proxy does not answer (connector '${1-unset}')"
}
ask() { # ask [HEADER: VALUE ...]
    local args=(); for h in "$@"; do args+=(--header "$h"); done
    docker exec "${NET}-caller" wget -q -T 5 -O - "${args[@]}" http://proxy:8080/
}
FORGED=('CF-Connecting-IP: 203.0.113.9' 'X-Forwarded-For: 127.0.0.1' 'X-Forwarded-Proto: https')

proxy 192.0.2.50
got="$(ask "${FORGED[@]}")"
[[ "${got}" == "ip=${CALLER} xff=${CALLER} proto=http" ]] || fail "a caller that is not the connector was believed: ${got}"
ok "a caller beside the connector cannot name its own address or scheme"
got="$(ask)"
[[ "${got}" == "ip=${CALLER} "* ]] || fail "a caller that sends no header must arrive under its own address: ${got}"
ok "a caller that says nothing arrives under its own address, not the proxy's"
client="$(docker logs "${NET}-proxy" 2>&1 | grep '"logger":"http.log.access.wiki"' | tail -1 | jq -r .request.client_ip)"
[[ "${client}" == "${CALLER}" ]] || fail "the access log names ${client}, not ${CALLER}"
ok "the access log has the same address"

for connector in "${CALLER}" "192.0.2.50 ${CALLER}/32"; do
    proxy "${connector}"
    got="$(ask "${FORGED[@]}")"
    [[ "${got}" == "ip=203.0.113.9 "*" proto=https" ]] || fail "the connector (${connector}) was not believed: ${got}"
    ok "the connector names the reader and the scheme (setting: ${connector})"
done

# A host that took this Caddyfile but whose proxy container is older than the setting: a restart (a reboot) must not
# lose the front door or the readers' addresses.
proxy
got="$(ask "${FORGED[@]}")"
[[ "${got}" == "ip=203.0.113.9 "*" proto=https" ]] || fail "without the setting every private address is believed, as before: ${got}"
ok "a proxy container without the variable behaves as before"
