// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes the Maven artifacts of the modules of an IDE in the layout of a Maven repository: the POM, the jar and the jar
//! with the sources. The Bazel graph gives the dependencies, so each POM names the jars that the IDE is built with.
//! With `--check`, it only finds the modules and the libraries that no repository can have, and it reads no jar.

mod coordinates;
mod jars;
mod manifest;
mod pom;
mod publication;

#[cfg(test)]
mod tests;

use std::ffi::OsString;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow};
use rayon::prelude::*;

use crate::manifest::Manifest;
use crate::publication::{Artifact, Publication};

const USAGE: &str = "usage: maven-artifacts --manifest=<file> --build-number=<file> --mtime=<seconds> --out=<directory>
       maven-artifacts --manifest=<file> --check=<empty file to write>";

const PUBLIC_DIRECTORY: &str = "maven-artifacts";
const PROPRIETARY_DIRECTORY: &str = "proprietary-maven-artifacts";

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, execute(args), 2)
}

fn execute(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut options = cli::parse(args)?;
    let with_usage = |error: anyhow::Error| anyhow!("{error:#}\n{USAGE}");
    let manifest = options.require("--manifest").map_err(with_usage)?;
    if let Some(check) = options.take("--check").map_err(with_usage)? {
        options.finish().map_err(with_usage)?;
        // The version cannot change the result.
        Publication::new(&Manifest::read(Path::new(&manifest))?, "0")?;
        return fs::write(&check, "").with_context(|| format!("cannot write {check}"));
    }
    let build_number = options.require("--build-number").map_err(with_usage)?;
    let mtime = options.require("--mtime").map_err(with_usage)?;
    let out = PathBuf::from(options.require("--out").map_err(with_usage)?);
    options.finish().map_err(with_usage)?;
    let mtime = mtime
        .parse()
        .with_context(|| format!("--mtime={mtime} is not a number of seconds"))?;

    let manifest = Manifest::read(Path::new(&manifest))?;
    let version = fs::read_to_string(&build_number).with_context(|| format!("cannot read {build_number}"))?;
    let publication = Publication::new(&manifest, version.trim())?;
    write(&publication.public, mtime, &out.join(PUBLIC_DIRECTORY))?;
    write(&publication.proprietary, mtime, &out.join(PROPRIETARY_DIRECTORY))
}

fn write(artifacts: &[Artifact<'_>], mtime: u64, out: &Path) -> Result<()> {
    artifacts.par_iter().try_for_each(|artifact| {
        let directory = out.join(artifact.coordinates.directory());
        fs::create_dir_all(&directory).with_context(|| format!("cannot create {}", directory.display()))?;
        let file = |suffix: &str| directory.join(artifact.coordinates.file_name(suffix));
        let pom = file(".pom");
        fs::write(&pom, pom::render(artifact)).with_context(|| format!("cannot write {}", pom.display()))?;
        jars::write_classes(&artifact.modules, &file(".jar"))
    })?;
    // The writer of a zip file waits for its own parallel tasks, so it cannot run in one of them.
    for artifact in artifacts {
        let open: Vec<_> = artifact.modules.iter().copied().filter(|module| module.publishes_sources).collect();
        if !open.is_empty() && artifact.modules.iter().any(|module| !module.sources.is_empty()) {
            let sources = out
                .join(artifact.coordinates.directory())
                .join(artifact.coordinates.file_name("-sources.jar"));
            jars::write_sources(&open, mtime, &sources)?;
        }
    }
    Ok(())
}
