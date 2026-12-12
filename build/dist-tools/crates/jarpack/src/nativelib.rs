// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The native-library selection rules of `nativeLib.kt`. They give the OS family and the architecture of an archive
//! entry. They also select the entries of a target platform and give the path of each one under `lib/native`.

use anyhow::{Result, bail};
use platform::{Arch, Os, Platform};

/// The architecture of a native file: one target architecture, or [`NativeArch::Universal`] for a file that every
/// architecture can use.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum NativeArch {
    Target(Arch),
    Universal,
}

impl NativeArch {
    /// `JvmArchitecture.dirName`, the directory of a jna or an async-profiler file. A universal file has none.
    pub const fn dir_name(self) -> &'static str {
        match self {
            Self::Target(arch) => arch.dir_name(),
            Self::Universal => "",
        }
    }

    /// `NativeFileArchitecture.compatibleWithTarget`: a universal file fits every target.
    fn fits(self, target: Arch) -> bool {
        match self {
            Self::Target(arch) => arch == target,
            Self::Universal => true,
        }
    }
}

/// A token of the `OsFamilyDetector` pattern: one OS family, or an Android or a Musl token, which names no family.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum FamilyToken {
    Family(Os),
    NoFamily,
}

/// Finds the family token of `entry_path` as the `OsFamilyDetector` pattern finds it, and returns the token and its
/// start. The pattern, with the Kotlin `IGNORE_CASE`, is:
///
/// ```text
/// (^|-|/)((?<macos>(darwin|mac|macos)[-/])|(?<win>win32-|(win|windows)[-/])|(?<android>linux-(android|musl)/)|(?<linux>linux[-/]))
/// ```
///
/// It is written by hand, because a crate dependency in the packer re-keys every packing action when the crate changes.
/// It gives the answer of a leftmost-first match. A token can start at 0 or after a `-` or a `/`. The leftmost start
/// that one alternative matches wins, and at that start the first alternative in the pattern order wins.
///
/// The Kotlin `IGNORE_CASE` also folds U+017F LATIN SMALL LETTER LONG S to `s`. This function folds ASCII case only, so
/// [`select`] refuses an entry that is not ASCII. A non-ASCII byte matches no token, and every start is a character
/// boundary.
pub(crate) fn find_family_token(entry_path: &str) -> Option<(FamilyToken, usize)> {
    let bytes = entry_path.as_bytes();
    (0..bytes.len())
        .filter(|&start| start == 0 || matches!(bytes[start - 1], b'-' | b'/'))
        .find_map(|start| family_token_at(&bytes[start..]).map(|token| (token, start)))
}

/// The first alternative of the family pattern that matches at the start of `text`, in the pattern order.
fn family_token_at(text: &[u8]) -> Option<FamilyToken> {
    let word_and_separator = |word: &str| starts_with_ignore_ascii_case(text, word) && matches!(text.get(word.len()), Some(b'-' | b'/'));
    if ["darwin", "mac", "macos"].into_iter().any(word_and_separator) {
        Some(FamilyToken::Family(Os::MacOS))
    } else if starts_with_ignore_ascii_case(text, "win32-") || ["win", "windows"].into_iter().any(word_and_separator) {
        Some(FamilyToken::Family(Os::Windows))
    } else if ["linux-android/", "linux-musl/"]
        .into_iter()
        .any(|token| starts_with_ignore_ascii_case(text, token))
    {
        Some(FamilyToken::NoFamily)
    } else if word_and_separator("linux") {
        Some(FamilyToken::Family(Os::Linux))
    } else {
        None
    }
}

fn starts_with_ignore_ascii_case(text: &[u8], prefix: &str) -> bool {
    text.get(..prefix.len())
        .is_some_and(|head| head.eq_ignore_ascii_case(prefix.as_bytes()))
}

/// `OsFamilyDetector.detectOsFamily`. It returns the family of the entry and the path prefix before the family token,
/// or `None` for an entry of no family. An Android or a Musl entry has no family.
///
/// It folds ASCII case only, and the Kotlin folds Unicode case. So it is not public, and [`select`] refuses a non-ASCII
/// entry before it calls this function.
pub(crate) fn detect_os_family(entry_path: &str) -> Option<(Os, &str)> {
    if !entry_path.contains('/') {
        // A native without a directory, like the skiko runtime files.
        let lower = entry_path.to_ascii_lowercase();
        let contains_any = |words: &[&str]| words.iter().any(|word| lower.contains(word));
        return if contains_any(&["darwin", "mac", "macos", "osx"]) {
            Some((Os::MacOS, ""))
        } else if contains_any(&["windows", "win32-", "win"]) {
            Some((Os::Windows, ""))
        } else if contains_any(&["linux"]) {
            if entry_path.contains("musl") { None } else { Some((Os::Linux, "")) }
        } else if entry_path == "icudtl.dat" {
            Some((Os::Windows, ""))
        } else {
            None
        };
    }
    // The leftmost match decides. An Android or a Musl match has no family, also when a later token names one.
    match find_family_token(entry_path)? {
        (FamilyToken::Family(os), start) => Some((os, &entry_path[..start])),
        (FamilyToken::NoFamily, _) => None,
    }
}

