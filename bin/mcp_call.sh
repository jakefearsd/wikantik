#!/bin/bash
# Helper to make MCP tool calls. Posts to $MCP_URL (default http://localhost:8080/wikantik-admin-mcp).
# Usage: bin/mcp_call.sh <session_id> <tool_name> '<json_args>' [request_id]
#
# Sends one JSON-RPC `tools/call` and prints the raw response body (SSE or JSON) to stdout.
# <session_id> is the mcp-session-id from an earlier `initialize` call; the script does not
# perform the handshake. <json_args> must be valid JSON and request_id a JSON value (default $RANDOM);
# <tool_name> is escaped as a JSON string. Needs jq; exit 2 when it is missing or an argument is not valid JSON,
# otherwise curl's status (-s hides errors).
# No authentication header is sent. Changes nothing locally.
case "${1:-}" in -h|--help|"")
  sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
esac
SESSION="$1"
TOOL="$2"
ARGS="$3"
ID="${4:-$RANDOM}"

command -v jq >/dev/null || { echo "mcp_call.sh: jq is required to build the request" >&2; exit 2; }
BODY="$(jq -nc --arg tool "$TOOL" --argjson args "$ARGS" --argjson id "$ID" \
  '{jsonrpc:"2.0", id:$id, method:"tools/call", params:{name:$tool, arguments:$args}}')" || exit 2

curl -s -X POST "${MCP_URL:-http://localhost:8080/wikantik-admin-mcp}" \
  -H "Content-Type: application/json" \
  -H "Accept: text/event-stream, application/json" \
  -H "mcp-session-id: $SESSION" \
  -d "$BODY"
