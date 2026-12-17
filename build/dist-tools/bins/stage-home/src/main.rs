// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Copies the home of a distribution export with the modes and the links of its local layout, for an installer.

use std::ffi::OsString;
use std::fs;
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow, bail};
use homearchive::home;

const USAGE: &str = "usage: stage-home --export=<dir> --layout=<file> --out=<dir>";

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
    let export = required(&mut options, "--export")?;
    let layout = required(&mut options, "--layout")?;
    let out = required(&mut options, "--out")?;
    finish(options)?;
    check_out_directory(&out)?;
    home::stage_home(&export, &layout, &out)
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
