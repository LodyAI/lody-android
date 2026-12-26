"""Exercise SDK and default packaging in the same checkout without cleaning."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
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


def verify_switch(first, second):
    """Exercise both first switches with real Kotlin incremental state, without a clean."""
    binding = Path("uniffi/lody_mobile_uniffi/lody_mobile_uniffi.kt")
    if (first / binding).read_bytes() == (second / binding).read_bytes():
        raise ValueError("Use two unpacked SDKs with different UniFFI bindings")

    task = ":app:compileDebugKotlin"

    def compile_sdk(sdk, *args):
        result = subprocess.run(
            ["./gradlew", "--console=plain", "--no-build-cache", "-Pkotlin.incremental=true",
             "-Pkotlin.compiler.execution.strategy=in-process", f"-Plody.debugRustSdk={sdk}",
             task, *args],
            cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
        )
        print(result.stdout, flush=True)
        result.check_returncode()
        return result.stdout

    for source, target in [(first, second), (second, first)]:
        print(f"Testing {source} -> {target}", flush=True)
        # Reset only the starting compile. The switch and repeat must use normal task history.
        compile_sdk(source, "--rerun")
        with TemporaryDirectory() as tmp:
            # Simulate unpacking identical bindings at a new path alongside an unrelated
            # Kotlin edit. Without the root input, Gradle records the new path while
            # Kotlin still associates the unchanged declarations with the old one.
            unpacked = Path(tmp).resolve()
            shutil.copytree(source / "uniffi", unpacked / "uniffi")
            (unpacked / "uniffi/SdkSwitchFixture.kt").write_text(
                "package fixture\ninternal const val SDK_SWITCH_FIXTURE = 1\n")
            compile_sdk(unpacked)
            compile_sdk(target)
            if f"> Task {task} UP-TO-DATE" not in compile_sdk(target):
                raise RuntimeError("Unchanged SDK triggered another compilation")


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
    if len(sys.argv) == 4 and sys.argv[1] == "--switch":
        verify_switch(Path(sys.argv[2]).resolve(), Path(sys.argv[3]).resolve())
    elif len(sys.argv) == 2:
        verify(Path(sys.argv[1]).resolve())
    else:
        sys.exit("Usage: python3 verification/rust-sdk.py <archive> | --switch <sdk-dir-a> <sdk-dir-b>")
