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
use homearchive::zip_archive::{ZipArchiveOptions, check_zip_archive, mac_zip_root, write_zip_archive};

const WRITE_USAGE: &str =
    "usage: linux-archive --export=<dir> --layout=<file> --root-directory=<name> --build-number=<file> --mtime=<seconds> --out=<file>";

const CHECK_USAGE: &str = "usage: linux-archive check --archive=<file> --export=<dir> --layout=<file> --root-directory=<name> --build-number=<file> [--stamp=<file>]";

const ZIP_USAGE: &str = "usage: linux-archive zip --export=<dir> --layout=<file> [--root-directory=<name> | --mac-application-info=<file>] [--build-number=<file>] --mtime=<seconds> [--without-runtime=<product-info>] [--exclude-runtime=<path>]... [--compression-level=<0-9>] --out=<file>";

const CHECK_ZIP_USAGE: &str = "usage: linux-archive check-zip --archive=<file> --export=<dir> --layout=<file> [--root-directory=<name> | --mac-application-info=<file>] [--build-number=<file>] --mtime=<seconds> [--without-runtime=<product-info>] [--exclude-runtime=<path>]... [--stamp=<file>]";

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, execute(args), 2)
}

fn execute(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut arguments: Vec<OsString> = args.into_iter().collect();
    if let Some(first) = arguments.first().and_then(|arg| arg.to_str()) {
        match first {
            "check" => {
                arguments.remove(0);
                return run_check(arguments);
            }
            "zip" => {
                arguments.remove(0);
                return run_zip(arguments, false);
            }
            "check-zip" => {
                arguments.remove(0);
                return run_zip(arguments, true);
            }
            _ => {}
        }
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

fn run_zip(arguments: Vec<OsString>, check_mode: bool) -> Result<()> {
    let usage = if check_mode { CHECK_ZIP_USAGE } else { ZIP_USAGE };
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{usage}");
        return Ok(());
    }
    let archive_path = if check_mode {
        required(&mut options, "--archive", usage)?
    } else {
        required(&mut options, "--out", usage)?
    };
    let export = required(&mut options, "--export", usage)?;
    let layout = required(&mut options, "--layout", usage)?;
    let root_directory = options.take("--root-directory")?;
    let mac_app_info = options.take("--mac-application-info")?.map(PathBuf::from);
    let build_number_file = options.take("--build-number")?.map(PathBuf::from);
    let mtime_raw = options.require("--mtime").map_err(|error| anyhow!("{error:#}\n{usage}"))?;
    let without_runtime = options.take("--without-runtime")?.map(PathBuf::from);
    let excluded_runtime_paths = options.take_all("--exclude-runtime")?;
    let compression_level_raw = if check_mode { None } else { options.take("--compression-level")? };
    let stamp = if check_mode {
        match options.take("--stamp")? {
            Some(value) if value.is_empty() => bail!("--stamp must not be empty"),
            value => value.map(PathBuf::from),
        }
    } else {
        None
    };
    finish(options, usage)?;

    let mtime: u64 = mtime_raw
        .parse()
        .with_context(|| format!("--mtime={mtime_raw} is not a number of seconds\n{usage}"))?;
    let compression_level: u32 = match compression_level_raw {
        Some(raw) => raw
            .parse()
            .with_context(|| format!("--compression-level={raw} is not an integer\n{usage}"))?,
        None => 6,
    };
    let root = match (root_directory, mac_app_info) {
        (Some(_), Some(_)) => bail!("--root-directory and --mac-application-info are mutually exclusive\n{usage}"),
        (None, Some(app_info)) => mac_zip_root(&app_info, i64::try_from(mtime).unwrap_or(0))?,
        (Some(root_dir), None) => {
            if root_dir.contains(BUILD_NUMBER_PLACEHOLDER) {
                let Some(build_number_file) = build_number_file else {
                    bail!("--root-directory uses {BUILD_NUMBER_PLACEHOLDER}, so --build-number is required\n{usage}");
                };
                archive_root(&root_dir, &build_number_file)?
            } else {
                root_dir
            }
        }
        (None, None) => String::new(),
    };

    let request = ZipArchiveOptions {
        export: &export,
        layout: &layout,
        root: &root,
        mtime,
        without_runtime: without_runtime.as_deref(),
        excluded_runtime_paths: &excluded_runtime_paths,
        compression_level,
        out: &archive_path,
    };
    if check_mode {
        check_zip_archive(&request)?;
        if let Some(stamp) = stamp {
            fs::write(&stamp, b"").with_context(|| stamp.display().to_string())?;
        }
        Ok(())
    } else {
        write_zip_archive(&request)
    }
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
