# App Delivery

A self-hosted Android build portal for developers and QA. Publish APKs from GitLab CI or upload an APK or ZIP from your browser. Search by title, branch or version code, then share a build by QR code or link.

**Downloads require sign-in.** All Developers and QA users can see every application. The global CI token can only upload APKs.

[Desktop preview](docs/builds.svg) · [Mobile preview](docs/mobile.svg) · [Deploy](docs/deployment.md) · [Operate](docs/operations.md)

![Design preview of build history with an expanded Stage build and sample data](docs/builds.svg)

## Deploy with Docker Compose

Get the operator bundle from [Releases](https://github.com/mohamadjavadx/app-delivery/releases) or the [Verify artifacts](https://github.com/mohamadjavadx/app-delivery/actions/workflows/verify.yml). Extract it and enter the directory. Release bundles select the image version. For unreleased builds provide your own image and version.

```sh
cp .env.example .env
nano .env
./scripts/check.sh
docker compose pull
./scripts/init.sh    # Once, only for a brand-new empty installation
docker compose up -d
```

Keep the service private until the first Developer verifies TOTP. Add an application and create QA accounts. For existing data skip initialization and read the [upgrade and backup guide](docs/operations.md).

Set `PUBLIC_URL` to `https://builds.company.com` or `https://stage.company.com/builds`. Preserve the prefix at the proxy. See [Nginx examples](nginx/) and [configuration](docs/deployment.md).

## Android CI

Use the [GitLab example](examples/gitlab-ci.yml) and [upload script](examples/upload.sh) with the full `DISTRIBUTION_URL`, numeric `APPLICATION_ID` and a protected, masked `DISTRIBUTION_TOKEN` generated in Settings. Run `bash examples/upload.sh stage path/to/approved.apk` on a trusted runner.

## Development

Kotlin, Ktor, SQLite, FreeMarker and vanilla JavaScript. Use JDK 17 and `./gradlew test`, then `./gradlew run` for local development with a private `./data` directory. Keep development data separate from production. Build locally with `docker build -t app-delivery:internal-01 .` or generate the operator bundle on Linux with `./scripts/package.sh`.

Publishing a stable GitHub release tagged `vMAJOR.MINOR.PATCH` runs verification, publishes a versioned multi-platform image to GHCR and attaches the deployment archive. Ordinary pushes only verify and produce a CI artifact.

[MIT license](LICENSE)
