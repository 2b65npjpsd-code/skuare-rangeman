#!/usr/bin/env sh
# Builds the Skuare Rangeman debug APK.
#
#   ./rangeman/build-rangeman.sh           # uses your Android SDK if ANDROID_HOME is set, else Docker
#   ./rangeman/build-rangeman.sh --docker  # always builds in Docker (e.g. on a TrueNAS SCALE shell)
#
# The APK ends up in rangeman/out/skuare-rangeman-debug.apk.
set -eu
cd "$(dirname "$0")/.."
mkdir -p rangeman/out

if [ "${1:-}" != "--docker" ] && [ -n "${ANDROID_HOME:-}" ] && command -v java >/dev/null 2>&1; then
	./gradlew :composeApp:assembleDebug
else
	command -v docker >/dev/null 2>&1 || { echo "Needs Docker, or ANDROID_HOME and a JDK 21"; exit 1; }
	docker build -t skuare-rangeman-build rangeman
	# The Gradle cache volume makes a second build much faster
	docker run --rm \
		-v "$PWD":/src \
		-v skuare-rangeman-gradle:/root/.gradle \
		skuare-rangeman-build ./gradlew --no-daemon :composeApp:assembleDebug
fi

cp composeApp/build/outputs/apk/debug/composeApp-debug.apk rangeman/out/skuare-rangeman-debug.apk
echo "Built rangeman/out/skuare-rangeman-debug.apk"
echo "Install with: adb install -r rangeman/out/skuare-rangeman-debug.apk"
