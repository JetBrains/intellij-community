// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes and checks `.tar.gz` archives of Linux installers.

use std::ffi::OsString;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow, bail};
use homearchive::installer::{BUILD_NUMBER_PLACEHOLDER, read_build_number};
use homearchive::linux_archive::{LinuxArchive, check_linux_archive, write_linux_archive};

const WRITE_USAGE: &str =
    "usage: linux-archive --export=<dir> --layout=<file> --root-directory=<name> --build-number=<file> --mtime=<seconds> --out=<file>";

const CHECK_USAGE: &str = "usage: linux-archive check --archive=<file> --export=<dir> --layout=<file> --root-directory=<name> --build-number=<file> [--stamp=<file>]";

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, execute(args), 2)
}

fn execute(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut arguments: Vec<OsString> = args.into_iter().collect();
    if arguments.first().is_some_and(|first| first == "check") {
        arguments.remove(0);
        return run_check(arguments);
    }
    run_write(arguments)
}

fn run_write(arguments: Vec<OsString>) -> Result<()> {
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{WRITE_USAGE}\n{CHECK_USAGE}");
        return Ok(());
    }
    let export = required(&mut options, "--export", WRITE_USAGE)?;
    let layout = required(&mut options, "--layout", WRITE_USAGE)?;
    let root_directory = options
        .require("--root-directory")
        .map_err(|error| anyhow!("{error:#}\n{WRITE_USAGE}"))?;
    let build_number_file = required(&mut options, "--build-number", WRITE_USAGE)?;
    let mtime = options.require("--mtime").map_err(|error| anyhow!("{error:#}\n{WRITE_USAGE}"))?;
    let out = required(&mut options, "--out", WRITE_USAGE)?;
    finish(options, WRITE_USAGE)?;
    let mtime: u64 = mtime
        .parse()
        .with_context(|| format!("--mtime={mtime} is not a number of seconds\n{WRITE_USAGE}"))?;
    let root = archive_root(&root_directory, &build_number_file)?;
    write_linux_archive(&LinuxArchive {
        export: &export,
        layout: &layout,
        root: &root,
        mtime,
        out: &out,
    })
}

fn run_check(arguments: Vec<OsString>) -> Result<()> {
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{CHECK_USAGE}");
        return Ok(());
    }
    let archive = required(&mut options, "--archive", CHECK_USAGE)?;
    let export = required(&mut options, "--export", CHECK_USAGE)?;
    let layout = required(&mut options, "--layout", CHECK_USAGE)?;
    let root_directory = options
        .require("--root-directory")
        .map_err(|error| anyhow!("{error:#}\n{CHECK_USAGE}"))?;
    let build_number_file = required(&mut options, "--build-number", CHECK_USAGE)?;
    let stamp = match options.take("--stamp")? {
        Some(value) if value.is_empty() => bail!("--stamp must not be empty"),
        value => value.map(PathBuf::from),
    };
    finish(options, CHECK_USAGE)?;
    let root = archive_root(&root_directory, &build_number_file)?;
    check_linux_archive(&archive, &export, &layout, &root)?;
    if let Some(stamp) = stamp {
        fs::write(&stamp, b"").with_context(|| stamp.display().to_string())?;
    }
    Ok(())
}

fn required(options: &mut cli::Options, name: &str, usage: &str) -> Result<PathBuf> {
    let value = options.require(name).map_err(|error| anyhow!("{error:#}\n{usage}"))?;
    Ok(PathBuf::from(value))
}

fn finish(mut options: cli::Options, usage: &str) -> Result<()> {
    let positional = options.positionals();
    options.finish().map_err(|error| anyhow!("{error:#}\n{usage}"))?;
    if !positional.is_empty() {
        bail!("{usage}");
    }
    Ok(())
}

fn archive_root(root_directory: &str, build_number_file: &Path) -> Result<String> {
    Ok(root_directory.replace(BUILD_NUMBER_PLACEHOLDER, &read_build_number(build_number_file)?))
}

#[cfg(test)]
mod tests;
