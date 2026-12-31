#!/bin/bash
# Bash and coreutils ship in the Ubuntu Temurin image. No second JVM or curl.
set -eu
address=${PUBLIC_URL%/}
authority=${address#*://}
prefix=${authority#"${authority%%/*}"}
for endpoint in live ready; do
  exec 3<>/dev/tcp/127.0.0.1/8080
  printf 'GET %s/health/%s HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n' "$prefix" "$endpoint" >&3
  read -r -t 2 protocol code rest <&3
  exec 3>&-
  [[ $protocol == HTTP/* && $code == 200 ]] || exit 1
done
