#!/usr/bin/env bash
# Export one native Linux image and only the files needed by operators.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-}
if [[ ! $version =~ ^((0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)|sha-[a-f0-9]{12}(-[0-9]+\.[0-9]+)?)$ ]]; then
  echo "ERROR Expected MAJOR.MINOR.PATCH or sha-<12 hex characters>[-run.attempt]." >&2
  exit 1
fi
image="app-delivery:$version"
arch=$(docker image inspect --format '{{.Os}}-{{.Architecture}}' "$image")
[[ $arch == linux-amd64 || $arch == linux-arm64 ]] || { echo "ERROR Unsupported platform $arch" >&2; exit 1; }
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
dir="$work/app-delivery"
mkdir -p "$dir"/{nginx,scripts,docs,examples} dist
cp compose.yaml LICENSE install.sh upgrade.sh "$dir/"
sed "s/^APP_VERSION=.*/APP_VERSION=$version/" .env.example >"$dir/.env.example"
sed 's|](operations.md)|](docs/operations.md)|g' docs/deployment.md >"$dir/README.md"
cp docs/operations.md "$dir/docs/"
cp nginx/{delivery.inc,subdomain.conf.example,subpath.conf.example} "$dir/nginx/"
cp scripts/{init.sh,check.sh,backup.sh,restore.sh,load.sh,ops.py} "$dir/scripts/"
cp examples/{gitlab-ci.yml,upload.sh} "$dir/examples/"
chmod 755 "$dir"/*.sh "$dir"/scripts/*.sh
docker image inspect --format '{{json .RootFS.Layers}}' "$image" >"$dir/layers.json"
docker image save -o "$dir/image.tar" "$image"
(cd "$dir" && sha256sum image.tar >image.tar.sha256)
echo "$arch" >"$dir/platform"
file="app-delivery-$version-$arch.tar.gz"
tar -C "$work" -czf "dist/$file" app-delivery
(cd dist && sha256sum "$file" >"$file.sha256")
echo "Created dist/$file"
