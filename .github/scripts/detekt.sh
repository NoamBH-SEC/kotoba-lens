#!/usr/bin/env bash
# Checks the app's Kotlin code with detekt (rules: app/detekt.yml). Pinned version and checksum.
#   detekt.sh                     fails if it finds something that isn't in app/detekt-baseline.xml
#   detekt.sh --create-baseline   writes that list again
set -euo pipefail
cd "$(dirname "$0")/../.."
JAR="${DETEKT_JAR:-${RUNNER_TEMP:-/tmp}/detekt-cli-1.23.8-all.jar}"
[ -s "$JAR" ] || curl -sSfL --retry 3 -o "$JAR" https://github.com/detekt/detekt/releases/download/v1.23.8/detekt-cli-1.23.8-all.jar
echo "2ce2ff952e150baf28a29cda70a363b0340b3e81a55f43e51ec5edffc3d066c1  $JAR" | sha256sum -c --quiet -
java -jar "$JAR" --input app/app/src/main/java,app/wear/src/main/java,app/app/src/test/java --config app/detekt.yml --baseline app/detekt-baseline.xml "$@"
