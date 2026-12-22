#!/bin/bash
# Helper to make MCP tool calls. Posts to $MCP_URL (default http://localhost:8080/wikantik-admin-mcp).
# Usage: bin/mcp_call.sh <session_id> <tool_name> '<json_args>' [request_id]
#
# Sends one JSON-RPC `tools/call` and prints the raw response body (SSE or JSON) to stdout.
# <session_id> is the mcp-session-id from an earlier `initialize` call; the script does not
# perform the handshake. <json_args> is spliced in verbatim, so it must be valid JSON; <tool_name>
# is not escaped. request_id defaults to $RANDOM. The exit status is curl's (-s hides errors).
# No authentication header is sent. Changes nothing locally.
case "${1:-}" in -h|--help|"")
  sed -n '2,9p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
esac
SESSION="$1"
TOOL="$2"
ARGS="$3"
ID="${4:-$RANDOM}"

curl -s -X POST "${MCP_URL:-http://localhost:8080/wikantik-admin-mcp}" \
  -H "Content-Type: application/json" \
  -H "Accept: text/event-stream, application/json" \
  -H "mcp-session-id: $SESSION" \
  -d "{
    \"jsonrpc\": \"2.0\",
    \"id\": $ID,
    \"method\": \"tools/call\",
    \"params\": {
      \"name\": \"$TOOL\",
      \"arguments\": $ARGS
    }
  }"
