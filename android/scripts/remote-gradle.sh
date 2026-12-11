#!/usr/bin/env bash
# Run Gradle on a remote Docker host that has the Android toolchain image, the way Justin's builds run on his build desktop
# (never Gradle on the small production server). Generic: set BUILD_HOST (ssh target) and it works on any Docker box.
#   BUILD_HOST=user@host scripts/remote-gradle.sh testDebugUnitTest
#   BUILD_HOST=user@host scripts/remote-gradle.sh --tests '*FooTest' testDebugUnitTest      (any Gradle args)
#   BUILD_HOST=user@host MODE=ci scripts/remote-gradle.sh                                    (the CI sequence at 4 GB)
# The remote login shell may be fish: every remote command goes through `bash -s` on stdin, never as ssh arguments.
# No secrets are ever sent (no keystore, no tokens): this is for tests and debug/unsigned builds only.
set -euo pipefail
: "${BUILD_HOST:?set BUILD_HOST=user@build-host}"
REMOTE_DIR="${REMOTE_DIR:-android-build}"          # relative to the remote $HOME
VOLUME="${VOLUME:-android-gradle-home}"            # docker volume = Gradle + SDK caches, survives runs
MODE="${MODE:-fast}"
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO"
TAG="$(cat ci/Dockerfile ci/setup.sh | sha256sum | cut -c1-12)"; IMAGE="android-ci:${TAG}"   # rebuilt only when the toolchain files change

ssh "$BUILD_HOST" bash -s <<< "mkdir -p ~/$REMOTE_DIR/src ~/$REMOTE_DIR/ci-ctx"
rsync -a --delete --exclude .git/ --exclude build/ --exclude .gradle/ --exclude .kotlin/ --exclude build-out/ \
      --exclude local.properties --exclude '*.jks' --exclude '*.keystore' --exclude keystore.properties \
      "$REPO"/ "$BUILD_HOST:$REMOTE_DIR/src/"
rsync -a --delete ci/ "$BUILD_HOST:$REMOTE_DIR/ci-ctx/"

if [ "$MODE" = ci ]; then
  LIMITS="--memory=4g --memory-swap=4g --cpus=4"
  SEQ="./gradlew --stacktrace clean && ./gradlew --stacktrace testDebugUnitTest && ./gradlew --stacktrace assembleDebug && ./gradlew --stacktrace assembleRelease"
else
  LIMITS="--memory=8g --cpus=8"
  SEQ="./gradlew -Dorg.gradle.jvmargs='-Xmx4g -XX:MaxMetaspaceSize=768m' -Dorg.gradle.workers.max=4 --max-workers=4 -Dorg.gradle.parallel=true -Dorg.gradle.caching=true --stacktrace ${*:-testDebugUnitTest}"
fi

set +e
{ printf 'IMAGE=%q VOLUME=%q RD="$HOME/"%q LIMITS=%q SEQ=%q\n' "$IMAGE" "$VOLUME" "$REMOTE_DIR" "$LIMITS" "$SEQ"
  cat <<'REMOTE'
exec 8>"$HOME/.android-build.lock"; flock -w 3600 8 || { echo "could not get ~/.android-build.lock"; exit 99; }   # one Gradle container on the host, across all repos
exec 9>"$RD/.lock"; flock -w 3600 9 || { echo "could not get the build lock (another build is running)"; exit 99; }   # ONE build at a time
docker image inspect "$IMAGE" >/dev/null 2>&1 || docker build -q -t "$IMAGE" "$RD/ci-ctx" || exit 98
if ! docker volume inspect "$VOLUME" >/dev/null 2>&1; then
  docker volume create "$VOLUME" >/dev/null
  docker run --rm -v "$VOLUME":/h --user 0:0 "$IMAGE" chown 1000:1000 /h
fi
docker run --rm $LIMITS --user 1000:1000 -e HOME=/home/builder -v "$VOLUME":/home/builder -v "$RD/src":/work -w /work "$IMAGE" bash -c '
  set +e; chmod +x gradlew; '"$SEQ"'; rc=$?
  echo "memory.peak=$(( $(cat /sys/fs/cgroup/memory.peak 2>/dev/null || echo 0) / 1048576 )) MiB"; exit $rc'
REMOTE
} | ssh -o ServerAliveInterval=30 "$BUILD_HOST" bash -s
rc=${PIPESTATUS[1]}
set -e
mkdir -p build-out
for p in app/build/outputs/apk app/build/outputs/mapping app/build/reports/tests app/build/test-results; do
  mkdir -p "build-out/$p"; rsync -a --delete --ignore-missing-args "$BUILD_HOST:$REMOTE_DIR/src/$p/" "build-out/$p/" 2>/dev/null || true
done
echo "== exit $rc; APKs/reports under build-out/ (test XML: build-out/app/build/test-results/)"
exit $rc
