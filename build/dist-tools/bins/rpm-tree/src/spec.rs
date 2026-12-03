// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The spec of a tree: the packages with the files that each one gives, the patches of text files and the load order of
//! the libraries. The build scripts read the same file, see `RpmTreeSpec.kt`.

use anyhow::bail;
use serde::Deserialize;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Spec {
    /// The URL of a package, with `{arch}` for the target architecture and `{file}` for the file name of the package.
    /// The downloads read it; the tool reads the packages that the caller passes.
    #[expect(dead_code, reason = "the downloads read the URLs")]
    pub packages_url: String,
    pub packages: Vec<Package>,
    /// The files of the tree that get the executable bit.
    #[serde(default)]
    pub executables: Vec<String>,
    /// The replacements in text files of the tree, after every package is extracted.
    #[serde(default)]
    pub patches: Vec<Patch>,
    pub load_order: LoadOrder,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Package {
    /// The name of the package with its version and release, such as `zlib-1.2.7-18.el7`.
    pub name: String,
    /// The architecture of the file name, such as `noarch`. The default is the target architecture.
    pub arch: Option<String>,
    /// The URL of this package, with the placeholders of [`Spec::packages_url`]. The default is that URL.
    #[expect(dead_code, reason = "the downloads read the URLs")]
    pub url: Option<String>,
    pub files: Vec<FileCopy>,
}

impl Package {
    /// The file name of the package for the target architecture `arch`: `<name>.<arch>.rpm`.
    pub(crate) fn file_name(&self, arch: &str) -> String {
        format!("{}.{}.rpm", self.name, self.arch.as_deref().unwrap_or(arch))
    }
}

/// One path of a package and its destinations in the tree. A path with a final `/` is a directory: each file below it
/// goes below each destination, at its path below the directory, unless `excludes` names it.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct FileCopy {
    pub source: String,
    pub targets: Vec<String>,
    #[serde(default)]
    pub excludes: Vec<String>,
}

/// The replacements of one text file. Each replaces the first occurrence of `from`, in order.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Patch {
    pub file: String,
    pub replacements: Vec<Replacement>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Replacement {
    pub from: String,
    pub to: String,
}

/// The load order of the libraries of one directory: a file with every library, and a file with the libraries of
/// `limited`, both in the order in which a library comes after the libraries that it needs.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct LoadOrder {
    pub directory: String,
    /// The extensions of the files of the directory that are no libraries.
    #[serde(default)]
    pub exclude_extensions: Vec<String>,
    pub file: String,
    pub limited_file: String,
    pub limited: Vec<String>,
}

pub(crate) fn parse(text: &[u8]) -> anyhow::Result<Spec> {
    let spec: Spec = serde_json::from_slice(text).map_err(|error| anyhow::anyhow!("cannot read the spec: {error}"))?;
    for package in &spec.packages {
        if package.files.is_empty() {
            bail!("the package {} gives no file", package.name);
        }
        for copy in &package.files {
            if copy.targets.is_empty() {
                bail!("{} of the package {} has no target", copy.source, package.name);
            }
        }
    }
    Ok(spec)
}
