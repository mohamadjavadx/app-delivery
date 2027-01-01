# App Delivery operations

Work from the deployment directory. Use the same local Docker daemon and Compose project for every operation. Never run two writers. Keep automatic container updaters and other operators out of the maintenance window.

## Routine checks

```sh
./scripts/check.sh
docker compose ps
docker compose logs --tail=100 -f delivery
docker compose restart delivery
docker compose stop delivery
docker compose start delivery
```

Run the commands individually as needed. `check.sh` reads the effective Compose model and checks ports, image availability, configuration, mount identity, permissions and space where available. It does not write application data. A read-only inspection cannot guarantee a real write or detect all filesystem policies. Fix ERRORs and review WARNINGs. Port checks assume the daemon is local.

- `GET /health/live` checks the HTTP process. `GET /health/ready` and the legacy `GET /health` check SQLite and small filesystem write probes. Prepend the configured prefix. A successful probe returns 200 with OK. Readiness failure returns 503 without diagnostic details.
- Docker probes both from inside the container. Allow 45 seconds for startup. Three failed checks at 30-second intervals mark the container unhealthy. Health alone does not restart the container. Failed exits retry up to five times. Arrange host startup with `docker compose up -d` after a reboot.
- Watch for low storage in the log and check `df -h` on the host. The warning starts below the larger of 1 GB or twice the maximum file size. It resets when space recovers. Settings reports published file usage and available storage. Budget for pins, historical branches, temporary files, logs and separate backups.
- Browser uploads expire after two hours without confirmed progress. Reopen Upload build in the same browser and select the original file. Polling does not extend expiry. The server does not unpack or inspect uploads. Only distribute trusted files.

## Backup

```sh
./scripts/backup.sh
```

Back up daily and immediately before each upgrade. The script uses the existing image as a local helper, stops a running service for a consistent snapshot, archives `database/` (SQLite, WAL and `totp.key`), `files/` and `temp/`, and verifies the SQLite copy, key size and published file lengths. The service stays offline during compression and verification. The script starts it again on success or ordinary failure if it was running. If it was stopped it stays stopped. After a host failure, check `docker compose ps` manually.

Keep the timestamped `backups/*.tar.gz` and corresponding `.sha256` together. Store encrypted copies off-host with restricted access. Archives contain account and session data, TOTP keys and private binaries. A checksum detects corruption, not malicious replacement. Restore only backups you trust. Retain `.env`, the matching bundle and its checksum and TLS configuration separately. Allow space for the archive and an extracted database in the operator's temporary directory. Archive expiration is an operator policy.

### First upgrade from the original Compose file

Keep the original project name and `DATA_PATH=delivery-data`. Save the old Compose file and image ID. Confirm the actual volume and tag the local image for rollback before replacing any files:

```sh
cid=$(docker compose ps -aq delivery)
docker inspect "$cid" --format '{{json .Mounts}}'
docker image tag "$(docker inspect "$cid" --format '{{.Image}}')" app-delivery:before-upgrade
```

Keep a copy of the original Compose definition, settings and image for rollback. Extract the verified bundle into the same project directory as described below. If there is no `.env` yet, create it from `.env.example` and set the current URL and storage. Keep the existing container for the upgrade check. If it is missing, load the matching bundle with `./scripts/load.sh`, verify the existing mount manually and use `./scripts/check.sh` and `./scripts/backup.sh` before starting. Never run install on existing data.

## Restore, move or change storage

1. On the source, verify the current mount. For a migration, stop writes and run `docker compose stop delivery` before `./scripts/backup.sh` so the source stays offline. Preserve the original volume.
2. On a separate host or in a **different Compose project** with its own port, use the same version and isolated storage. Set `DATA_PATH=delivery-data` for a named volume or use a fresh directory owned by 10001:10001 for a bind mount. This works in either direction. Transfer the archive and checksum securely.
3. Extract the matching bundle, configure `.env` and run `./scripts/load.sh` followed by `./scripts/check.sh`. **Skip init.** Restore can prepare a missing named volume. For replacement of existing data, retain another independent backup.

```sh
./scripts/restore.sh /protected/path/backup.tar.gz
docker compose up -d
docker compose ps
```

