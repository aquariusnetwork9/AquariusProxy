#!/usr/bin/env bash
# Starts a native build in an empty folder and fails if it doesn't come up as the expected version.
# usage: native-smoke-test.sh <executable> <version tag>
set -euo pipefail
exe="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
tag="$2"
dir="$(mktemp -d)"
cd "$dir"
echo '{"client":{"server":{"address":"127.0.0.1"}},"server":{"bind":{"port":25999}}}' > config.json
"$exe" < <(exec sleep 100 2> /dev/null) > out.txt 2>&1 &
pid=$!
stop() {
  if [ -r "/proc/$pid/winpid" ]; then
    taskkill //F //PID "$(cat "/proc/$pid/winpid")" > /dev/null 2>&1 || true   # git bash can't kill a Windows program
  else
    kill "$pid" 2> /dev/null || true
  fi
}
trap stop EXIT
for _ in $(seq 90); do
  grep -q "AquariusProxy started!" out.txt && break
  sleep 1
done
cat out.txt
grep -q "Starting AquariusProxy-$tag" out.txt || { echo "FAIL: wrong version, expected $tag"; exit 1; }
grep -q "AquariusProxy started!" out.txt || { echo "FAIL: did not start"; exit 1; }
if grep -E "MissingReflectionRegistrationError|MissingResourceRegistrationError|MissingJNIRegistrationError|NoClassDefFoundError|UnsatisfiedLinkError|ExceptionInInitializerError" out.txt; then
  echo "FAIL: something is missing from the image"; exit 1
fi
echo "OK: $tag starts"
