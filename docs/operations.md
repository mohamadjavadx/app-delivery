# Deploying App Delivery

## One instance, one persistent volume

Run a single writer. The Compose service binds the host port to loopback. Keep the volume on a local filesystem and mount all of `/data` together. Do not serve it from a web server.

| Directory | Contents |
| --- | --- |
| `database/` | SQLite, WAL and the `totp.key` required to decrypt authenticator secrets |
| `temp/` | Incomplete transfers |
| `files/` | Published binaries with server-generated names |

For the first boot, keep access restricted until the intended Developer has enrolled TOTP. Visiting the login page alone does not reserve the account. Use individual accounts. All Developers can change global settings, manage users, remove builds and rotate the CI token.

## HTTPS and phones

Set `PUBLIC_URL=https://builds.example.org` in the Compose `.env` file, replacing the hostname. Use an origin without a path. Recreate the service with `docker compose up -d`. Set up TLS at the reverse proxy and forward requests to `127.0.0.1:8080`. Keep server and phone clocks synchronized. Check `/health` for a basic process response.

- Preserve the browser's Origin header. Forward cookies, Authorization, Upload-Offset, X-Delivery and query strings. Allow GET, POST, PATCH and DELETE. Disable proxy caching.
- Allow at least 500,000,000 request bytes for the default 499 MB file ceiling, including multipart overhead. Set appropriate timeouts for slow connections. Disable proxy request buffering where supported if you want streaming through the proxy.
- **Settings** starts at 100 MB per APK, 450 MB per manual ZIP and 5 MiB per browser chunk. One MB is 1,000,000 bytes and one MiB is 1,048,576. A session keeps its original limit and chunk size. To raise the ceiling, increase the proxy limit and pass `FILE_CEILING_MB` to the container.
- Check a real phone can resolve the host and reach it over your network or VPN. A QR code opens an authenticated page. Direct file requests without a valid browser session return HTTP 401.
- A paused upload expires after two hours without confirmed progress. Refreshing does not extend the deadline. The browser checks the file fingerprint on reselection. Closing the page suspends transfers.

## CI and retention

Use the stable numeric application ID shown in **Applications**. The script sends one multipart request per APK. It uses the merge request source branch or ref, and accepts overrides via `BRANCH` and `TITLE`. Set `VERSION_CODE` when available. The server counts bytes and does not parse, sign or validate the APK contents. Upload only approved binaries from trusted sources.

Keep the token out of untrusted pipelines. Scope the pilot to a protected branch and verify the exact output before enabling automatic delivery. An ambiguous network failure can occur after a successful upload. Check the portal before retrying because separate submissions create separate builds. To roll back delivery, disable the job and revoke its token.

Automatic cleanup uses publication order within each application, branch and type. Pins sit outside the limit. Lowering retention, unpinning or moving a build can permanently delete files immediately. Monitor free disk space, especially for pinned builds and old branches.

## Backup and recovery

Stop the service with `docker compose stop delivery` before taking a consistent backup of the entire volume. Protect that backup like credentials. Restart with `docker compose start delivery`. Restore to a separate, isolated instance with the same image and an empty volume before relying on a backup. Verify login, an exact download, a latest link and a resumed upload. Do not use `docker compose down -v` to upgrade.

Another Developer can reset a password or authenticator under **Users**. If every Developer is locked out, an operator with volume access can stop the service and run the interactive recovery command for an existing Developer.

```sh
docker compose stop delivery
docker compose run --rm --no-deps delivery recover USERNAME
docker compose start delivery
```

Restrict access while the recovered user logs in and enrolls again. Recovery revokes that user's sessions and leaves first-account setup closed.
