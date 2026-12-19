"""Exercise SDK and default packaging in the same checkout without cleaning."""
import os
from pathlib import Path
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
OUTPUTS = ROOT / "app/build/outputs"
LIBRARY = "liblody_mobile_uniffi.so"
ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64"}
BINDINGS = (b"Luniffi/lody_mobile_uniffi/MobileLodyClient;",
            b"Luniffi/lody_mobile_uniffi/Lody_mobile_uniffiKt;")


def check_package(path, enabled):
    with zipfile.ZipFile(OUTPUTS / path) as package:
        prefix = "base/" if path.endswith(".aab") else ""
        libraries = [name for name in package.namelist() if name.endswith("/" + LIBRARY)]
        expected = [f"{prefix}lib/{abi}/{LIBRARY}" for abi in ABIS] if enabled else []
        if sorted(libraries) != sorted(expected):
            raise RuntimeError(f"Unexpected Rust libraries in {path}: {libraries}")
        dex = [name for name in package.namelist() if name.endswith(".dex")]
        found = set()
        for name in dex:
            data = package.read(name)
            found.update(binding for binding in BINDINGS if binding in data)
        if not dex or found != (set(BINDINGS) if enabled else set()):
            raise RuntimeError(f"Unexpected Kotlin bindings in {path}: {found}")


def verify(archive):
    env = os.environ.copy()
    for key in ("ANDROID_KEYSTORE_PATH", "ANDROID_KEYSTORE_PASSWORD", "ANDROID_KEY_ALIAS", "ANDROID_KEY_PASSWORD"):
        env.pop(key, None)
    for variant, tasks, paths in [
        ("debug", [":app:assembleDebug"], ["apk/debug/app-debug.apk"]),
        ("release", [":app:assembleRelease", ":app:bundleRelease"],
         ["apk/release/app-release-unsigned.apk", "bundle/release/app-release.aab"]),
    ]:
        subprocess.run(["node", "scripts/build-with-sdk.mjs", variant, str(archive)],
                       cwd=ROOT, env=env, check=True)
        for path in paths:
            check_package(path, True)
        subprocess.run(["./gradlew", *tasks], cwd=ROOT, env=env, check=True)
        for path in paths:
            check_package(path, False)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("Usage: python3 verification/rust-sdk.py <downloaded Android SDK archive>")
    verify(Path(sys.argv[1]).resolve())
