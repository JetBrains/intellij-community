// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Names the shared index files of a bundled plugin from one `dump-shared-index` run.

mod shared_index;

use std::ffi::OsString;
use std::fs;
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow, bail};

const USAGE: &str =
    "usage: shared-index --index-output=<dir> --command=<name> [--arg=<text>]... --destination=<dir> --out=<dir> --records=<file>";

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, execute(args), 2)
}

fn execute(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut options = cli::parse(args)?;
    if options.flag("--help")? {
        println!("{USAGE}");
        return Ok(());
    }
    let index_output = required(&mut options, "--index-output")?;
    let command = options.require("--command").map_err(|error| anyhow!("{error:#}\n{USAGE}"))?;
    let shared_index_arguments = options.take_all("--arg")?;
    let destination = options.require("--destination").map_err(|error| anyhow!("{error:#}\n{USAGE}"))?;
    let out = required(&mut options, "--out")?;
    let records = required(&mut options, "--records")?;
    finish(options)?;
    check_out_directory(&out)?;
    shared_index::write_shared_index(&shared_index::SharedIndex {
        index_output: &index_output,
        command: &command,
        arguments: &shared_index_arguments,
        destination: &destination,
        out: &out,
        records: &records,
    })
}

fn required(options: &mut cli::Options, name: &str) -> Result<PathBuf> {
    let value = options.require(name).map_err(|error| anyhow!("{error:#}\n{USAGE}"))?;
    Ok(PathBuf::from(value))
}

fn finish(mut options: cli::Options) -> Result<()> {
    let positional = options.positionals();
    options.finish().map_err(|error| anyhow!("{error:#}\n{USAGE}"))?;
    if !positional.is_empty() {
        bail!("{USAGE}");
    }
    Ok(())
}

/// Kept local instead of sharing in `cli` so edits do not re-key unrelated tools.
fn check_out_directory(out: &Path) -> Result<()> {
    match fs::read_dir(out) {
        Ok(mut entries) => {
            if entries.next().is_some() {
                bail!("the output directory {} is not empty", out.display());
            }
            Ok(())
        }
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(error).with_context(|| format!("the output directory {} is not a directory", out.display())),
    }
}

#[cfg(test)]
mod tests;
