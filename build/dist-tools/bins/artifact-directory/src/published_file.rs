// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The published name and the checksums of one archive or installer.
//!
//! Bazel gives each file the name of its target, because the published name depends on the build number and on the
//! version of the product. This module resolves the published name and states it with the checksums.

use std::fs;
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use appinfo::ApplicationInfo;
use checksums::{ArchiveChecksums, Checksums};

/// The build number and the version that the placeholders of a name stand for.
pub(crate) struct NameValues<'a> {
    pub(crate) build_number: &'a str,
    pub(crate) application_info: &'a ApplicationInfo,
}

impl NameValues<'_> {
    /// Resolves the placeholders of `template`:
    ///
    /// - `@BUILD_NUMBER@` is the build number, and `@build_number@` is the build number in lower case.
    /// - `@VERSION@` is the version and its suffix without spaces, such as `2027.1-EAP1D`.
    /// - `@SNAP_VERSION@` is the version of a snap package, such as `2027.1-EAP-1-D`.
    pub(crate) fn resolve(&self, template: &str) -> Result<String> {
        let name = template
            .replace("@BUILD_NUMBER@", self.build_number)
            .replace("@build_number@", &self.build_number.to_lowercase())
            .replace("@VERSION@", &self.version(""))
            .replace("@SNAP_VERSION@", &self.version("-"));
        if name.is_empty() || name.contains(['@', '/', '\\']) {
            bail!("the name {template:?} gives {name:?}, which is not the name of a published file");
        }
        Ok(name)
    }

    /// The version and its suffix, with `space` in place of each space of the suffix.
    fn version(&self, space: &str) -> String {
        let info = self.application_info;
        let version = format!("{}.{}", info.major_version, info.minor_version);
        match info.version_suffix.as_deref() {
            None | Some("") => version,
            Some(suffix) => format!("{version}-{}", suffix.replace(' ', space)),
        }
    }
}

/// The files that [`write`] writes.
pub(crate) struct Outputs<'a> {
    /// The name with the SHA-256 and the SHA-1, which `sbom` reads.
    pub(crate) json: &'a Path,
    pub(crate) sha256: &'a Path,
    pub(crate) sha512: &'a Path,
}

/// Writes the checksums of `file`, which the build publishes as `name`.
///
/// The `.sha256` and the `.sha512` have the form `<checksum> *<name>` of `sha256sum --binary`, without a line end.
pub(crate) fn write(file: &Path, name: String, outputs: &Outputs<'_>) -> Result<()> {
    let (checksums, sha512) = Checksums::with_sha512_of_file(file)?;
    write_text(outputs.sha256, &format!("{} *{name}", checksums.sha256))?;
    write_text(outputs.sha512, &format!("{sha512} *{name}"))?;
    let archive = ArchiveChecksums {
        archive_name: name,
        checksums,
    };
    let json = serde_json::to_string_pretty(&archive).context("cannot serialize the checksums")?;
    write_text(outputs.json, &format!("{json}\n"))
}

fn write_text(file: &Path, text: &str) -> Result<()> {
    fs::write(file, text).with_context(|| format!("cannot write {}", file.display()))
}

#[cfg(test)]
mod tests;
