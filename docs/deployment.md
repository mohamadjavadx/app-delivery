# App Delivery · Operator handoff

> Run one container behind our HTTPS reverse proxy. Provide a dedicated hostname if possible, or preserve the entire path on a trusted shared host. Allow phones and the GitLab runner to reach it. Mount persistent local storage at `/data`, allow 500 MB requests, back up the entire volume and restrict access to the first Developer until TOTP enrollment finishes. No JVM, Kotlin, Gradle, external database or application source is needed on the staging host.

## Prerequisites

- Linux host with a local Docker Engine, Compose v2 with JSON config support and permission to manage this project. The scripts use POSIX sh and Python 3.9+ with its standard SQLite module. Run as a trusted operator. Use the same directory, Unix account and Compose project name throughout.
- One writer and one persistent local filesystem. Provide DNS, a TLS certificate and an HTTPS reverse proxy. Synchronize host and phone clocks for TOTP.
- **Sizing estimate**, not a measured minimum: 1–2 vCPUs, 2 GB RAM and 50 GB expandable local SSD, plus protected space for backups. Allow at least one additional full copy during restore. The JVM heap is only part of the container's memory use.
- Docker Compose with `up --wait` support, tar, gzip and sha256sum. Allow room for the compressed bundle, extracted image, loaded Docker layers and previous version. Staging needs no outbound connection during installation.

## Install

