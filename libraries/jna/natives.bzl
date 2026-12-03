"""The native entries of the JNA jar, which the JNA plugin keeps out of the jar and puts into `lib/jna`.

The build scripts do the same for the library `jna`, see `nativeLib.kt` in `platform/build-scripts`. The files are not signed.
The OS-specific builders of the build scripts sign them in the OS-specific directory.
"""

# The prefix of each native entry in `jna.jar`.
JNA_NATIVE_ENTRY_PREFIX = "com/sun/jna/"

# Each entry of `jna.jar` that `isNativeDistributionEntry` in `JarPackager.kt` calls native, without `JNA_NATIVE_ENTRY_PREFIX`.
# The build scripts leave these entries out of the jar.
JNA_NATIVE_ENTRIES = [
    "darwin-aarch64/libjnidispatch.jnilib",
    "darwin-x86-64/libjnidispatch.jnilib",
    "dragonflybsd-x86-64/libjnidispatch.so",
    "freebsd-aarch64/libjnidispatch.so",
    "freebsd-x86/libjnidispatch.so",
    "freebsd-x86-64/libjnidispatch.so",
    "linux-aarch64/libjnidispatch.so",
    "linux-arm/libjnidispatch.so",
    "linux-armel/libjnidispatch.so",
    "linux-loongarch64/libjnidispatch.so",
    "linux-mips64el/libjnidispatch.so",
    "linux-ppc/libjnidispatch.so",
    "linux-ppc64le/libjnidispatch.so",
    "linux-riscv64/libjnidispatch.so",
    "linux-s390x/libjnidispatch.so",
    "linux-x86/libjnidispatch.so",
    "linux-x86-64/libjnidispatch.so",
    "openbsd-x86-64/libjnidispatch.so",
    "sunos-sparc/libjnidispatch.so",
    "sunos-sparcv9/libjnidispatch.so",
    "sunos-x86/libjnidispatch.so",
    "sunos-x86-64/libjnidispatch.so",
    "win32-aarch64/jnidispatch.dll",
    "win32-x86/jnidispatch.dll",
    "win32-x86-64/jnidispatch.dll",
]

# The native file of each `IJ_TARGET_PLATFORMS` entry. `path` is in `JNA_NATIVE_ENTRIES`.
# The file goes to `lib/jna/<arch_dir>/`, as `nativeLibraryRelativePath` in `nativeLib.kt` puts it.
JNA_PLATFORM_NATIVES = {
    "darwin_aarch64": struct(path = "darwin-aarch64/libjnidispatch.jnilib", arch_dir = "aarch64"),
    "darwin_x64": struct(path = "darwin-x86-64/libjnidispatch.jnilib", arch_dir = "amd64"),
    "linux_aarch64": struct(path = "linux-aarch64/libjnidispatch.so", arch_dir = "aarch64"),
    "linux_x64": struct(path = "linux-x86-64/libjnidispatch.so", arch_dir = "amd64"),
    "windows_aarch64": struct(path = "win32-aarch64/jnidispatch.dll", arch_dir = "aarch64"),
    "windows_x64": struct(path = "win32-x86-64/jnidispatch.dll", arch_dir = "amd64"),
}

def jna_native_file_name(platform):
    """The file name of the native file of `platform`, an `IJ_TARGET_PLATFORMS` entry."""
    return JNA_PLATFORM_NATIVES[platform].path.rpartition("/")[2]

def jna_native_entry(platform):
    """The entry of the native file of `platform` in `jna.jar`."""
    return JNA_NATIVE_ENTRY_PREFIX + JNA_PLATFORM_NATIVES[platform].path

def jna_native_directory(platform):
    """The directory of the native file of `platform` in the JNA plugin."""
    return "lib/jna/" + JNA_PLATFORM_NATIVES[platform].arch_dir

# The AIX entries of `jna.jar`, without `JNA_NATIVE_ENTRY_PREFIX`. They are not native for `isNativeDistributionEntry`, but
# `getIgnoredNames` in `librarySourcesFilter.kt` drops them, so the build scripts leave them out of the jar too.
JNA_IGNORED_ENTRIES = [
    "aix-ppc/libjnidispatch.a",
    "aix-ppc64/libjnidispatch.a",
]

# The `packed_deps_entry_renaming` rules of `jna.jar` that skip each entry of `JNA_NATIVE_ENTRIES` and `JNA_IGNORED_ENTRIES`.
JNA_NATIVE_ENTRY_SKIPS = {
    "jna.jar!/" + JNA_NATIVE_ENTRY_PREFIX + entry: "$skip"
    for entry in JNA_NATIVE_ENTRIES + JNA_IGNORED_ENTRIES
}
