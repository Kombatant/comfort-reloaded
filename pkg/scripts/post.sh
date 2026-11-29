#!/system/bin/sh
# The daemon (uid 1000) keeps its settings and its dalvik cache here. Outside the package folder,
# because an update removes the old version's folder and app data before installing the new one.
U=/data/nemesis/userdata/comfort-reloaded
[ -d /data/nemesis/userdata ] || mkdir /data/nemesis/userdata
chmod 0755 /data/nemesis/userdata
for d in "$U" "$U/run" "$U/run/dalvik-cache"; do
    [ -d "$d" ] || mkdir "$d"
    chown 1000:1000 "$d"
    chmod 0700 "$d"
done
# coming from the nemesis_comfort build: keep the owner's settings
OLD=/data/nemesis/userdata/nemesis_comfort/settings.json
if [ ! -f "$U/settings.json" ] && [ -f "$OLD" ]; then
    cat "$OLD" > "$U/settings.json"
    echo "Comfort Reloaded: kept your settings from nemesis_comfort"
fi
[ -f "$U/settings.json" ] && chown 1000:1000 "$U/settings.json"
# the new APK's code replaces the old: drop the daemon's old optimized copy
for f in "$U"/run/dalvik-cache/*; do
    [ -f "$f" ] && rm "$f"
done
echo "Comfort Reloaded installed. Open it to set it up; startup notice dismissal is off until you turn it on."
exit 0
