#!/system/bin/sh
# comfort-reloaded/comfortd: Comfort Reloaded's daemon.
# NEMESIS's service manager runs this as uid 1000 (uid=system) and restarts it if it dies.
# It runs WelcomeDaemon from the package's APK with app_process: the startup notice fast path,
# the cabin telemetry bridge, and the seat / wheel / startup-notice commands for the Comfort app.
P=/data/nemesis/apps/comfort-reloaded
U=/data/nemesis/userdata/comfort-reloaded
while [ "$(getprop sys.boot_completed)" != 1 ]; do
    sleep 1
done
if [ ! -f "$P/app/ComfortReloaded.apk" ]; then
    echo "comfortd: $P/app/ComfortReloaded.apk is missing: install Comfort Reloaded again"
    exit 1
fi
[ -d "$U/run/dalvik-cache" ] || mkdir "$U/run/dalvik-cache" 2>/dev/null
export ANDROID_ROOT=/system
export ANDROID_DATA=$U/run
if [ -z "$BOOTCLASSPATH" ] && [ -r /init.environ.rc ]; then
    # the firmware's own value (init exports it from here); mksh builtins only
    while read _k _n _v; do
        if [ "$_k" = export ] && [ "$_n" = BOOTCLASSPATH ] && [ -n "$_v" ]; then
            export BOOTCLASSPATH="$_v"
            echo "comfortd: BOOTCLASSPATH was unset, read it from /init.environ.rc"
            break
        fi
    done < /init.environ.rc
fi
if [ -z "$BOOTCLASSPATH" ]; then
    export BOOTCLASSPATH=/system/framework/core.jar:/system/framework/conscrypt.jar:/system/framework/okhttp.jar:/system/framework/core-junit.jar:/system/framework/bouncycastle.jar:/system/framework/ext.jar:/system/framework/framework.jar:/system/framework/framework2.jar:/system/framework/telephony-common.jar:/system/framework/voip-common.jar:/system/framework/mms-common.jar:/system/framework/android.policy.jar:/system/framework/services.jar:/system/framework/apache-xml.jar:/system/framework/webviewchromium.jar:/system/framework/automotive.jar
    echo "comfortd: BOOTCLASSPATH was unset, using the Gen5W default"
fi
export CLASSPATH=$P/app/ComfortReloaded.apk
echo "comfortd: starting as $(id)"
exec app_process /system/bin --nice-name=comfortd io.github.kombatant.comfortreloaded.WelcomeDaemon
