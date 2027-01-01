#!/usr/bin/env bash
# Export one native Linux image and only the files needed by operators.
set -euo pipefail
cd "$(dirname "$0")/../.."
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
mkdir -p "$dir" dist
cp compose.yaml LICENSE delivery "$dir/"
sed "s/^APP_VERSION=.*/APP_VERSION=$version/" .env.example >"$dir/.env.example"
# Keep the same guide offline, without repository previews or source build steps.
sed '/^<!-- source-only -->$/,/^<!-- \/source-only -->$/d' README.md >"$dir/README.md"
chmod 755 "$dir/delivery"
docker image save -o "$dir/image.tar" "$image"
layers=$(docker image inspect --format '{{json .RootFS.Layers}}' "$image")
checksum=$(sha256sum "$dir/image.tar")
# The version and platform are validated above. Docker emits the layers as JSON.
printf '{"version":"%s","platform":"%s","sha256":"%s","layers":%s}\n' \
  "$version" "$arch" "${checksum%% *}" "$layers" >"$dir/manifest.json"
file="app-delivery-$version-$arch.tar.gz"
tar -C "$work" -czf "dist/$file" app-delivery
(cd dist && sha256sum "$file" >"$file.sha256")
echo "Created dist/$file"
