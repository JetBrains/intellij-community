"""The native entries of the skiko runtime jar, which the Compose plugin keeps out of the jar and puts into `lib/skiko-awt-runtime-all`.

The build scripts do the same for the library `skiko-awt-runtime-all`, see `nativeLib.kt` in `platform/build-scripts`. The files are
not signed. The OS-specific builders of the build scripts sign them in the OS-specific directory.
"""

# The native files of each `IJ_TARGET_PLATFORMS` entry, at the root of `skiko-awt-runtime-all.jar`. The build scripts put each file
# into `lib/skiko-awt-runtime-all/` without a directory, see `nativeLibraryRelativePath` in `nativeLib.kt`. `icudtl.dat` is a data
# file for each Windows architecture.
SKIKO_PLATFORM_NATIVES = {
    "darwin_aarch64": ["libskiko-macos-arm64.dylib"],
    "darwin_x64": ["libskiko-macos-x64.dylib"],
    "linux_aarch64": ["libskiko-linux-arm64.so"],
    "linux_x64": ["libskiko-linux-x64.so"],
    "windows_aarch64": ["skiko-windows-arm64.dll", "icudtl.dat"],
    "windows_x64": ["skiko-windows-x64.dll", "icudtl.dat"],
}

# Each entry of `skiko-awt-runtime-all.jar` that `isNativeDistributionEntry` in `JarPackager.kt` calls native.
# The build scripts leave these entries out of the jar. The `.sha256` entries stay in the jar.
SKIKO_NATIVE_ENTRIES = sorted({entry: None for entries in SKIKO_PLATFORM_NATIVES.values() for entry in entries}.keys())

# The `packed_deps_entry_renaming` rules of `skiko-awt-runtime-all.jar` that skip each entry of `SKIKO_NATIVE_ENTRIES`.
SKIKO_NATIVE_ENTRY_SKIPS = {"skiko-awt-runtime-all.jar!/" + entry: "$skip" for entry in SKIKO_NATIVE_ENTRIES}
