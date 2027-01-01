# App Delivery

A self-hosted Android build portal for developers and QA. Publish APKs from GitLab CI or upload an APK or ZIP from your browser. Search by title, branch or version code, then share a build by QR code or link.

**Downloads require sign-in.** All Developers and QA users can see every application. The global CI token can only upload APKs.

[Desktop preview](docs/builds.svg) · [Mobile preview](docs/mobile.svg) · [Deploy](docs/deployment.md) · [Operate](docs/operations.md)

![Design preview of build history with an expanded Stage build and sample data](docs/builds.svg)

## Deploy with Docker Compose

Download **app-delivery-linux-amd64** or **app-delivery-linux-arm64** from a successful [GitHub Actions run](https://github.com/mohamadjavadx/app-delivery/actions/workflows/verify.yml) on main. Each bundle includes the tested Docker image, Compose file, Nginx examples and maintenance scripts. The server can install offline.

[Verify and extract the archive](docs/deployment.md). For a new installation, run these commands inside `app-delivery/`.

```sh
cp .env.example .env
nano .env
./install.sh
```

Confirm `INIT` only for new storage. Keep access private until the first Developer verifies TOTP. For an existing deployment follow the [upgrade and backup guide](docs/operations.md).

Set `PUBLIC_URL` to `https://builds.company.com` or `https://stage.company.com/builds`. Preserve the prefix at the proxy. See [Nginx examples](nginx/) and [configuration](docs/deployment.md).

## Android CI

Use the [GitLab example](examples/gitlab-ci.yml) and [upload script](examples/upload.sh) with the full `DISTRIBUTION_URL`, numeric `APPLICATION_ID` and a protected, masked `DISTRIBUTION_TOKEN` generated in Settings. Run `bash examples/upload.sh stage path/to/approved.apk` on a trusted runner.

## Development

Kotlin, Ktor, SQLite, FreeMarker and vanilla JavaScript. Use JDK 17 and `./gradlew test`, then `./gradlew run` for local development with a private `./data` directory. Keep development data separate from production. To build a bundle on a Linux development host, use a clean commit.

```sh
version=sha-$(git rev-parse HEAD | cut -c1-12)
docker build -t "app-delivery:$version" .
./scripts/package.sh "$version"
```

GitHub Actions builds and tests both architectures on native runners. Pushes and manual runs produce downloadable archives with checksums for 14 days. Publishing a stable [release](https://github.com/mohamadjavadx/app-delivery/releases) tagged `vMAJOR.MINOR.PATCH` separately triggers verification and attachment of the two versioned archives.

[MIT license](LICENSE)
