#!/bin/sh
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
MOD=$(cd "$HERE/../.." && pwd)
ANDROID_JAR=${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}
JSON_JAR=${JSON_JAR:-/usr/share/java/com.android.json.jar}
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
javac --release 8 -Xlint:-options -nowarn -encoding UTF-8 -cp "$JSON_JAR:$ANDROID_JAR" -d "$T" \
    "$MOD/app/java/io/github/kombatant/comfortreloaded/ComfortConfig.java" \
    "$MOD/app/java/io/github/kombatant/comfortreloaded/ComfortPolicy.java" \
    "$MOD/app/java/io/github/kombatant/comfortreloaded/OccupantSignalProbe.java" \
    "$MOD/app/java/io/github/kombatant/comfortreloaded/CarLink.java" \
    "$MOD/app/java/io/github/kombatant/comfortreloaded/HcanJar.java" \
    "$MOD/app/java/io/github/kombatant/comfortreloaded/DaemonLog.java" \
    "$HERE/ComfortPolicyTest.java"
java -cp "$T:$JSON_JAR:$ANDROID_JAR" io.github.kombatant.comfortreloaded.ComfortPolicyTest
