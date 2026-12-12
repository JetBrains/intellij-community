// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::{HashMap, HashSet};
use std::path::Path;

use anyhow::{Context as _, Result, anyhow, bail};
use platform::Platform;

use crate::merge::{MergeSpec, Source};
use crate::nativelib;
use crate::reader::{Entry, Jar};
use crate::{EntryFilter, library_name_filter};

/// The natives reservation of one `output=` group: the jar leaves out every native entry of one library.
///
/// A `content_module_jar` packs its jar this way, so the jar does not depend on the platform. The native files tool
/// writes the files of each platform from the same library with [`plan`].
///
/// `JarPackager` does the same for a native library such as jna, pty4j, skiko or async-profiler. The name of each
/// native entry is claimed, so a later source cannot add another copy. The pack writes neither the bytes nor an index
/// record of such an entry.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct NativeSpec {
    /// The Maven artifact name. It selects the native source among the `library=` lines by
    /// [`nativelib::lib_name_from_file`] of the jar file name.
    pub lib_name: String,
}

impl NativeSpec {
    pub(crate) fn validate(&self, output: &Path) -> Result<()> {
        if self.lib_name.is_empty() {
            bail!("{}: incomplete native reservation", output.display());
        }
        Ok(())
    }
}

impl MergeSpec {
    /// The position of the one `library=` source of the native library. Zero or two are an error. With zero, the
    /// reservation reserves nothing. With two, the natives of one library stay in the jar.
    pub(crate) fn native_source_index(&self, native: &NativeSpec) -> Result<usize> {
        let mut index: Option<(usize, &Path)> = None;
        for (i, source) in self.sources.iter().enumerate() {
            let Source::Jar {
                path,
                filter: EntryFilter::Library,
                ..
            } = source
            else {
                continue;
            };
            if nativelib::lib_name_from_file(&file_name(path)) != native.lib_name {
                continue;
            }
            if let Some((_, previous)) = index {
                bail!(
                    "{}: two library sources of the native library {}: {} and {}",
                    self.output.display(),
                    native.lib_name,
                    previous.display(),
                    path.display()
                );
            }
            index = Some((i, path));
        }
        index.map(|(i, _)| i).ok_or_else(|| {
            anyhow!(
                "{}: no library source of the native library {}",
                self.output.display(),
                native.lib_name
            )
        })
    }
}

/// The natives state of one merge: the position of the native source, and the names of its native entries.
pub(crate) struct NativeMerge<'a> {
    pub(crate) index: usize,
    /// The merge claims each name and writes neither its bytes nor its index record.
    pub(crate) reserved: HashSet<&'a str>,
}

impl<'a> NativeMerge<'a> {
    pub(crate) fn new(index: usize) -> Self {
        NativeMerge {
            index,
            reserved: HashSet::new(),
        }
    }

    /// Reserves the name of each [`native_entries`] entry of the native source, which is a library source. A source
    /// without one is an error, because the reservation has no use for it.
    pub(crate) fn reserve(&mut self, jar: &'a Jar, path: &Path) -> Result<()> {
        self.reserved.extend(native_entries(jar).iter().map(|entry| entry.name));
        if self.reserved.is_empty() {
            bail!("{} holds no native entry", path.display());
        }
        Ok(())
    }
}

/// The native entries of a library jar in central-directory order, each name once: the entries that
/// [`library_name_filter`] keeps and [`nativelib::is_native_entry`] accepts. The merge reserves these names, and the
/// native files tool plans the files from them.
pub fn native_entries(jar: &Jar) -> Vec<Entry<'_>> {
    let mut seen = HashSet::new();
    jar.entries()
        .filter(|entry| library_name_filter(entry.name) && nativelib::is_native_entry(entry.name) && seen.insert(entry.name))
        .collect()
}

/// The platforms whose native files [`plan`] selects.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Target {
    /// The files of one platform.
    Platform(Platform),
    /// The files of every OS and every architecture.
    All,
}

/// One native file of a [`plan`]: the jar entry, its path below the root of the tree, and its mode.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct NativeFile {
    pub entry_name: String,
    /// A slash path that [`distpath::validate_entry_name`] accepts.
    pub relative_path: String,
    /// The mode that `JarPackager` sets: 0755 for a POSIX file without an extension, which runs directly, and 0644 for
    /// all other files.
    pub mode: u32,
}

/// Plans the native files of the library `lib_name` for `target`, from its native entries in central-directory order.
///
/// The selection and the layout are the rules of [`nativelib`]. The agents of [`nativelib::ALL_PLATFORMS_LIB`] go into
/// the plan of every target, as `unpackNativeLibraries` keeps them. A target without a matching entry gives an empty
/// plan. The function refuses a path that is not a safe entry name and two entries of one path, so a caller writes
/// nothing for a refused plan.
pub fn plan<S: AsRef<str>>(lib_name: &str, entries: &[S], target: Target) -> Result<Vec<NativeFile>> {
    let matches = match target {
        Target::Platform(platform) if lib_name != nativelib::ALL_PLATFORMS_LIB => nativelib::select(entries, platform),
        _ => nativelib::select_all(entries),
    }?;
    let mut claimed: HashMap<String, &str> = HashMap::with_capacity(matches.len());
    let mut files = Vec::with_capacity(matches.len());
    for found in &matches {
        let relative_path = nativelib::relative_path(lib_name, found.arch, found.file_name(), &found.path)?;
        // The path comes from an archive entry name and becomes a file path.
        distpath::validate_entry_name(&relative_path).with_context(|| found.path_with_prefix.clone())?;
        if let Some(previous) = claimed.get(&relative_path) {
            bail!(
                "two native entries select {relative_path:?}: {previous} and {}",
                found.path_with_prefix
            );
        }
        claimed.insert(relative_path.clone(), &found.path_with_prefix);
        files.push(NativeFile {
            entry_name: found.path_with_prefix.clone(),
            relative_path,
            mode: if nativelib::is_executable(found.os, found.file_name()) {
                0o755
            } else {
                0o644
            },
        });
    }
    Ok(files)
}

pub(crate) fn file_name(path: &Path) -> String {
    path.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default()
}

#[cfg(test)]
mod tests;
