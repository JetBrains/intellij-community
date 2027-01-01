// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes and checks the snap packages of Linux distributions, without `snapcraft`.

mod meta;
mod snap;

use std::collections::BTreeMap;
use std::ffi::OsString;
use std::fs;
use std::io::Write;
use std::path::PathBuf;
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow, bail};
use appinfo::ApplicationInfo;

use meta::SnapMetadata;
use snap::{HomeSnaps, MetadataFiles, Packer, SnapHome, check_snap};

/// The options that both commands take.
macro_rules! common_usage {
    () => {
        "--application-info=<file> --desktop-entry=<template> --base-file-name=<name> --mtime=<seconds>"
    };
}

/// `write` takes every snap of a product, so that the snaps share the compressed blocks.
const WRITE_USAGE: &str = concat!(
    "usage: snap-archive write ",
    common_usage!(),
    " --resolved-layout=<amd64|arm64>=<file>... --description=<snap>=<text>... --snap=<amd64|arm64>=<snap>=<out file>...",
    " --mksquashfs=<exe> --processors=<number> --work=<new directory>"
);

const CHECK_USAGE: &str = concat!(
    "usage: snap-archive check ",
    common_usage!(),
    " --resolved-layout=<file> --name=<snap> --description=<text> --arch=<amd64|arm64>",
    " --unsquashfs=<exe> --snap=<file> --stamp=<file>"
);

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, execute(args), 2)
}

fn execute(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut arguments = args.into_iter();
    match arguments.next().as_ref().and_then(|command| command.to_str()) {
        Some("write") => parse(arguments, WriteOptions::take, WRITE_USAGE)?.write(),
        Some("check") => parse(arguments, CheckOptions::take, CHECK_USAGE)?.check(),
        _ => bail!("{WRITE_USAGE}\n{CHECK_USAGE}"),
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
    common: CommonOptions,
    /// Each layout file with its architecture.
    resolved_layouts: Vec<(String, String)>,
    /// The description of each snap by its name.
    descriptions: BTreeMap<String, String>,
    snaps: Vec<SnapOption>,
    mksquashfs: PathBuf,
    processors: u32,
    work: PathBuf,
}

struct SnapOption {
    architecture: String,
    name: String,
    out: PathBuf,
}

impl WriteOptions {
    fn take(options: &mut cli::Options) -> Result<Self> {
        let snaps = pairs(options, "--snap")?
            .into_iter()
            .map(|(architecture, rest)| {
                let (name, out) = split_pair("--snap", &rest)?;
                Ok(SnapOption {
                    architecture,
                    name,
                    out: PathBuf::from(out),
                })
            })
            .collect::<Result<_>>()?;
        Ok(Self {
            common: CommonOptions::take(options)?,
            resolved_layouts: pairs(options, "--resolved-layout")?,
            descriptions: pairs(options, "--description")?.into_iter().collect(),
            snaps,
            mksquashfs: PathBuf::from(options.require("--mksquashfs")?),
            processors: number(options, "--processors")?,
            work: PathBuf::from(options.require("--work")?),
        })
    }

    fn write(self) -> Result<()> {
        for snap in &self.snaps {
            if !self
                .resolved_layouts
                .iter()
                .any(|(architecture, _)| *architecture == snap.architecture)
            {
                bail!("the snap {} has no --resolved-layout for {}", snap.name, snap.architecture);
            }
        }
        let metadata = self.common.metadata()?;
        let mut homes = Vec::with_capacity(self.resolved_layouts.len());
        for (architecture, resolved_layout) in &self.resolved_layouts {
            let snaps = self
                .snaps
                .iter()
                .filter(|snap| snap.architecture == *architecture)
                .map(|snap| {
                    let description = self
                        .descriptions
                        .get(&snap.name)
                        .ok_or_else(|| anyhow!("the snap {} has no --description", snap.name))?;
                    Ok((metadata.files(&snap.name, description, architecture)?, snap.out.clone()))
                })
                .collect::<Result<_>>()?;
            homes.push(HomeSnaps {
                home: SnapHome::new(resolved_layout.as_ref(), &self.common.base_file_name)?,
                snaps,
            });
        }
        Packer {
            mksquashfs: &self.mksquashfs,
            processors: self.processors,
            time: self.common.mtime,
        }
        .write(&homes, self.work)
    }
}

struct CheckOptions {
    common: CommonOptions,
    resolved_layout: PathBuf,
    name: String,
    description: String,
    architecture: String,
    unsquashfs: PathBuf,
    snap: PathBuf,
    stamp: PathBuf,
}

impl CheckOptions {
    fn take(options: &mut cli::Options) -> Result<Self> {
        Ok(Self {
            common: CommonOptions::take(options)?,
            resolved_layout: PathBuf::from(options.require("--resolved-layout")?),
            name: options.require("--name")?,
            description: options.require("--description")?,
            architecture: options.require("--arch")?,
            unsquashfs: PathBuf::from(options.require("--unsquashfs")?),
            snap: PathBuf::from(options.require("--snap")?),
            stamp: PathBuf::from(options.require("--stamp")?),
        })
    }

    fn check(&self) -> Result<()> {
        let metadata = self.common.metadata()?.files(&self.name, &self.description, &self.architecture)?;
        let home = SnapHome::new(&self.resolved_layout, &self.common.base_file_name)?;
        check_snap(&home, &metadata, &self.unsquashfs, &self.snap)?;
        fs::write(&self.stamp, b"").with_context(|| format!("cannot write {}", self.stamp.display()))
    }
}

struct CommonOptions {
    application_info: PathBuf,
    desktop_entry: PathBuf,
    base_file_name: String,
    mtime: u32,
}

impl CommonOptions {
    fn take(options: &mut cli::Options) -> Result<Self> {
        Ok(Self {
            application_info: PathBuf::from(options.require("--application-info")?),
            desktop_entry: PathBuf::from(options.require("--desktop-entry")?),
            base_file_name: options.require("--base-file-name")?,
            mtime: number(options, "--mtime")?,
        })
    }

    fn metadata(&self) -> Result<MetadataSource<'_>> {
        Ok(MetadataSource {
            application_info: ApplicationInfo::load(&self.application_info, &[], None, i64::from(self.mtime))?,
            desktop_entry: fs::read_to_string(&self.desktop_entry)
                .with_context(|| format!("cannot read {}", self.desktop_entry.display()))?,
            base_file_name: &self.base_file_name,
        })
    }
}

/// The content that the metadata of every snap of a product comes from.
struct MetadataSource<'a> {
    application_info: ApplicationInfo,
    desktop_entry: String,
    base_file_name: &'a str,
}

impl MetadataSource<'_> {
    fn files(&self, name: &str, description: &str, architecture: &str) -> Result<MetadataFiles> {
        SnapMetadata {
            name,
            description,
            architecture,
            base_file_name: self.base_file_name,
        }
        .files(&self.application_info, &self.desktop_entry)
    }
}

/// The values of the required list option `key`, each in the form `<first>=<rest>`.
fn pairs(options: &mut cli::Options, key: &str) -> Result<Vec<(String, String)>> {
    let values = options.take_all(key)?;
    if values.is_empty() {
        bail!("{key} is required");
    }
    values.iter().map(|value| split_pair(key, value)).collect()
}

fn split_pair(key: &str, value: &str) -> Result<(String, String)> {
    match value.split_once('=') {
        Some((first, rest)) if !first.is_empty() && !rest.is_empty() => Ok((first.to_owned(), rest.to_owned())),
        _ => bail!("{key} has the value {value:?}, which is not a pair with a `=`"),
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
