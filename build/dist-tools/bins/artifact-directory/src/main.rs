// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes installer artifact directories, the checksums of the installers under their published names, and
//! `platform-build.txt` for the marketplace plugin.

mod installer;
mod published_file;

use std::ffi::OsString;
use std::fs;
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow, bail};
use appinfo::ApplicationInfo;

const ARTIFACT_DIRECTORY_USAGE: &str =
    "usage: artifact-directory [--build-number=<file>] --out=<dir> [--file=<destination>=<file>]... [--tree=<dir>]...";

const MARKETPLACE_PLATFORM_BUILD_USAGE: &str =
    "usage: artifact-directory marketplace-platform-build --build-number=<file> --stability=<level> --out=<dir>";

const CHECKSUMS_USAGE: &str = "usage: artifact-directory checksums --file=<file> --name=<template> --build-number=<file> \
     --application-info=<file> [--host-application-info=<file>] --out=<json> --sha256=<file> --sha512=<file>";

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, execute(args), 2)
}

fn execute(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut arguments: Vec<OsString> = args.into_iter().collect();
    if arguments.first().is_some_and(|first| first == "marketplace-platform-build") {
        arguments.remove(0);
        return run_marketplace_platform_build(arguments);
    }
    if arguments.first().is_some_and(|first| first == "checksums") {
        arguments.remove(0);
        return run_checksums(arguments);
    }
    run_artifact_directory(arguments)
}

fn run_artifact_directory(arguments: Vec<OsString>) -> Result<()> {
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{ARTIFACT_DIRECTORY_USAGE}\n{CHECKSUMS_USAGE}\n{MARKETPLACE_PLATFORM_BUILD_USAGE}");
        return Ok(());
    }
    let build_number_file = match options.take("--build-number")? {
        Some(value) if value.is_empty() => bail!("--build-number must not be empty"),
        value => value.map(PathBuf::from),
    };
    let out = required(&mut options, "--out", ARTIFACT_DIRECTORY_USAGE)?;
    let mut files = Vec::new();
    for value in options.take_all("--file")? {
        let Some((destination, file)) = value
            .split_once('=')
            .filter(|(destination, file)| !destination.is_empty() && !file.is_empty())
        else {
            bail!("--file={value} is not <destination>=<file>\n{ARTIFACT_DIRECTORY_USAGE}");
        };
        files.push((destination.to_owned(), PathBuf::from(file)));
    }
    let trees: Vec<PathBuf> = options.take_all("--tree")?.into_iter().map(PathBuf::from).collect();
    finish(options, ARTIFACT_DIRECTORY_USAGE)?;
    check_out_directory(&out)?;
    let build_number = build_number_file.as_deref().map(installer::read_build_number).transpose()?;
    installer::write_artifact_directory(&out, build_number.as_deref(), &files, &trees)
}

fn run_marketplace_platform_build(arguments: Vec<OsString>) -> Result<()> {
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{MARKETPLACE_PLATFORM_BUILD_USAGE}");
        return Ok(());
    }
    let build_number_file = required(&mut options, "--build-number", MARKETPLACE_PLATFORM_BUILD_USAGE)?;
    let stability = options
        .require("--stability")
        .map_err(|error| anyhow!("{error:#}\n{MARKETPLACE_PLATFORM_BUILD_USAGE}"))?;
    let eap = match stability.as_str() {
        "snapshot" | "nightly" | "EAP" => true,
        "release" => false,
        other => bail!("--stability={other} must be snapshot, nightly, EAP or release\n{MARKETPLACE_PLATFORM_BUILD_USAGE}"),
    };
    let out = required(&mut options, "--out", MARKETPLACE_PLATFORM_BUILD_USAGE)?;
    finish(options, MARKETPLACE_PLATFORM_BUILD_USAGE)?;
    check_out_directory(&out)?;
    let build_number = installer::read_build_number(&build_number_file)?;
    installer::write_marketplace_platform_build(&out, &build_number, eap)
}

fn run_checksums(arguments: Vec<OsString>) -> Result<()> {
    let mut options = cli::parse(arguments)?;
    let file = required(&mut options, "--file", CHECKSUMS_USAGE)?;
    let name = options.require("--name").map_err(|error| anyhow!("{error:#}\n{CHECKSUMS_USAGE}"))?;
    let build_number_file = required(&mut options, "--build-number", CHECKSUMS_USAGE)?;
    let application_info_file = required(&mut options, "--application-info", CHECKSUMS_USAGE)?;
    let host_application_info_file = options.take("--host-application-info")?.map(PathBuf::from);
    let json = required(&mut options, "--out", CHECKSUMS_USAGE)?;
    let sha256 = required(&mut options, "--sha256", CHECKSUMS_USAGE)?;
    let sha512 = required(&mut options, "--sha512", CHECKSUMS_USAGE)?;
    finish(options, CHECKSUMS_USAGE)?;
    // A name has no date, so the build date that the reader needs is not significant.
    let application_info = ApplicationInfo::load(&application_info_file, &[], host_application_info_file.as_deref(), 0)?;
    let name = published_file::NameValues {
        build_number: &installer::read_build_number(&build_number_file)?,
        application_info: &application_info,
    }
    .resolve(&name)?;
    let outputs = published_file::Outputs {
        json: &json,
        sha256: &sha256,
        sha512: &sha512,
    };
    published_file::write(&file, name, &outputs)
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
