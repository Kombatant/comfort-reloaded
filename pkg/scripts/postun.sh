#!/system/bin/sh
# Runs on uninstall and before an update. The owner's settings.json stays so an update keeps them;
# only the daemon's dalvik cache is removed. NEMESIS's Wipe removes /data/nemesis entirely.
U=/data/nemesis/userdata/comfort-reloaded
for f in "$U"/run/dalvik-cache/*; do
    [ -f "$f" ] && rm "$f"
done
exit 0