Run `uname -m` on the server. Choose **linux-amd64** for `x86_64` or **linux-arm64** for `aarch64`. Download the matching artifact from a successful trusted **main** run of [Verify](https://github.com/mohamadjavadx/app-delivery/actions/workflows/verify.yml) while signed in to GitHub. Unzip the artifact on your workstation. Alternatively get the matching archive and checksum directly from a [stable release](https://github.com/mohamadjavadx/app-delivery/releases) when available.

Transfer the `.tar.gz` and `.tar.gz.sha256` together to an empty directory on the server. Keep a trusted copy of both for rollback. A checksum detects corruption. Verify the source independently before running the scripts.

```sh
sha256sum -c app-delivery-*.tar.gz.sha256 && tar -xzf app-delivery-*.tar.gz
cd app-delivery
cp .env.example .env
nano .env
./install.sh
docker compose ps
docker compose logs --tail=50 delivery
```

Set `PUBLIC_URL` and confirm the storage location in `.env`. Leave the included `APP_VERSION` unchanged. The installer checks the platform and image checksum, loads the image locally, checks the configuration and shows the storage target. Type `INIT` only for a brand-new installation. It initializes empty storage, starts the service and waits for health. If initialization succeeded but startup failed, fix the error and run `docker compose up -d --wait`. Never initialize again to resolve a startup error.

For existing data keep the current project name and `.env` and use the [upgrade procedure](operations.md). For an independent check before installation or a restore, run `./scripts/load.sh` then `./scripts/check.sh`. These commands leave application data unchanged.

Configure TLS below. Verify `/health/ready` under your public URL. Only allow the intended first Developer to access the portal until setup is complete. The first submitted credentials reserve setup for ten minutes. Open the URL, create a password and verify TOTP. Then enable team access. In Applications add an app and note its numeric ID. Create individual accounts under Users. All Developers have administrative privileges. QA users can download from every application.

## Configuration

Compose reads `.env`. Exported shell variables may override it. Keep it private and out of Git. Run `./scripts/check.sh` after changes, then `docker compose up -d` to apply them. Restart alone does not apply changed settings.

| Variable | Default or example | Meaning |
| --- | --- | --- |
| `PUBLIC_URL` | `https://builds.company.com` example, required | External origin and optional prefix. One trailing slash is fine. HTTPS required outside loopback. No credentials, query or fragment. |
| `APP_VERSION` | Set in every bundle | Local image tag managed by the bundle. Stable releases use the version without the leading v. Actions builds use `sha-<commit>-<run>.<attempt>`. |
| `HOST_PORT` | `8080` | Loopback host port. Ktor always listens on 8080 in the container. |
| `DATA_PATH` | `delivery-data` | Existing Compose named volume or a dedicated absolute path or `./data` on the Docker host. |
| `FILE_CEILING_MB` | `499` | Absolute file limit in decimal MB. Valid range 2–100000. Coordinate with Nginx. |
| `JAVA_TOOL_OPTIONS` | `-Xms64m -Xmx512m` | Initial and maximum heap. Use positive m or g sizes. Never put secrets here. |
| `LOG_MAX_SIZE` | `10m` | Docker json-file rotation threshold. Use k, m or g. |
| `LOG_MAX_FILES` | `3` | Positive number of retained log files per container. |

For `HOST_PORT=9090` change only the upstream to `127.0.0.1:9090` in `delivery.inc`, recreate with `docker compose up -d` and reload Nginx. Keep the public address unchanged. No rebuild is needed.

### Storage

The default named volume is scoped by the Compose project name. Verify it against the old container with `docker inspect "$(docker compose ps -aq delivery)" --format '{{json .Mounts}}'`. If moving the deployment directory, preserve the old project name through `COMPOSE_PROJECT_NAME` or use backup and restore. Do not point two projects at one writable installation.

For a **fresh**, dedicated bind directory use:

```sh
sudo install -d -m 0700 -o 10001 -g 10001 /srv/app-delivery/data
```

Set `DATA_PATH=/srv/app-delivery/data`. Do not recursively change ownership on existing data. The non-root container requires UID and GID 10001, adjusted for user namespaces if applicable. Keep backups outside this path. SQLite, its key, temporary uploads and published files must stay together. Never expose this directory through Nginx.

## Reverse proxy

Copy `nginx/delivery.inc` to `/etc/nginx/snippets/delivery.inc`. Choose the matching example in `nginx/`, set your hostname and certificate paths, and install it as a server configuration. For an existing shared host merge just the two location blocks. Run `nginx -t` before reloading. Both examples assume Nginx runs on the Docker host.

| Public URL | Template | Check | CI endpoint |
| --- | --- | --- | --- |
| `https://builds.company.com` | `subdomain.conf.example` | `/health/ready` | `/api/builds` |
| `https://stage.company.com/builds` | `subpath.conf.example` | `/builds/health/ready` | `/builds/api/builds` |

**Preserve the prefix.** The upstream URL has no trailing slash. Forward the original Origin, cookies, Authorization, X-Delivery and Upload-Offset. Do not rewrite cookie paths. The subpath itself is the build list for `/builds`. If choosing another prefix update both location patterns and `PUBLIC_URL`. Download URLs, QR codes and saved bookmarks include the configured base. Plan redirects for old bookmarks when migrating hosts.

Prefer a dedicated origin. A prefix-specific cookie name and Path limit accidental overlap. Applications on the same origin share browser trust, including script access to authenticated requests and local storage. Only use a subpath with equally trusted siblings and service workers. Do not serve arbitrary user HTML on that origin. Restrict GitLab credentials to trusted jobs.

The default Nginx request limit is 500,000,000 bytes. Allow at least `(FILE_CEILING_MB + 1) × 1,000,000` bytes so multipart headers fit. The proxy limit covers a whole CI request or one browser PATCH. Panel limits start at 100 MB APK, 450 MB ZIP, 5 MiB chunks and three unpinned builds per app, branch and type. A lower ceiling caps new defaults. Lower existing panel limits first before reducing the ceiling. Allow in-flight uploads to finish before reducing proxy limits. Existing browser sessions keep their accepted size and chunk size.

## GitLab uploads

Generate the upload-only token once in Settings. Copy `examples/upload.sh` and adapt `examples/gitlab-ci.yml` in the Android repository. Set `DISTRIBUTION_URL` to the full public URL including the prefix, `APPLICATION_ID` to the numeric ID and `DISTRIBUTION_TOKEN` to a masked, protected GitLab variable. Require Bash and curl 7.76+. Choose the approved artifact explicitly. Start manually on a protected branch, then switch to `when: on_success`. A lost CI response can mean the upload succeeded. Check the portal before retrying.

[Operations, backup, recovery and rollback](operations.md)
