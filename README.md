# App Delivery

**A self-hosted Android build portal for developers and QA.** Upload from GitLab CI or a browser. Share a QR code or a permanent link to the latest build. Every download requires sign-in.

<!-- source-only -->
[**Download**](https://github.com/mohamadjavadx/app-delivery/actions/workflows/verify.yml) · [Install](#quick-start) · [Architecture](#how-it-works) · [GitLab CI](#gitlab-ci) · [Manage](#maintenance) · [Troubleshoot](#troubleshooting)

| [Desktop · Build history](.github/assets/builds.svg) | [Mobile · Download and resume](.github/assets/mobile.svg) |
| :---: | :---: |
| [![Desktop preview with a Stage build expanded](.github/assets/builds.svg)](.github/assets/builds.svg) | [![Mobile previews of a QA download and a paused upload](.github/assets/mobile.svg)](.github/assets/mobile.svg) |

<!-- /source-only -->
## Quick start

Run **one container** behind your existing HTTPS proxy. The bundle includes the application image and installs offline. A single volume holds SQLite, the TOTP key and uploaded files.

> [!IMPORTANT]
> Already running App Delivery? Follow [Upgrade or roll back](#upgrade-or-roll-back). Use `install` only on empty storage.

### 1. Download

On a Linux host with Docker Compose and Python 3.9+, run `uname -m`. Sign in to GitHub, open a successful [Verify run on main](https://github.com/mohamadjavadx/app-delivery/actions/workflows/verify.yml?query=branch%3Amain) and download the matching artifact.

| Server | `uname -m` | Artifact |
| --- | --- | --- |
| Intel or AMD | `x86_64` | `app-delivery-linux-amd64` |
| ARM | `aarch64` | `app-delivery-linux-arm64` |

Unzip it on your workstation. Copy the `.tar.gz` and `.sha256` into an empty directory on the server. Keep both for rollback.

<details>
<summary>Server requirements and sizing</summary>

- Linux with Docker Engine and Compose v2 supporting `--wait`.
- Python 3.9+ with SQLite, a POSIX shell, tar, gzip and sha256sum.
- A hostname, TLS certificate and an existing HTTPS proxy. Phones and the GitLab runner need access.
- **Planning estimate** — 1–2 vCPUs, 2 GB RAM and 50 GB expandable local SSD. Budget for uploads, temporary files, logs and backups. Allow an additional full copy during restore.

Actions downloads last 14 days. You can also use a [stable release](https://github.com/mohamadjavadx/app-delivery/releases) when available.

</details>

### 2. Configure and install

On the server, verify the checksum before extracting. Stop if verification fails.

```sh
sha256sum -c app-delivery-*.tar.gz.sha256 && tar -xzf app-delivery-*.tar.gz
cd app-delivery
cp .env.example .env
nano .env
```

Set `PUBLIC_URL` to the address your team will open, such as `https://builds.company.com`. Keep the supplied `APP_VERSION`. The default storage is a persistent Docker volume. To use a host directory, see [Configuration](#configuration) first.

```sh
./delivery install
docker compose ps
```

Confirm the storage location before typing `INIT`. Look for **healthy** in the output. If startup fails after initialization, fix the error and run `docker compose up -d --wait`. Never initialize again.

### 3. Connect HTTPS and sign in

> [!WARNING]
> Restrict access to the first Developer until they finish authenticator setup. The first account gets administrator access.

Route HTTPS to `127.0.0.1:8080` on the Docker host. Preserve the path and allow 500 MB streaming uploads. [Check proxy settings](#reverse-proxy).

| Deployment | `PUBLIC_URL` | Expect HTTP 200 |
| --- | --- | --- |
| Subdomain | `https://builds.company.com` | `/health/ready` |
| Subpath | `https://stage.company.com/builds` | `/builds/health/ready` |

1. Open the portal, set a username and password, then verify an authenticator code within ten minutes.
2. Add an app under **Applications** and QA accounts under **Users**.
3. Allow team and runner access. Upload a test APK and confirm a QA user can download it.

## How it works

<!-- source-only -->
```mermaid
flowchart LR
    CI["GitLab CI"] -->|APK| P["Existing HTTPS proxy"]
    Team["Developers and QA"] -->|Browser| P
    P --> A["App Delivery container"]
    subgraph Data["One persistent volume"]
        DB[("SQLite + TOTP key")]
        Files["Uploads and builds"]
    end
    A --> DB
    A --> Files
```

<!-- /source-only -->
App Delivery checks access before serving files. The proxy forwards requests to the container. Keep the data volume private.

| Who | Access |
| --- | --- |
| **Developer** | Upload APKs and ZIPs, edit and pin builds, manage apps, accounts, limits and tokens |
| **QA** | Search by branch or version code and download builds from every app |
| **GitLab CI** | Upload APKs with a token |

## Configuration

<details>
<summary>Storage location and permissions</summary>

Use one local Docker daemon, one writer and a stable Compose project name. Keep the deployment directory and operator account consistent. The default volume name depends on the project. Preserve `COMPOSE_PROJECT_NAME` if moving directories. Inspect an existing mount with `docker inspect "$(docker compose ps -aq delivery)" --format '{{json .Mounts}}'`.

For a **new** host directory, create it before installation and set `DATA_PATH=/srv/app-delivery/data`.

```sh
sudo install -d -m 0700 -o 10001 -g 10001 /srv/app-delivery/data
```

The container runs as UID and GID 10001. Adjust for user namespaces if needed. Keep backups separate. To change an existing mount, use the restore procedure below. Keep `database/`, `files/` and `temp/` together and private.

</details>

<details>
<summary>All .env settings and how to change the host port</summary>

Compose reads `.env`. Exported shell variables may override it. Keep it private and out of Git. Run `./delivery check` after changes, then `docker compose up -d` to apply them. Restart alone does not apply changed settings.

| Variable | Default or example | Meaning |
| --- | --- | --- |
| `PUBLIC_URL` | `https://builds.company.com` example, required | External origin and optional prefix. One trailing slash is fine. HTTPS required outside loopback. No credentials, query or fragment. |
| `APP_VERSION` | Set in every bundle | Local image tag managed by the bundle. Stable releases use the version without the leading v. Actions builds use `sha-<commit>-<run>.<attempt>`. |
| `HOST_PORT` | `8080` | Loopback host port. The container always listens on 8080. |
| `DATA_PATH` | `delivery-data` | Existing Compose named volume or a dedicated absolute path or `./data` on the Docker host. |
| `FILE_CEILING_MB` | `499` | Absolute file limit in decimal MB. Valid range 2–100000. Adjust the proxy limit too. |
| `JAVA_TOOL_OPTIONS` | `-Xms64m -Xmx512m` | Initial and maximum heap. Use positive m or g sizes. Never put secrets here. |
| `LOG_MAX_SIZE` | `10m` | Docker json-file rotation threshold. Use k, m or g. |
| `LOG_MAX_FILES` | `3` | Positive number of retained log files per container. |

For example, set `HOST_PORT=9090`, point the proxy at `127.0.0.1:9090`, apply Compose changes and reload the proxy. The public URL stays the same. The server uses the image already loaded by the installer.

</details>

<details>
<summary>Upload limits, retention and interrupted browser uploads</summary>

Developers adjust these defaults in **Settings**.

| Setting | Default |
| --- | --- |
| APK limit | 100 MB |
| ZIP limit | 450 MB |
| Browser chunk | 5 MiB |
| Builds kept per app, branch and type | 3 unpinned, plus every pinned build |

`FILE_CEILING_MB` caps file sizes. Set the proxy request limit to at least `(FILE_CEILING_MB + 1) × 1,000,000` bytes for multipart overhead. It applies to a whole CI request or one browser PATCH. Lower panel limits before reducing the ceiling. Existing browser uploads keep their accepted size and chunk size. Let them finish before lowering proxy limits.

To resume, reopen **Upload build** in the same browser and choose the original file. Incomplete uploads expire after two hours without confirmed progress. Distribute only trusted files. The server does not inspect their contents.

</details>

## Reverse proxy

<details>
<summary>Routing, request headers and shared host security</summary>

Use a dedicated hostname when possible. A shared origin gives sibling applications access to authenticated requests, even with separate cookie paths. Only share an origin with equally trusted services. Keep `/builds` and `/builds/` intact for subpath deployments.

Forward `GET`, `POST`, `PATCH` and `DELETE` with `Host`, `Origin`, `Cookie`, `Authorization`, `Upload-Offset` and `X-Delivery`. Disable request buffering and response caching. Send every download through App Delivery. Never serve `/data` directly.

</details>

<details>
<summary>Optional Nginx examples for an existing proxy on the Docker host</summary>

Save this shared snippet as `/etc/nginx/snippets/delivery.inc`. Match the port to `HOST_PORT`. Keep `proxy_pass` free of a trailing slash to preserve the path.

```nginx
# delivery.inc
# Included inside a location. Keep the URI prefix (no slash on proxy_pass).
# Set the upstream port to HOST_PORT on this same host.
proxy_pass http://127.0.0.1:8080;
proxy_http_version 1.1;
proxy_set_header Connection "";
proxy_set_header Host $host;
proxy_set_header X-Real-IP $remote_addr;
proxy_set_header X-Forwarded-For $remote_addr;
proxy_set_header X-Forwarded-Proto $scheme;
proxy_pass_request_headers on;
proxy_set_header Authorization $http_authorization;
proxy_set_header Cookie $http_cookie;
proxy_set_header Origin $http_origin;
proxy_set_header Upload-Offset $http_upload_offset;
proxy_set_header X-Delivery $http_x_delivery;

# Decimal bytes. Include at least 1 MB above FILE_CEILING_MB for framing.
client_max_body_size 500000000;
client_body_timeout 300s;
proxy_connect_timeout 10s;
proxy_send_timeout 300s;
proxy_read_timeout 300s;
send_timeout 300s;
proxy_request_buffering off;
proxy_buffering off;
proxy_cache off;
proxy_redirect off;
# No static alias to /data. All downloads pass through App Delivery.
limit_except GET POST PATCH DELETE { deny all; }
```

Choose one example. Replace the hostname and certificate paths. If you already have a TLS server for the hostname, merge only the matching `location` blocks. Check with `nginx -t` before reloading.

**Dedicated subdomain**

```nginx
# subdomain.conf
# Replace example hostname and both certificate paths.
server {
    listen 443 ssl;
    server_name builds.company.com;
    ssl_certificate /etc/nginx/tls/fullchain.pem;
    ssl_certificate_key /etc/nginx/tls/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;

    location / { include /etc/nginx/snippets/delivery.inc; }
}
```

**Shared host with a path prefix** — if you change `/builds`, change both locations and `PUBLIC_URL` together.

```nginx
# subpath.conf
# Replace example hostname and both certificate paths.
server {
    listen 443 ssl;
    server_name stage.company.com;
    ssl_certificate /etc/nginx/tls/fullchain.pem;
    ssl_certificate_key /etc/nginx/tls/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;

    # Merge both locations into the existing TLS server for this host.
    location = /builds { include /etc/nginx/snippets/delivery.inc; }
    location ^~ /builds/ { include /etc/nginx/snippets/delivery.inc; }
}
```

</details>

<!-- source-only -->
## GitLab CI

<details>
<summary>Upload APKs from a protected pipeline</summary>

Copy [upload.sh](examples/upload.sh) to `examples/` in the Android repository and adapt [gitlab-ci.yml](examples/gitlab-ci.yml). The runner needs Bash, curl 7.76+ and HTTPS access to the portal.

| Variable | Value |
| --- | --- |
| `DISTRIBUTION_URL` | Full public URL including any prefix |
| `APPLICATION_ID` | Numeric ID from Applications |
| `DISTRIBUTION_TOKEN` | Upload-only token created in Settings. Mask and protect it in GitLab. |

Choose one approved APK explicitly. Run the job manually on a trusted protected branch first.

```sh
bash examples/upload.sh stage path/to/approved.apk
```

Use `stage`, `prelive` or `live`. `VERSION_CODE` and `TITLE` are optional. For automation, switch the job to `when: on_success`. After a timeout check the portal before retrying to avoid duplicate uploads. CI tokens cannot download files.

</details>

<!-- /source-only -->
## Maintenance

Run `./delivery` to see help. Run one operation at a time from the deployment directory.

| Task | Command |
| --- | --- |
| Check configuration and storage | `./delivery check` |
| See service health | `docker compose ps` |
| Watch logs | `docker compose logs --tail=100 -f delivery` |
| Back up with downtime | `./delivery backup` |
| [Upgrade an existing installation](#upgrade-or-roll-back) | `./delivery upgrade` after unpacking the new bundle |
| [Restore a backup](#backup-and-restore) | `./delivery restore backup.tar.gz` |

<details>
<summary>Start, stop or restart the service</summary>

| Action | Command |
| --- | --- |
| Stop | `docker compose stop delivery` |
| Start | `docker compose start delivery` |
| Restart | `docker compose restart delivery` |
| Apply changed settings | `docker compose up -d --wait` |

</details>

<details>
<summary>Health checks, disk space and startup</summary>

`./delivery check` verifies configuration, local image, port, mount identity, permissions and free space where available. Its read-only checks cannot guarantee a successful write. If the configured image is missing, the tool verifies and loads it from `image.tar` using `manifest.json`. This changes only the local Docker image cache.

`/health/live` checks the HTTP process. `/health/ready` and `/health` also check SQLite and storage writes. Prepend the configured path. Expect 200 when ready or 503 on failure.

Docker allows 45 seconds for startup. Three failed probes at 30-second intervals mark the service unhealthy. Failed exits retry up to five times. Health status alone does not trigger restarts. Arrange `docker compose up -d` after a host reboot.

Review `df -h` and the logs. The app warns below the larger of 1 GB or twice the maximum file size. Settings shows published file usage and free space.

</details>

### Backup and restore

<details>
<summary>Back up the database, TOTP key and files</summary>

Run `./delivery backup` daily. The service stays offline during compression and verification. The script captures SQLite and associated files, `totp.key`, published files and temporary uploads. It checks SQLite integrity, key size and published file lengths, then restores the previous running state on success or safe failure. Check the service manually after a host failure.

Keep `backups/*.tar.gz` with the matching `.sha256`. These files contain private binaries, credentials and sessions. Encrypt copies off-host and restrict access. Retain the bundle, `.env` and TLS configuration separately. Plan for an extra database copy in temporary space. Keep a trusted backup before any restore.

</details>

<details>
<summary>Restore a backup, move servers or change storage</summary>

1. On the source, verify the current mount. For a migration, stop writes and run `docker compose stop delivery` before `./delivery backup` so the source stays offline. Preserve the original volume.
2. On a separate host or in a **different Compose project** with its own port, use the same version and isolated storage. Set `DATA_PATH=delivery-data` for a named volume or use a fresh directory owned by 10001:10001 for a bind mount. This works in either direction. Transfer the archive and checksum securely.
3. Extract the matching bundle, configure `.env` and run `./delivery check`. **Skip installation and initialization.** Restore can prepare a missing named volume. For replacement of existing data, retain another independent backup.

```sh
./delivery restore /protected/path/backup.tar.gz
docker compose up -d --wait
docker compose ps
```

The script checks the checksum and SQLite integrity before stopping a running service. Existing data requires typing `RESTORE` and a safety backup. Expect downtime for backup, staged extraction and replacement. It restores files as the app UID and GID with archived modes. It restarts only a previously running service after a safe operation. If extraction or the swap fails, leave it stopped. Preserve the entire mount including `.restore-in-progress/old` and `new`. Restore a verified backup to a fresh location instead of guessing which parts are complete.

**Restore drill.** Keep the target private. Verify readiness, a known TOTP login, user roles, application IDs and a downloaded file against its original hash. Try a QR and latest link through the target hostname. Test resuming only if the original upload is still valid and the browser has its session. For a move, switch DNS or proxy only after these checks. Keep the old instance stopped. Review restored sessions and rotate the CI token if an older backup could reactivate revoked access.

</details>

### Upgrade or roll back

<details>
<summary>Prepare the current installation</summary>

Pause writes and schedule downtime. Keep the previous bundle, checksum, project name, `.env` and custom files. Read migration notes before switching versions. Keep any customized proxy configuration outside the deployment folder.

**First upgrade from an older Compose setup** — preserve the existing project name, storage and original Compose file. Before replacing files, verify the mount and save the original image under a spare local tag.

```sh
cid=$(docker compose ps -aq delivery)
docker inspect "$cid" --format '{{json .Mounts}}'
docker image tag "$(docker inspect "$cid" --format '{{.Image}}')" app-delivery:before-upgrade
```

Keep the existing container for the upgrade check. If `.env` is missing, create it using the incoming template and existing URL and storage. If the container is missing, verify the original mount manually and use `./delivery check` and `./delivery backup` from the matching bundle before starting. Never run the fresh installer on existing data.

</details>

<details>
<summary>Install a new bundle over the existing instance</summary>

Place only the new archive and checksum in a private directory such as `$HOME/incoming-delivery`. From the existing deployment folder run these commands.

```sh
incoming="$HOME/incoming-delivery"
(cd "$incoming" && sha256sum -c app-delivery-*.tar.gz.sha256) &&
  tar -xzf "$incoming"/app-delivery-*.tar.gz --strip-components=1 &&
  ./delivery upgrade
docker compose ps
```

Extraction replaces shipped files. If upgrading from older scripts, update scheduled jobs to call `./delivery`. Extraction leaves older files in place. Keep them with the old bundle for rollback.

1. The upgrade command checks the image and storage, stops delivery and verifies a backup.
2. It saves the previous settings alongside the backup as `*.tar.gz.env` and updates only `APP_VERSION`.
3. It starts the new version even if previously stopped. Verify HTTPS, login and downloads before resuming writes.

</details>

<details>
<summary>Return to the previous version</summary>

Stop the new service first. For a compatible schema, verify and extract the previous bundle into the same directory. Restore its saved `.env` with mode 600. Run `./delivery check` and `docker compose up -d --wait`. For an older bundle without `delivery`, follow that version’s README instead.

This version uses SQLite schema 1 and refuses unknown versions. There is no automatic downgrade. If compatibility is unknown or a migration is incompatible, preserve current data and restore the pre-upgrade backup with the matching bundle in a separate location. Reconcile later writes before switching back.

</details>

## Troubleshooting

<details>
<summary>Recover a Developer account</summary>

Another Developer can reset a password or authenticator in Users. For total lockout, restrict access, stop the service and run the interactive recovery command with the name of an existing Developer.

```sh
docker compose stop delivery
docker compose run --rm --no-deps delivery recover USERNAME
docker compose start delivery
```

Recovery revokes that account's sessions and requires TOTP enrollment at the next sign-in. It does not reopen first-account registration. Confirm recovery before restoring normal access.

</details>

<details>
<summary>Troubleshoot login, proxy, storage or upload failures</summary>

| Symptom | Check |
| --- | --- |
| Empty mount, missing key or first login unexpectedly appears | Restrict access, stop and check project name, mount and the matching database/key backup. Do not initialize again. |
| Missing or incompatible image | Compare `uname -m` with the archive name. Verify the checksum, run `./delivery check` and compare `APP_VERSION` against `.env.example`. |
| 502 or unhealthy | Check container logs, host port, disk, SQLite file, UID 10001 and proxy prefix. Test the ready URL on loopback. |
| 401 or 403 | Check sign-in, server and phone clocks, exact public origin, cookie scope, HTTPS and proxy headers. CI tokens cannot download files. |
| 404 after moving | Preserve the prefix on the upstream request, including for assets and the base page. Set the same full PUBLIC_URL in CI. |
| 413 or stalled upload | Check proxy body limit and timeouts, storage, file ceiling, Developer settings, PATCH and request buffering. |
| Wrong artifact or failing CI | Disable the delivery job, verify the approved path and rotate the upload token if required. Existing build jobs can run independently. |

</details>

<!-- source-only -->
## Development

<details>
<summary>Develop locally or build a bundle from source</summary>

Kotlin, Ktor, SQLite, FreeMarker and vanilla JavaScript. Use JDK 17 and `./gradlew test`, then `./gradlew run` for local development with a private `./data` directory. Keep development data separate from production. To build a bundle on a Linux development host, use a clean commit.

```sh
version=sha-$(git rev-parse HEAD | cut -c1-12)
docker build -t "app-delivery:$version" .
./.github/scripts/package.sh "$version"
```

GitHub Actions builds and tests both architectures on native runners. Pushes and manual runs produce downloadable archives with checksums for 14 days. Publishing a stable [release](https://github.com/mohamadjavadx/app-delivery/releases) tagged `vMAJOR.MINOR.PATCH` separately triggers verification and attachment of the two versioned archives.

</details>

<!-- /source-only -->
[MIT license](LICENSE)
