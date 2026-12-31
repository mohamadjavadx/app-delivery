#!/usr/bin/env bash
# Usage: upload.sh stage /path/to/approved.apk
set -euo pipefail
: "${DISTRIBUTION_TOKEN:?Missing token}" "${DISTRIBUTION_URL:?Missing URL}" "${APPLICATION_ID:?Missing application ID}"
[[ $# == 2 && -s "$2" && -f "$2" && "$2" == *.apk ]] || {
    echo 'Pass one build type and one nonempty APK path.' >&2
    exit 2
}
case "$1" in stage|prelive|live) ;; *) echo 'Unknown build type.' >&2; exit 2;; esac
branch=${BRANCH:-${CI_MERGE_REQUEST_SOURCE_BRANCH_NAME:-${CI_COMMIT_REF_NAME:-}}}
: "${branch:?Set BRANCH outside GitLab}"
args=()
if [[ ${VERSION_CODE:-} =~ ^[1-9][0-9]{0,9}$ ]] && (( VERSION_CODE <= 2147483647 )); then
    args+=(--form-string "versionCode=$VERSION_CODE")
fi
file=${2//\\/\\\\}
file=${file//\"/\\\"}
curl --fail-with-body --silent --show-error \
    -H "Authorization: Bearer $DISTRIBUTION_TOKEN" \
    -F "file=@\"$file\"" \
    --form-string "application=$APPLICATION_ID" \
    --form-string "buildType=$1" \
    --form-string "branch=$branch" \
    --form-string "title=${TITLE:-${CI_MERGE_REQUEST_TITLE:-}}" \
    --form-string "commit=${CI_COMMIT_SHA:-}" \
    "${args[@]}" "${DISTRIBUTION_URL%/}/api/builds"
echo
