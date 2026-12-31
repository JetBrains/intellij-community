// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `sbom` writes the software bill of materials of one distribution as an SPDX 2.3 JSON document.
//!
//! The document describes one artifact, such as an installer. It has a package for the bundled runtime, for each
//! jar that merges a library, and for each library. The content of the distribution names the libraries of a jar, and
//! the library metadata of the product gives their Maven data and licenses. `API.md` lists the options.

mod content;
mod document;
mod libraries;
mod license;
mod metadata;
mod runtime;

use std::collections::BTreeMap;
use std::ffi::OsString;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, bail};
use appinfo::{ApplicationInfo, format_build_date_time};
use checksums::{ArchiveChecksums, Checksums, JarChecksums};

use crate::document::{Builder, NOASSERTION, Package, PackageId, RelationshipType};
use crate::license::DistributionLicense;
use crate::runtime::Runtime;

fn main() -> ExitCode {
    cli::main(run)
}

/// The artifact that the document describes.
enum Artifact {
    File(PathBuf),
    /// The name and the checksums that `artifact-directory checksums` writes.
    Checksums(PathBuf),
}

struct Options {
    artifact: Artifact,
    product_code: String,
    build_number: PathBuf,
    download_url: Option<String>,
    namespace: String,
    creator: String,
    /// The build date in the form of SPDX.
    created: String,
    application_info: PathBuf,
    host_application_info: Option<PathBuf>,
    eula: PathBuf,
    eap_eula: PathBuf,
    library_metadata: PathBuf,
    content: PathBuf,
    jar_checksums: PathBuf,
    runtime_checksums: Option<PathBuf>,
    output: PathBuf,
}

/// Runs the tool and returns the exit code: 2 for a usage error, 1 for another error. A run that succeeds writes nothing.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    let Some(options) = cli::ok_or_report(errors, parse_options(args)) else {
        return 2;
    };
    cli::exit_code(errors, write_document(&options), 1)
}

fn parse_options(args: impl IntoIterator<Item = OsString>) -> anyhow::Result<Options> {
    let mut options = cli::parse(args)?;
    let artifact = match (
        take_path(&mut options, "--artifact")?,
        take_path(&mut options, "--artifact-checksums")?,
    ) {
        (Some(file), None) => Artifact::File(file),
        (None, Some(file)) => Artifact::Checksums(file),
        _ => bail!("state either --artifact or --artifact-checksums"),
    };
    let parsed = Options {
        artifact,
        product_code: options.require("--product-code")?,
        build_number: options.require("--build-number")?.into(),
        download_url: options.take("--download-url")?,
        namespace: options.require("--namespace")?,
        creator: options.require("--creator")?,
        created: creation_time(&options.require("--build-date")?)?,
        application_info: options.require("--application-info")?.into(),
        host_application_info: take_path(&mut options, "--host-application-info")?,
        eula: options.require("--eula")?.into(),
        eap_eula: options.require("--eap-eula")?.into(),
        library_metadata: options.require("--library-metadata")?.into(),
        content: options.require("--content")?.into(),
        jar_checksums: options.require("--jar-checksums")?.into(),
        runtime_checksums: take_path(&mut options, "--runtime-checksums")?,
        output: options.require("--output")?.into(),
    };
    options.finish()?;
    Ok(parsed)
}

/// Takes an optional option that must not be empty.
fn take_path(options: &mut cli::Options, name: &str) -> anyhow::Result<Option<PathBuf>> {
    match options.take(name)? {
        Some(value) if value.is_empty() => bail!("{name} must not be empty"),
        value => Ok(value.map(PathBuf::from)),
    }
}

/// Formats a build date in seconds since the epoch as `YYYY-MM-DDThh:mm:ssZ`.
fn creation_time(build_date: &str) -> anyhow::Result<String> {
    let seconds = build_date
        .parse::<u32>()
        .with_context(|| format!("--build-date is not a number of seconds: {build_date:?}"))?;
    let text = format_build_date_time(i64::from(seconds));
    let part = |start: usize, end: usize| &text[start..end];
    let (year, month, day, hour, minute) = (part(0, 4), part(4, 6), part(6, 8), part(8, 10), part(10, 12));
    Ok(format!("{year}-{month}-{day}T{hour}:{minute}:{:02}Z", seconds % 60))
}

