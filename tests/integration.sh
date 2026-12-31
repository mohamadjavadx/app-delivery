#!/usr/bin/env bash
# Linux GitHub-hosted runners only. Never use the operator's Compose project.
set -euo pipefail
[[ $GITHUB_ACTIONS == true && $RUNNER_OS == Linux ]]
root=$(mktemp -d)
cp -r compose.yaml .env.example scripts nginx examples tests "$root/"
cd "$root"
unset COMPOSE_FILE DATA_PATH APP_VERSION PUBLIC_URL APP_IMAGE HOST_PORT FILE_CEILING_MB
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
  sed -e 's/^APP_VERSION=.*/APP_VERSION=ci/' -e 's/^APP_IMAGE=.*/APP_IMAGE=app-delivery/' \
    -e "s|^PUBLIC_URL=.*|PUBLIC_URL=https://localhost$prefix/|" \
    -e "s/^HOST_PORT=.*/HOST_PORT=$port/" -e "s|^DATA_PATH=.*|DATA_PATH=$data|" \
    -e 's/^FILE_CEILING_MB=.*/FILE_CEILING_MB=470/' .env.example >.env
  sed -i "s/127.0.0.1:8080/127.0.0.1:$port/" nginx/delivery.inc
  sed -E 's/(stage|builds)\.company\.com/localhost/' "nginx/$style.conf.example" >server.conf
  if PUBLIC_URL=http://unsafe.example ./scripts/check.sh; then exit 1; fi
  if FILE_CEILING_MB=0 ./scripts/check.sh; then exit 1; fi
  ./scripts/check.sh
  ./scripts/init.sh
  docker compose up -d --wait --wait-timeout 120
  ./scripts/check.sh
  docker run -d --name "$proxy" --network host \
    -v "$root/server.conf:/etc/nginx/conf.d/default.conf:ro" \
    -v "$root/tls:/etc/nginx/tls:ro" -v "$root/nginx:/etc/nginx/snippets:ro" nginx:stable-alpine
  curl --fail --silent --show-error --retry 10 --retry-connrefused "https://localhost$prefix/health"
  python3 tests/portal.py "$prefix" create
  ./scripts/backup.sh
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
  python3 tests/portal.py "$prefix" verify
  cleanup
done