/// `determineArch`: the architecture of an entry from its directory, or `None` for an entry that names none.
pub fn determine_arch(os: Os, entry_path: &str) -> Option<NativeArch> {
    let Some(slash) = entry_path.find('/') else {
        return if entry_path.contains("x64") || entry_path.contains("x86_64") || entry_path.contains("win64") {
            Some(NativeArch::Target(Arch::X64))
        } else if entry_path.contains("aarch64") || entry_path.contains("arm64") {
            Some(NativeArch::Target(Arch::AArch64))
        } else if entry_path == "icudtl.dat" {
            Some(NativeArch::Universal)
        } else {
            None
        };
    };
    let os_and_arch = &entry_path[..slash];
    let slashes = entry_path.matches('/').count();
    if os_and_arch.ends_with("-aarch64") || entry_path.contains("/aarch64/") || os_and_arch.contains("arm64") {
        Some(NativeArch::Target(Arch::AArch64))
    } else if entry_path.contains("x86-64") || entry_path.contains("x86_64") || os_and_arch.contains("x64") {
        Some(NativeArch::Target(Arch::X64))
    } else if os == Os::MacOS && slashes == 1 {
        Some(NativeArch::Universal)
    } else if !os_and_arch.contains('-') && slashes == 1 {
        Some(NativeArch::Target(Arch::X64))
    } else {
        None
    }
}

/// `nativeLibraryRelativePath`: the path of a selected file under `lib/native`. Each library has its own rule.
pub fn relative_path(lib_name: &str, arch: NativeArch, file_name: &str, entry_path: &str) -> Result<String> {
    match lib_name {
        "async-profiler" => {
            if arch == NativeArch::Universal {
                Ok(file_name.to_string())
            } else {
                Ok(format!("{}/{file_name}", arch.dir_name()))
            }
        }
        "skiko-awt-runtime-all" => Ok(file_name.to_string()),
        "jna" => {
            if arch == NativeArch::Universal {
                bail!("a jna native file requires an architecture: {entry_path}");
            }
            Ok(format!("{}/{file_name}", arch.dir_name()))
        }
        _ => Ok(entry_path.to_string()),
    }
}

/// `getLibNameBySourceFile`: the Maven artifact name before the first dash-separated part that has a dot.
pub fn lib_name_from_file(file_name: &str) -> String {
    file_name
        .split('-')
        .take_while(|part| !part.contains('.'))
        .collect::<Vec<_>>()
        .join("-")
}

/// `isNativeDistributionEntry`: the archive entries that the packer moves out of a jar into `lib/native`.
pub fn is_native_entry(name: &str) -> bool {
    matches!(extension(name), ".jnilib" | ".dylib" | ".so" | ".tbd" | ".exe" | ".dll")
        || name.ends_with("pty4j-unix-spawn-helper")
        || name.ends_with("icudtl.dat")
}

/// The extension of `name`: the suffix from the last dot of the last slash-separated element, or the empty string.
pub(crate) fn extension(name: &str) -> &str {
    let element_start = name.rfind('/').map_or(0, |slash| slash + 1);
    match name[element_start..].rfind('.') {
        Some(dot) => &name[element_start + dot..],
        None => "",
    }
}

/// States the executable bit of a selected file of the OS `os`: a POSIX file without an extension runs directly.
pub fn is_executable(os: Os, file_name: &str) -> bool {
    os != Os::Windows && !file_name.contains('.')
}

/// One selected entry: its full name, the name after the common prefix, its OS and its architecture.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Match {
    pub path_with_prefix: String,
    pub path: String,
    pub os: Os,
    pub arch: NativeArch,
}

/// The library whose agents a plugin keeps for every platform. `unpackNativeLibraries` of `nativeLib.kt` sets no
/// target for it, because the profiler copies the agent of a remote target to that machine.
pub const ALL_PLATFORMS_LIB: &str = "async-profiler";

impl Match {
    /// The last path component of the entry.
    pub fn file_name(&self) -> &str {
        match self.path.rfind('/') {
            Some(slash) => &self.path[slash + 1..],
            None => &self.path,
        }
    }
}

/// `NativeFilesMatcher` for one target platform. All native entries must share one path prefix before their family
/// token. The function skips an entry of another OS, of an architecture that does not fit, or of no architecture.
pub fn select<S: AsRef<str>>(entries: &[S], target: Platform) -> Result<Vec<Match>> {
    select_for(entries, Some(target))
}

/// `NativeFilesMatcher` without a target: the entries of every family and architecture. It skips only an entry of no
/// family or of no architecture.
pub fn select_all<S: AsRef<str>>(entries: &[S]) -> Result<Vec<Match>> {
    select_for(entries, None)
}

fn select_for<S: AsRef<str>>(entries: &[S], target: Option<Platform>) -> Result<Vec<Match>> {
    let mut matches = Vec::new();
    let mut prefix: Option<&str> = None;
    for entry in entries {
        let entry = entry.as_ref();
        if !entry.is_ascii() {
            bail!("the native entry {entry:?} is not ASCII, and the family match folds ASCII case only");
        }
        let Some((entry_os, entry_prefix)) = detect_os_family(entry) else {
            continue;
        };
        if let Some(prefix) = prefix
            && prefix != entry_prefix
        {
            bail!("all native runtimes should have common path prefix; {entry:?} does not match {prefix:?}");
        }
        prefix = Some(entry_prefix);
        if target.is_some_and(|target| entry_os != target.os) {
            continue;
        }
        let entry_path = &entry[entry_prefix.len()..];
        let Some(entry_arch) = determine_arch(entry_os, entry_path) else {
            continue;
        };
        if target.is_some_and(|target| !entry_arch.fits(target.arch)) {
            continue;
        }
        matches.push(Match {
            path_with_prefix: entry.to_string(),
            path: entry_path.to_string(),
            os: entry_os,
            arch: entry_arch,
        });
    }
    Ok(matches)
}

#[cfg(test)]
mod tests;
