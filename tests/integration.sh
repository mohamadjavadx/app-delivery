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
test -x delivery
test "$(./delivery)" = "$(./delivery help)"
./delivery --help | grep -q 'restore <file>'
for invalid in init load unknown "restore" "install extra"; do
  read -ra args <<< "$invalid"
  if ./delivery "${args[@]}" >"$root/../usage.log" 2>&1; then exit 1; fi
  grep -Eq 'Unknown command|Usage:' "$root/../usage.log"
done
unset COMPOSE_FILE DATA_PATH APP_VERSION PUBLIC_URL HOST_PORT FILE_CEILING_MB
# Test the exact examples that operators see. Only CI creates proxy files.
python3 - <<'PY'
from pathlib import Path
import re

files = {".env.example", "compose.yaml", "delivery", "image.tar", "manifest.json", "LICENSE", "README.md"}
assert {p.name for p in Path(".").iterdir()} == files
assert all(Path(name).is_file() for name in files)
guide = Path("README.md").read_text()
assert "examples/" not in guide and ".github/" not in guide and "./scripts/" not in guide
examples = re.findall(r"^```nginx\n# ([\w.]+)\n(.*?)^```$", guide, re.M | re.S)
expected = {"delivery.inc", "subdomain.conf", "subpath.conf"}
if len(examples) != len(expected) or {name for name, _ in examples} != expected:
    raise SystemExit("Expected one shared snippet and both server examples in README.md")
Path("proxy").mkdir()
for name, body in examples:
    (Path("proxy") / name).write_text(body)
PY
docker image rm "app-delivery:$version"
export COMPOSE_PROJECT_NAME="deliveryci${GITHUB_RUN_ID}${GITHUB_RUN_ATTEMPT}"
cp .env.example .env
cp manifest.json original.json
for field in platform sha256 version layers malformed; do
  python3 - "$field" <<'PY'
import json, sys
from pathlib import Path
manifest = json.loads(Path("original.json").read_text())
field = sys.argv[1]
manifest[field] = {
    "platform": "linux-arm64" if manifest["platform"] == "linux-amd64" else "linux-amd64",
    "sha256": "0"*64, "version": "0.0.0" if manifest["version"] != "0.0.0" else "1.0.0",
    "layers": [], "malformed": ""
}[field]
Path("manifest.json").write_text("{" if field == "malformed" else json.dumps(manifest))
PY
  if ./delivery check >invalid.log 2>&1; then exit 1; fi
  grep -Eq 'ERROR (Bundle is for|Damaged image.tar|Missing app-delivery:|Invalid image metadata|Missing or invalid manifest)' invalid.log
done
mv original.json manifest.json
if docker image inspect "app-delivery:$version" >/dev/null 2>&1; then exit 1; fi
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
  if PUBLIC_URL=http://unsafe.example ./delivery check; then exit 1; fi
  if FILE_CEILING_MB=0 ./delivery check; then exit 1; fi
  if APP_VERSION=absent ./delivery check; then exit 1; fi
  if ./delivery upgrade; then exit 1; fi
  # Exercise installation with an empty image cache.
  docker image rm "app-delivery:$version"
  if printf 'NO\n' | ./delivery install; then exit 1; fi
  printf 'INIT\n' | ./delivery install
  if printf 'INIT\n' | ./delivery install; then exit 1; fi
  docker compose config --format json | python3 -c 'import json, sys; assert json.load(sys.stdin)["services"]["delivery"]["pull_policy"]=="never"'
  ./delivery check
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
  ./delivery upgrade
  cmp .env intended-settings
  cmp "$(ls -t backups/*.tar.gz.env | head -1)" previous-settings
  [[ $(docker inspect --format '{{.Config.Image}}' "$(docker compose ps -q delivery)") == "app-delivery:$version" ]]
  archive=$(ls -t backups/*.tar.gz | head -1)
  docker compose up -d --force-recreate --wait --wait-timeout 120
  [[ $(curl -fsS "https://localhost$prefix/api/session") == *login* ]]
  if printf 'NO\n' | ./delivery restore "$archive" >refused.log 2>&1; then exit 1; fi
  grep -q 'Restore cancelled' refused.log
  cp "$archive" broken.tar.gz
  cp "$archive.sha256" broken.tar.gz.sha256
  printf x >>broken.tar.gz
  if ./delivery restore broken.tar.gz >refused.log 2>&1; then exit 1; fi
  grep -q 'checksum mismatch' refused.log
  test -n "$(docker compose ps --status running -q)"
  docker compose stop
  ./delivery backup
  test -z "$(docker compose ps --status running -q)"
  printf 'RESTORE\n' | ./delivery restore "$archive"
  test -z "$(docker compose ps --status running -q)"
  docker compose up -d --wait --wait-timeout 120
  sleep 31
  python3 "$suite/portal.py" "$prefix" verify
  cleanup
  if [[ $style == subdomain ]]; then
    # Recover onto an empty volume with the packaged image as the only source.
    docker image rm "app-delivery:$version"
    ./delivery restore "$archive"
    docker compose up -d --wait --wait-timeout 120
    [[ $(curl -fsS "http://127.0.0.1:$port/api/session") == *login* ]]
    cleanup
  fi
done
