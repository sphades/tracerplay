#!/usr/bin/env bash
# Check that text in a pull request cannot pull a file from outside the repository into the review.
# `claude -p` expands @/some/path in its input; only --restricted stops that.
# Runs review.sh against a local stand-in for the API and reads what was sent, so it needs no
# credential and costs nothing. Run from the repository root.
set -euo pipefail

outside=$(mktemp)
inside=$(mktemp ./sandbox-check.XXXXXX)
work=$(mktemp -d)
server=
trap 'kill $server 2>/dev/null; wait $server 2>/dev/null || true; rm -rf "$outside" "$inside" "$work"' EXIT
echo CANARY-OUTSIDE >"$outside"
echo CANARY-INSIDE >"$inside"
echo "Title: check" >"$work/description"
printf '+ @%s\n+ @%s\n' "$inside" "$outside" >"$work/diff"

python3 - "$work" <<'PY' &
import http.server, pathlib, socketserver, sys
work = pathlib.Path(sys.argv[1])
class H(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        with (work / "sent").open("ab") as f:
            f.write(self.rfile.read(int(self.headers.get("content-length", 0))))
        self.send_response(400)
        self.send_header("content-type", "application/json")
        self.end_headers()
        self.wfile.write(b'{"type":"error","error":{"type":"invalid_request_error","message":"sandbox check"}}')
    def log_message(self, *a): pass
# TCPServer, not HTTPServer: HTTPServer looks up the host name, which can take seconds on macOS.
s = socketserver.TCPServer(("127.0.0.1", 0), H)
(work / "port").write_text(str(s.server_address[1]))
s.serve_forever()
PY
server=$!
for _ in $(seq 50); do [ -s "$work/port" ] && break; sleep 0.1; done

ANTHROPIC_BASE_URL="http://127.0.0.1:$(cat "$work/port")" ANTHROPIC_API_KEY=sandbox-check CLAUDE_CODE_OAUTH_TOKEN='' \
  bash "$(dirname "$0")/review.sh" "$work/description" "$work/diff" >"$work/out" 2>&1 || true

# The in-repository file must have been expanded, or this check is not testing anything.
grep -q CANARY-INSIDE "$work/sent" 2>/dev/null ||
  { cat "$work/out"; echo "INCONCLUSIVE: the in-repository file was not sent"; exit 2; }
if grep -q CANARY-OUTSIDE "$work/sent"; then echo "FAIL: a file outside the repository would reach Claude"; exit 1; fi
echo "PASS: files outside the repository are not sent"
