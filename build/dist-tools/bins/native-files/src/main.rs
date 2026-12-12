// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `native-files` writes the native files of one library jar for one platform. The selection and the layout are
//! [`jarpack::plan`], the rules of `nativeLib.kt`.
//!
//! Two rules run it. `content_module_jar` writes a tree and its inventory for each platform, and the collector places
//! the tree from the inventory. The `ij_plugin` rule takes an uncompressed ustar archive, which
//! `ij_plugin_archive_data` extracts into the plugin.
//!
//! ```text
//! native-files --library=<jar> --native-lib=<name> --platform=<HOST_PLATFORMS token>|all
//!              [--tree=<dir> --metadata-file=<json>] [--archive=<tar>] [--skipped-file=<path>]
//! ```
//!
//! A run that succeeds writes nothing to stdout or stderr.

mod archive;
mod skipped;
mod tree;

use std::collections::HashMap;
use std::ffi::OsString;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, bail};
use jarpack::nativelib;
use jarpack::{Entry, Jar, NativeFile, Target};
use platform::Platform;

fn main() -> ExitCode {
    cli::main(run)
}

/// One run of the tool, as the command line states it.
#[derive(Debug)]
struct Request {
    library: PathBuf,
    native_lib: String,
    target: Target,
    /// The tree directory and its inventory.
    tree: Option<(PathBuf, PathBuf)>,
    archive: Option<PathBuf>,
    skipped_file: Option<PathBuf>,
}

/// Runs the tool and returns the exit code: 0, or 1 for any error.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, parse_options(args).and_then(|request| execute(&request)), 1)
}

fn parse_options(args: impl IntoIterator<Item = OsString>) -> anyhow::Result<Request> {
    let mut options = cli::parse(args)?;
    let library = PathBuf::from(options.require("--library")?);
    let native_lib = options.require("--native-lib")?;
    let platform = options.require("--platform")?;
    let tree = options.take("--tree")?.map(PathBuf::from);
    let metadata_file = options.take("--metadata-file")?.map(PathBuf::from);
    let archive = options.take("--archive")?.map(PathBuf::from);
    let skipped_file = options.take("--skipped-file")?.map(PathBuf::from);
    options.finish()?;
    let target = if platform == "all" {
        Target::All
    } else {
        Target::Platform(Platform::parse(&platform).context("--platform")?)
    };
    let tree = match (tree, metadata_file) {
        (Some(tree), Some(metadata_file)) => Some((tree, metadata_file)),
        (None, None) => None,
        _ => bail!("--tree and --metadata-file are required together"),
    };
    if tree.is_none() && archive.is_none() {
        bail!("at least one output is required: --tree with --metadata-file, or --archive");
    }
    let outputs = [
        tree.as_ref().map(|(dir, _)| dir.as_path()),
        tree.as_ref().map(|(_, metadata)| metadata.as_path()),
        archive.as_deref(),
    ];
    for (index, output) in outputs.iter().enumerate() {
        let Some(output) = output else { continue };
        if *output == library || skipped_file.as_deref() == Some(*output) {
            bail!("the output {} is an input", output.display());
        }
        if outputs[..index].contains(&Some(*output)) {
            bail!("the output {} is named twice", output.display());
        }
    }
    Ok(Request {
        library,
        native_lib,
        target,
        tree,
        archive,
        skipped_file,
    })
}

/// One file of the plan with its bytes.
struct PlannedFile<'a> {
    file: NativeFile,
    entry: Entry<'a>,
}

fn execute(request: &Request) -> anyhow::Result<()> {
    let library = &request.library;
    let file_name = library
        .file_name()
        .map_or_else(String::new, |name| name.to_string_lossy().into_owned());
    let lib_name = nativelib::lib_name_from_file(&file_name);
    if lib_name != request.native_lib {
        bail!(
            "{}: the jar is of the library {lib_name:?}, not of the native library {:?}",
            library.display(),
            request.native_lib
        );
    }
    let jar = Jar::open(library)?;
    if let Some(rules) = &request.skipped_file {
        skipped::check(&jar, library, rules)?;
    }
    let entries = jarpack::native_entries(&jar);
    if entries.is_empty() {
        bail!("{} holds no native entry", library.display());
    }
    let names: Vec<&str> = entries.iter().map(|entry| entry.name).collect();
    let by_name: HashMap<&str, Entry<'_>> = entries.iter().map(|entry| (entry.name, *entry)).collect();
    let files = jarpack::plan(&request.native_lib, &names, request.target).with_context(|| library.display().to_string())?;
    let planned: Vec<PlannedFile<'_>> = files
        .into_iter()
        .map(|file| PlannedFile {
            entry: by_name[file.entry_name.as_str()],
            file,
        })
        .collect();
    if let Some((dir, metadata_file)) = &request.tree {
        tree::write(&jar, library, &planned, dir, metadata_file)?;
    }
    if let Some(archive) = &request.archive {
        archive::write(&jar, library, &planned, archive)?;
    }
    Ok(())
}

/// The bytes of a planned file. An error names the jar.
fn data<'a>(jar: &'a Jar, library: &Path, planned: &PlannedFile<'_>) -> anyhow::Result<std::borrow::Cow<'a, [u8]>> {
    jar.data(&planned.entry).with_context(|| library.display().to_string())
}

#[cfg(test)]
mod tests;
