// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes and checks the snap packages of Linux distributions, without `snapcraft`.

mod meta;
mod snap;

use std::ffi::OsString;
use std::fs;
use std::io::Write;
use std::path::PathBuf;
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow};
use appinfo::ApplicationInfo;

use meta::SnapMetadata;
use snap::{SnapContent, check_snap, write_snap};

/// The options that state the content of a snap. Both commands take them.
macro_rules! content_usage {
    () => {
        "--resolved-layout=<file> --application-info=<file> --desktop-entry=<template> --base-file-name=<name> --name=<snap> --description=<text> --arch=<amd64|arm64> --mtime=<seconds>"
    };
}

const WRITE_USAGE: &str = concat!(
    "usage: snap-archive ",
    content_usage!(),
    " --mksquashfs=<exe> --processors=<number> --out=<file>"
);

const CHECK_USAGE: &str = concat!(
    "usage: snap-archive check ",
    content_usage!(),
    " --unsquashfs=<exe> --snap=<file> --stamp=<file>"
);

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, execute(args), 2)
}

fn execute(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut arguments = args.into_iter().peekable();
    if arguments.next_if(|argument| argument == "check").is_some() {
        let options = parse(arguments, CheckOptions::take, CHECK_USAGE)?;
        check_snap(&options.content.read()?, &options.unsquashfs, &options.snap)?;
        fs::write(&options.stamp, b"").with_context(|| format!("cannot write {}", options.stamp.display()))
    } else {
        let options = parse(arguments, WriteOptions::take, WRITE_USAGE)?;
        write_snap(&options.content.read()?, &options.mksquashfs, options.processors, &options.out)
    }
}

/// Reads the command line with `take` and refuses the other options. An error has the usage.
fn parse<T>(arguments: impl IntoIterator<Item = OsString>, take: fn(&mut cli::Options) -> Result<T>, usage: &str) -> Result<T> {
    cli::parse(arguments)
        .and_then(|mut options| {
            let result = take(&mut options)?;
            options.finish()?;
            Ok(result)
        })
        .map_err(|error| anyhow!("{error:#}\n{usage}"))
}

struct WriteOptions {
    content: ContentOptions,
    mksquashfs: PathBuf,
    processors: u32,
    out: PathBuf,
}

impl WriteOptions {
    fn take(options: &mut cli::Options) -> Result<Self> {
        Ok(Self {
            content: ContentOptions::take(options)?,
            mksquashfs: PathBuf::from(options.require("--mksquashfs")?),
            processors: number(options, "--processors")?,
            out: PathBuf::from(options.require("--out")?),
        })
    }
}

struct CheckOptions {
    content: ContentOptions,
    unsquashfs: PathBuf,
    snap: PathBuf,
    stamp: PathBuf,
}

impl CheckOptions {
    fn take(options: &mut cli::Options) -> Result<Self> {
        Ok(Self {
            content: ContentOptions::take(options)?,
            unsquashfs: PathBuf::from(options.require("--unsquashfs")?),
            snap: PathBuf::from(options.require("--snap")?),
            stamp: PathBuf::from(options.require("--stamp")?),
        })
    }
}

struct ContentOptions {
    resolved_layout: PathBuf,
    application_info: PathBuf,
    desktop_entry: PathBuf,
    base_file_name: String,
    name: String,
    description: String,
    architecture: String,
    mtime: u32,
}

impl ContentOptions {
    fn take(options: &mut cli::Options) -> Result<Self> {
        Ok(Self {
            resolved_layout: PathBuf::from(options.require("--resolved-layout")?),
            application_info: PathBuf::from(options.require("--application-info")?),
            desktop_entry: PathBuf::from(options.require("--desktop-entry")?),
            base_file_name: options.require("--base-file-name")?,
            name: options.require("--name")?,
            description: options.require("--description")?,
            architecture: options.require("--arch")?,
            mtime: number(options, "--mtime")?,
        })
    }

    fn read(&self) -> Result<SnapContent> {
        let application_info = ApplicationInfo::load(&self.application_info, &[], None, i64::from(self.mtime))?;
        let desktop_entry =
            fs::read_to_string(&self.desktop_entry).with_context(|| format!("cannot read {}", self.desktop_entry.display()))?;
        let metadata = SnapMetadata {
            name: &self.name,
            description: &self.description,
            architecture: &self.architecture,
            base_file_name: &self.base_file_name,
        }
        .files(&application_info, &desktop_entry)?;
        SnapContent::new(&self.resolved_layout, &self.base_file_name, metadata, self.mtime)
    }
}

/// The value of the required option `key` as a number.
fn number(options: &mut cli::Options, key: &str) -> Result<u32> {
    let value = options.require(key)?;
    value.parse().with_context(|| format!("{key}={value} is not a number"))
}

#[cfg(test)]
#[cfg(unix)]
mod tests;
