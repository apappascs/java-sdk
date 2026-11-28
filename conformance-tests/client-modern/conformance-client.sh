#!/bin/sh
#
# Runs the modern conformance client and records its exit code.
#
# The conformance suite ignores the client's exit code in the SEP-2640 verify scenarios
# (allowClientError), so a crashed client can still be reported as a pass. The CI step
# reads the file this script writes and fails unless the code is 0.
#
# Usage: RC_DIR=<dir> conformance-client.sh java -jar <client-modern jar> [args...]
# The suite sets MCP_CONFORMANCE_SCENARIO and appends the server URL to the arguments.
# The suite splits --command on spaces, so this has to be a script file, not an inline command,
# and the path of the script and of the jar must not contain a space.
#
# The client runs in the background and the script waits for it, instead of exec'ing it, because
# exec would leave nobody to write the exit code. It forwards SIGINT and SIGTERM to the client,
# so a harness timeout does not orphan the JVM, and waits until the client has exited, however many
# signals arrive; the exit code is then recorded as usual.

rc_file="${RC_DIR:?RC_DIR must name the directory for the exit code files}/${MCP_CONFORMANCE_SCENARIO:?MCP_CONFORMANCE_SCENARIO is set by the conformance suite}.rc"
[ "$#" -gt 0 ] || { echo "usage: conformance-client.sh <client command> [args...]" >&2; exit 2; }

rm -f "$rc_file"

# A background job of a non-interactive POSIX shell (dash, the /bin/sh of ubuntu-latest) gets /dev/null as
# stdin and ignores a plain <&0, so hand ours to the client through a spare descriptor. The HTTP client
# reads no stdin today; this keeps the wrapper transparent for one that does.
exec 3<&0
"$@" 0<&3 3<&- &
pid=$!
exec 3<&-
trap 'kill -TERM "$pid" 2>/dev/null' INT TERM

wait "$pid"
rc=$?
# wait returns early (rc > 128) when a trapped signal arrives, even a second one: keep waiting until the
# client is gone, so the code recorded is its own and no JVM is left behind
while kill -0 "$pid" 2>/dev/null; do
  wait "$pid"
  rc=$?
done

echo "$rc" > "$rc_file"
exit "$rc"
