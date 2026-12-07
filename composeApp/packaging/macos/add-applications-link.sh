#!/bin/bash
set -euo pipefail

# jpackage's Finder script can silently skip the installation alias in headless builds.
# Add a normal filesystem shortcut without requiring Finder automation permission.
image=$1
work_root=$2
test -f "$image"
mkdir -p "$work_root"
work=$(mktemp -d "$work_root/applications-link.XXXXXX")
mount_point="$work/volume"
mkdir "$mount_point"
mounted=false
detach_failed=false

detach_volume() {
    if hdiutil detach "$mount_point" -quiet; then
        mounted=false
    else
        detach_failed=true
        return 1
    fi
}

staging_is_detached() {
    # A failed attach can leave a device for the image even without a mount-point.
    hdiutil info -plist | python3 -c '
import os, plistlib, sys
image, volume = map(os.path.realpath, sys.argv[1:])
images = plistlib.loads(sys.stdin.buffer.read())["images"]
if not isinstance(images, list):
    sys.exit(1)
for entry in images:
    if os.path.realpath(entry["image-path"]) == image:
        sys.exit(1)
    for device in entry["system-entities"]:
        mount = device.get("mount-point")
        if mount and os.path.realpath(mount) == volume:
            sys.exit(1)
' "$work/writable.dmg" "$mount_point"
}

cleanup() {
    local status=$?
    if "$mounted" && ! "$detach_failed"; then
        detach_volume || status=1
    fi
    if "$detach_failed" || ! staging_is_detached; then
        echo "Could not verify packaging volume detached; retained staging directory: $work" >&2
        exit 1
    fi
    if [[ $status -eq 0 ]]; then
        mv -f "$work/complete.dmg" "$image"
    fi
    rm -rf "$work"
    exit "$status"
}
trap cleanup EXIT

hdiutil convert "$image" -format UDRW -o "$work/writable.dmg" -quiet
hdiutil attach "$work/writable.dmg" -readwrite -nobrowse -mountpoint "$mount_point" -quiet
mounted=true
if [[ ! -e "$mount_point/Applications" && ! -L "$mount_point/Applications" ]]; then
    ln -s /Applications "$mount_point/Applications"
fi
test -e "$mount_point/Applications"
detach_volume
hdiutil convert "$work/writable.dmg" -format UDZO -o "$work/complete.dmg" -quiet