fn write_document(options: &Options) -> anyhow::Result<()> {
    let artifact = options.artifact.checksums()?;
    let version = format!("{}-{}", options.product_code, read_text(&options.build_number)?.trim());
    let metadata = metadata::read(&options.library_metadata)?;
    let jars = content::read_library_jars(&options.content)?;
    let jar_checksums = read_jar_checksums(&options.jar_checksums, jars.keys())?;
    // The document takes no date from the application info.
    let application_info = ApplicationInfo::load(&options.application_info, &[], options.host_application_info.as_deref(), 0)?;
    let eula = if application_info.is_eap {
        &options.eap_eula
    } else {
        &options.eula
    };
    // The year of the build.
    let license = license::jetbrains_user_agreement(eula, &options.created[..4])?;

    let mut builder = Builder::new(&artifact.archive_name, &options.namespace, &options.creator, &options.created);
    let root = add_artifact(&mut builder, &artifact, &version, options.download_url.as_deref());
    let mut contained = Vec::new();
    if let Some(file) = &options.runtime_checksums {
        contained.push(Runtime::read(file)?.add_packages(&mut builder, &options.creator, &license)?);
    }
    let mut jar_packages = BTreeMap::new();
    for (path, checksums) in &jar_checksums {
        let package = builder.add_package(Package::new(format!("./{path}"), version.clone()));
        builder.add_file(package, &format!("./{path}"), checksums);
        claim(&mut builder, package, &options.creator, &license);
        builder.verify_files(package, &[package]);
        jar_packages.insert(path.as_str(), package);
        contained.push(package);
    }
    for package in &contained {
        builder.relate(root, *package, RelationshipType::Contains, None);
    }
    claim(&mut builder, root, &options.creator, &license);
    contained.push(root);
    builder.verify_files(root, &contained);
    libraries::add_libraries(&mut builder, &metadata, &jars, &jar_packages, &license, &version)
        .with_context(|| options.library_metadata.display().to_string())?;

    let mut text = serde_json::to_string_pretty(&builder.finish()).context("cannot serialize the document")?;
    text.push('\n');
    fs::write(&options.output, text).with_context(|| format!("cannot write {}", options.output.display()))
}

impl Artifact {
    fn checksums(&self) -> anyhow::Result<ArchiveChecksums> {
        match self {
            Self::Checksums(file) => ArchiveChecksums::read(file),
            Self::File(file) => Ok(ArchiveChecksums {
                archive_name: file
                    .file_name()
                    .and_then(|name| name.to_str())
                    .with_context(|| format!("--artifact has no file name: {}", file.display()))?
                    .to_owned(),
                checksums: Checksums::of_file(file)?,
            }),
        }
    }
}

fn add_artifact(builder: &mut Builder, artifact: &ArchiveChecksums, version: &str, download_url: Option<&str>) -> PackageId {
    let name = &artifact.archive_name;
    let mut package = Package::new(name.clone(), version.to_owned());
    package.download_location = match download_url {
        Some(url) => format!("{}/{name}", url.trim_end_matches('/')),
        None => NOASSERTION.to_owned(),
    };
    let root = builder.add_package(package);
    builder.add_file(root, name, &artifact.checksums);
    builder.describe(root);
    root
}

/// States that `creator` supplies `package` and its files under `license`.
fn claim(builder: &mut Builder, package: PackageId, creator: &str, license: &DistributionLicense) {
    let reference = builder.extracted_license(license);
    builder.license_files(package, &reference, &license.copyright_text);
    let package = builder.package(package);
    creator.clone_into(&mut package.supplier);
    package.copyright_text.clone_from(&license.copyright_text);
    package.license_concluded.clone_from(&reference);
    package.license_declared = reference;
}

/// Reads the checksums of each path of `jars` from the table that `dist-installer jar-checksums` writes.
fn read_jar_checksums<'a>(file: &Path, jars: impl Iterator<Item = &'a String>) -> anyhow::Result<BTreeMap<String, Checksums>> {
    let mut table = JarChecksums::read(file)?.jars;
    jars.map(|path| {
        let checksums = table
            .remove(path)
            .with_context(|| format!("{} has no checksums of {path}", file.display()))?;
        Ok((path.clone(), checksums))
    })
    .collect()
}

fn read_text(path: &Path) -> anyhow::Result<String> {
    fs::read_to_string(path).with_context(|| format!("cannot read {}", path.display()))
}

#[cfg(test)]
mod tests;
