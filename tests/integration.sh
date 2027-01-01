#!/usr/bin/env bash
# Linux GitHub-hosted runners only. Never use the operator's Compose project.
set -euo pipefail
[[ $GITHUB_ACTIONS == true && $RUNNER_OS == Linux ]]
version=${1:?bundle version required}
suite=$PWD/tests
root=$(mktemp -d)
(cd dist && sha256sum -c *.sha256)
tar -xzf dist/*.tar.gz -C "$root"
root="$root/app-delivery"
cd "$root"
test ! -e .env && test ! -e src && test -x install.sh && test -x upgrade.sh
unset COMPOSE_FILE DATA_PATH APP_VERSION PUBLIC_URL HOST_PORT FILE_CEILING_MB
# Test the exact examples that operators see. Only CI creates proxy files.
test ! -e nginx
test ! -e docs
test "$(find . -name '*.md' -type f)" = "./README.md"
python3 - <<'PY'
from pathlib import Path
import re

guide = Path("README.md").read_text()
examples = re.findall(r"^```nginx\n# ([\w.]+)\n(.*?)^```$", guide, re.M | re.S)
expected = {"delivery.inc", "subdomain.conf", "subpath.conf"}
if len(examples) != len(expected) or {name for name, _ in examples} != expected:
    raise SystemExit("Expected one shared snippet and both server examples in README.md")
Path("proxy").mkdir()
for name, body in examples:
    (Path("proxy") / name).write_text(body)
PY
docker image rm "app-delivery:$version"
cp platform saved-platform
echo linux-wrong >platform
if ./scripts/load.sh; then exit 1; fi
mv saved-platform platform
mv image.tar.sha256 saved-checksum
echo corrupt >image.tar.sha256
if ./scripts/load.sh; then exit 1; fi
mv saved-checksum image.tar.sha256
if docker image inspect "app-delivery:$version" >/dev/null 2>&1; then exit 1; fi
export COMPOSE_PROJECT_NAME="deliveryci${GITHUB_RUN_ID}${GITHUB_RUN_ATTEMPT}"
proxy="$COMPOSE_PROJECT_NAME-nginx"
cleanup() {
  docker rm -f "$proxy" >/dev/null 2>&1 || true
  docker compose down --volumes >/dev/null 2>&1 || true
}
trap cleanup EXIT
mkdir tls
openssl req -x509 -nodes -newkey rsa:2048 -days 1 -subj '/CN=localhost' \
  -addext 'subjectAltName=DNS:localhost' -keyout tls/privkey.pem -out tls/fullchain.pem 2>/dev/null
export CURL_CA_BUNDLE="$root/tls/fullchain.pem"
for style in subdomain subpath; do
  prefix="" port=8080 data=delivery-data
  if [[ $style == subpath ]]; then
    prefix=/builds port=9090 data=./data
    sudo install -d -m 700 -o 10001 -g 10001 "$root/data"
  fi
  sed -e "s|^PUBLIC_URL=.*|PUBLIC_URL=https://localhost$prefix/|" \
    -e "s/^HOST_PORT=.*/HOST_PORT=$port/" -e "s|^DATA_PATH=.*|DATA_PATH=$data|" \
    -e 's/^FILE_CEILING_MB=.*/FILE_CEILING_MB=470/' .env.example >.env
  sed -i "s/127.0.0.1:8080/127.0.0.1:$port/" proxy/delivery.inc
  sed -E 's/(stage|builds)\.company\.com/localhost/' "proxy/$style.conf" >server.conf
  if PUBLIC_URL=http://unsafe.example ./scripts/check.sh; then exit 1; fi
  if FILE_CEILING_MB=0 ./scripts/check.sh; then exit 1; fi
  if APP_VERSION=absent ./scripts/check.sh; then exit 1; fi
  if ./upgrade.sh; then exit 1; fi
  if printf 'NO\n' | ./install.sh; then exit 1; fi
  printf 'INIT\n' | ./install.sh
  if printf 'INIT\n' | ./install.sh; then exit 1; fi
  docker compose config --format json | python3 -c 'import json, sys; assert json.load(sys.stdin)["services"]["delivery"]["pull_policy"]=="never"'
  ./scripts/check.sh
  docker run -d --name "$proxy" --network host \
    -v "$root/server.conf:/etc/nginx/conf.d/default.conf:ro" \
    -v "$root/tls:/etc/nginx/tls:ro" -v "$root/proxy:/etc/nginx/snippets:ro" nginx:stable-alpine
  curl --fail --silent --show-error --retry 10 --retry-connrefused "https://localhost$prefix/health"
  python3 "$suite/portal.py" "$prefix" create
  # Simulate an existing installation at a different local tag.
  cp .env intended-settings
  docker image tag "app-delivery:$version" app-delivery:previous
  sed -i 's/^APP_VERSION=.*/APP_VERSION=previous/' .env
  docker compose up -d --wait --wait-timeout 120
  cp .env previous-settings
  ./upgrade.sh
  cmp .env intended-settings
  cmp "$(ls -t backups/*.tar.gz.env | head -1)" previous-settings
  [[ $(docker inspect --format '{{.Config.Image}}' "$(docker compose ps -q delivery)") == "app-delivery:$version" ]]
  archive=$(ls -t backups/*.tar.gz | head -1)
  docker compose up -d --force-recreate --wait --wait-timeout 120
  [[ $(curl -fsS "https://localhost$prefix/api/session") == *login* ]]
  if printf 'NO\n' | ./scripts/restore.sh "$archive" >refused.log 2>&1; then exit 1; fi
  grep -q 'Restore cancelled' refused.log
  cp "$archive" broken.tar.gz
  cp "$archive.sha256" broken.tar.gz.sha256
  printf x >>broken.tar.gz
  if ./scripts/restore.sh broken.tar.gz >refused.log 2>&1; then exit 1; fi
  grep -q 'checksum mismatch' refused.log
  test -n "$(docker compose ps --status running -q)"
  docker compose stop
  ./scripts/backup.sh
  test -z "$(docker compose ps --status running -q)"
  printf 'RESTORE\n' | ./scripts/restore.sh "$archive"
  test -z "$(docker compose ps --status running -q)"
  docker compose up -d --wait --wait-timeout 120
  sleep 31
  python3 "$suite/portal.py" "$prefix" verify
  cleanup
done
