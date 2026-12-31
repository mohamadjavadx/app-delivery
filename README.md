# App Delivery

A self-hosted Android build portal for developers and QA. Publish APKs from GitLab CI or upload an APK or ZIP from your browser. Search by title, branch or version code, then share a build by QR code or link.

**Downloads require sign-in.** All Developers and QA users can see every application. The global CI token can only upload APKs.

[Desktop preview](docs/builds.svg) · [Mobile preview](docs/mobile.svg) · [Deployment notes](docs/operations.md)

![Design preview of build history with an expanded Stage build and sample data](docs/builds.svg)

## Run locally

```sh
git clone https://github.com/mohamadjavadx/app-delivery.git
cd app-delivery
docker compose up --build -d
```

1. Open [localhost:8080](http://localhost:8080). **Keep access private until setup finishes.** The first person to submit credentials reserves the Developer account for ten minutes. Verify a six-digit code in an authenticator app to complete setup.
2. Add an application under **Applications**. Use **Upload build** to publish a file. A blank title displays the branch name. Version code is optional.
3. Create a QA user under **Users**. Share the exact build link or use **Copy latest link** for the newest build on that application, branch and build type. For phone access, configure a reachable HTTPS address first.

Browser uploads resume after interruptions. Reopen **Upload build** in the same browser and reselect the original file within two hours of the last saved chunk. By default, each group keeps three unpinned builds plus every pin.

## GitLab CI

Generate a token in **Settings**. Copy [upload.sh](examples/upload.sh) into your Android project. Set `DISTRIBUTION_URL`, `APPLICATION_ID` and a masked, protected `DISTRIBUTION_TOKEN` in GitLab. Run with Bash and curl 7.76 or newer.

```sh
bash examples/upload.sh stage path/to/approved.apk
```

The [example job](examples/gitlab-ci.yml) starts manually on the protected default branch. Adjust the artifact path and producer job, then change `when: manual` to `when: on_success` for automatic delivery. Build types are `stage`, `prelive` and `live`.

## Development

Kotlin, Ktor, FreeMarker, vanilla JavaScript and SQLite. With JDK 17, use `./gradlew test` and `./gradlew run`. Local runs use `./data`. Docker uses a named volume at `/data`.

[MIT license](LICENSE)