The script checks the checksum and SQLite integrity before stopping a running service. Existing data requires typing `RESTORE` and a safety backup. Expect downtime for backup, staged extraction and replacement. It restores files as the app UID and GID with archived modes. It restarts only a previously running service after a safe operation. If extraction or the swap fails, leave it stopped. Preserve the entire mount including `.restore-in-progress/old` and `new`. Restore a verified backup to a fresh location instead of guessing which parts are complete.

**Restore drill.** Keep the target private. Verify readiness, a known TOTP login, user roles, application IDs and a downloaded file against its original hash. Try a QR and latest link through the target hostname. Test resuming only if the original upload is still valid and the browser has its session. For a move, switch DNS or proxy only after these checks. Keep the old instance stopped. Review restored sessions and rotate the CI token if an older backup could reactivate revoked access.

## Upgrade and rollback

Keep the previous archive, checksum, `.env`, project name and any customized operator files. Check release notes for migration requirements. Schedule downtime and pause uploads. Put only the new download pair in a separate directory, e.g. `/tmp/incoming-delivery` owned by the operator with mode 700. Verify before extraction. Run from the **existing** deployment directory.

```sh
incoming=/tmp/incoming-delivery
(cd "$incoming" && sha256sum -c app-delivery-*.tar.gz.sha256) &&
  tar -xzf "$incoming"/app-delivery-*.tar.gz --strip-components=1 &&
  ./upgrade.sh
docker compose ps
docker compose logs --tail=100 delivery
```

Extraction replaces the shipped files, including example templates. Store site-specific proxy configuration outside this directory. The bundle omits `.env`, backups and live data. Keep any bind directory separate from shipped paths. The upgrade script checks the image, existing container and storage, stops the service, verifies a backup, saves the previous settings alongside it as `*.tar.gz.env` and updates only `APP_VERSION`. It starts the new version even if the old one was stopped and waits for health. Verify login and download before resuming uploads. If startup fails, inspect the logs before retrying. The script does not automatically downgrade a database.

**Rollback with a compatible schema.** Stop delivery. Verify and extract the earlier bundle over the same operator directory. Restore the matching saved `.env` with mode 600. Run `./scripts/load.sh`, `./scripts/check.sh` and `docker compose up -d --wait`. Verify HTTPS and downloads. This version uses SQLite `user_version=1`. It initializes schema 1 on explicit fresh initialization and refuses unknown schemas. There is no automatic downgrade. If a future migration is incompatible or compatibility is unknown, stop the new service, preserve its data and restore the pre-upgrade backup with the matching version to a separate target. Writes since that backup will need reconciliation. Never delete a volume to fix a failed upgrade.

## Developer recovery

Another Developer can reset a password or authenticator in Users. For total lockout, restrict access, stop the service and run the interactive recovery command with the name of an existing Developer.

```sh
docker compose stop delivery
docker compose run --rm --no-deps delivery recover USERNAME
docker compose start delivery
```

Recovery revokes that account's sessions and requires TOTP enrollment at the next sign-in. It does not reopen first-account registration. Confirm recovery before restoring normal access.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| Empty mount, missing key or first login unexpectedly appears | Restrict access, stop and check project name, mount and the matching database/key backup. Do not initialize again. |
| Missing or incompatible image | Compare `uname -m` with the archive name. Verify the checksum, run `./scripts/load.sh` and check `APP_VERSION` against `.env.example`. |
| 502 or unhealthy | Check container logs, host port, disk, SQLite file, UID 10001 and proxy prefix. Test the ready URL on loopback. |
| 401 or 403 | Check sign-in, TOTP clock, exact public origin, cookie scope, HTTPS and proxy headers. CI tokens cannot download files. |
| 404 after moving | Preserve the prefix on proxy_pass, including for assets and the base page. Set the same full PUBLIC_URL in CI. |
| 413 or stalled upload | Check proxy body limit and timeouts, storage, file ceiling, Developer settings, PATCH and request buffering. |
| Wrong artifact or failing CI | Disable the delivery job, verify the approved path and rotate the upload token if required. Existing build jobs can run independently. |
