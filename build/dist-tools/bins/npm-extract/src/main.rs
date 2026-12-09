// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `npm-extract` extracts the npm package tarballs of a manifest into one directory:
//!
//! ```text
//! npm-extract --manifest=<file> --output=<directory>
//! ```
//!
//! The manifest is `{"packages": [{"directory": <path>, "tarball": <file>, "exclude": [<pattern>...]}...]}`. The tool
//! extracts each tarball into `<output>/<directory>`, as `bsdtar --extract --strip-components 1` of rules_js does, and
//! skips each entry that an exclude pattern matches. It makes no link: the caller links the packages.
//!
//! The tool joins every path to the absolute output path and never changes the current directory. So a path can be
//! longer than `MAX_PATH` on Windows, where the change into a long directory fails.

mod extract;
mod pattern;

use std::ffi::OsString;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context, bail};
use rayon::prelude::*;
use serde::Deserialize;

use crate::extract::extract;
use crate::pattern::Pattern;

fn main() -> ExitCode {
    cli::main(run)
}

/// Runs the tool and returns the exit code: 1 for every error. A run that succeeds writes nothing.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, run_extract(args), 1)
}

fn run_extract(args: impl IntoIterator<Item = OsString>) -> anyhow::Result<()> {
    let mut options = cli::parse(args)?;
    let manifest = options.require("--manifest")?;
    let output = options.require("--output")?;
    options.finish()?;
    let packages = read_manifest(Path::new(&manifest))?;
    let output = fscopy::absolute_path(Path::new(&output)).with_context(|| format!("cannot resolve {output}"))?;
    packages
        .par_iter()
        .try_for_each(|package| extract(&package.tarball, &output.join(&package.directory), &package.exclude))
}

/// The manifest of the packages, as the renderer rule writes it.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Manifest {
    packages: Vec<ManifestPackage>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ManifestPackage {
    directory: String,
    tarball: String,
    exclude: Vec<String>,
}

/// One package to extract: the tarball, the native directory under the output, and the exclude patterns.
struct Package {
    tarball: PathBuf,
    directory: PathBuf,
    exclude: Vec<Pattern>,
}

fn read_manifest(path: &Path) -> anyhow::Result<Vec<Package>> {
    let text = std::fs::read_to_string(path).with_context(|| format!("cannot read {}", path.display()))?;
    let manifest: Manifest = serde_json::from_str(&text).with_context(|| format!("cannot parse {}", path.display()))?;
    manifest
        .packages
        .into_iter()
        .map(|package| {
            let directory =
                relative_directory(&package.directory).with_context(|| format!("{}: package {}", path.display(), package.directory))?;
            let exclude = package
                .exclude
                .iter()
                .map(|text| Pattern::parse(text))
                .collect::<anyhow::Result<Vec<_>>>()
                .with_context(|| format!("{}: package {}", path.display(), package.directory))?;
            Ok(Package {
                tarball: PathBuf::from(package.tarball),
                directory,
                exclude,
            })
        })
        .collect()
}

/// Returns the slash path `text` as a native relative path. It refuses an empty path, an absolute path and a `..`.
fn relative_directory(text: &str) -> anyhow::Result<PathBuf> {
    let mut directory = PathBuf::new();
    for component in text.split('/') {
        if component.is_empty() || component == "." || component == ".." || component.contains('\\') || component.contains(':') {
            bail!("the directory must be a relative slash path without `.`, `..`, `\\` or `:`, but got \"{text}\"");
        }
        directory.push(component);
    }
    Ok(directory)
}

#[cfg(test)]
mod tests;
