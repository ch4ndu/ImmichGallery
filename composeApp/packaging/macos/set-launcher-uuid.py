"""Give the shared jpackage launcher an app-specific build UUID (Apple TN3178)."""

import plistlib
import subprocess
import sys
import uuid
from pathlib import Path


def launcher_uuid(executable):
    lines = subprocess.check_output(["dwarfdump", "--uuid", executable], text=True).splitlines()
    if len(lines) != 1 or not lines[0].startswith("UUID: "):
        sys.exit("Expected one UUID in the host-architecture jpackage launcher")
    return uuid.UUID(lines[0].split()[1])


app = Path(sys.argv[1])
info = plistlib.loads((app / "Contents/Info.plist").read_bytes())
launcher = app / "Contents/MacOS" / info["CFBundleExecutable"]
signature = subprocess.check_output(["codesign", "-dv", app], stderr=subprocess.STDOUT, text=True)
if "Signature=adhoc" not in signature.splitlines():
    sys.exit("Refusing to replace a certificate signature. Set the UUID before certificate signing.")

original = launcher_uuid(launcher)
unique = uuid.uuid5(original, info["CFBundleIdentifier"])
# LC_UUID (0x1b), command size (24), then 16 UUID bytes on both arm64 and x86_64.
command = bytes.fromhex("1b000000 18000000") + original.bytes
data = launcher.read_bytes()
if data.count(command) != 1:
    sys.exit("Expected exactly one matching Mach-O LC_UUID command")
launcher.write_bytes(data.replace(command, command[:8] + unique.bytes))

# Compose already signed the app. Keep its hardened runtime and JVM entitlements.
subprocess.run([
    "codesign", "--force", "--sign", "-", "--preserve-metadata=identifier,entitlements,flags,runtime",
    app,
], check=True)
subprocess.run(["codesign", "--verify", "--strict", app], check=True)
if launcher_uuid(launcher) != unique:
    sys.exit("Unexpected launcher UUID after signing")
print(f"macOS launcher UUID: {original} -> {unique}")
