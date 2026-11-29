#!/bin/sh
# Host tests for the daemon backend (CarCommands, CarLink wire, CarSettings, CarLinkServer).
# Compiles against android.jar; runs with Android's real org.json in front of android.jar's stubs.
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
ANDROID_JAR=${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}
JSON_JAR=${JSON_JAR:-/usr/share/java/com.android.json.jar}
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
J=$ROOT/app/java/io/github/kombatant/comfortreloaded
javac --release 8 -Xlint:-options -nowarn -encoding UTF-8 -cp "$JSON_JAR:$ANDROID_JAR" -d "$T" \
    "$J"/CarLink.java "$J"/CarCommands.java "$J"/CarSettings.java "$J"/CarLinkServer.java "$J"/GenFiveCar.java \
    "$J"/ComfortPolicy.java "$J"/ComfortConfig.java "$J"/OccupantSignalProbe.java "$J"/WelcomeDaemon.java \
    "$J"/ComfortEngine.java "$J"/CabinPushBridge.java "$J"/ComfortService.java "$J"/TempFollower.java \
    "$J"/HcanJar.java "$J"/DaemonLog.java \
    "$HERE/CarLinkTest.java" "$HERE/TempFollowerTest.java"
java -cp "$T:$JSON_JAR:$ANDROID_JAR" io.github.kombatant.comfortreloaded.CarLinkTest
java -cp "$T:$JSON_JAR:$ANDROID_JAR" io.github.kombatant.comfortreloaded.TempFollowerTest
