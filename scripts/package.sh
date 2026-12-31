#!/usr/bin/env bash
# Build a source-free archive from one allowlist. No Docker or network required.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-}
if [[ -n $version && ! $version =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]; then
  echo "ERROR Expected a stable MAJOR.MINOR.PATCH version." >&2
  exit 1
fi
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
dir="$work/app-delivery"
mkdir -p "$dir"/{nginx,scripts,docs,examples} dist
cp compose.yaml LICENSE "$dir/"
sed "s/^APP_VERSION=.*/APP_VERSION=$version/" .env.example >"$dir/.env.example"
sed 's|](operations.md)|](docs/operations.md)|g' docs/deployment.md >"$dir/README.md"
cp docs/operations.md "$dir/docs/"
cp nginx/{delivery.inc,subdomain.conf.example,subpath.conf.example} "$dir/nginx/"
cp scripts/{init.sh,check.sh,backup.sh,restore.sh,ops.py} "$dir/scripts/"
cp examples/{gitlab-ci.yml,upload.sh} "$dir/examples/"
chmod 755 "$dir"/scripts/*.sh
file="app-delivery-deployment-${version:-unreleased}.tar.gz"
tar -C "$work" -czf "dist/$file" app-delivery
(cd dist && sha256sum "$file" >"$file.sha256")
echo "Created dist/$file"
