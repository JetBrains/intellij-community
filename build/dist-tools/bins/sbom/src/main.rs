// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `sbom` writes the software bill of materials of one distribution as an SPDX 2.3 JSON document.
//!
//! The document describes one artifact, such as an installer, or a distribution whose artifacts the build did not write.
//! It has a package for the bundled runtime, for each jar that merges a library, and for each library. The content of the
//! distribution names the libraries of a jar, and the library metadata of the product gives their Maven data and licenses.
//! `API.md` lists the options.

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
use checksums::{Checksums, JarChecksums};

use crate::document::{Builder, NOASSERTION, Package, PackageId, RelationshipType};
use crate::license::DistributionLicense;
use crate::runtime::Runtime;

fn main() -> ExitCode {
    cli::main(run)
}

/// The product that the document describes.
struct Subject {
    /// The file whose checksums the document states, or `None` for a distribution without an artifact.
    artifact: Option<PathBuf>,
    name: String,
    version: String,
    download_url: Option<String>,
}

/// Where the checksums of the jars come from.
enum JarSource {
    /// The table that `dist-installer jar-checksums` writes.
    Table(PathBuf),
    /// The directories that together hold the files of the home. The first one with a jar gives it.
    Homes(Vec<PathBuf>),
}

struct Options {
    subject: Subject,
    namespace: String,
    creator: String,
    created: String,
    eula: PathBuf,
    license: Option<PathBuf>,
    library_metadata: PathBuf,
    content: PathBuf,
    jars: JarSource,
    runtime: Option<Runtime>,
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
    let subject = take_subject(&mut options)?;
    let namespace = options.require("--namespace")?;
    let creator = options.require("--creator")?;
    let created = options.require("--created")?;
    if !is_utc_instant(&created) {
        bail!("--created is not in the form YYYY-MM-DDThh:mm:ssZ: {created:?}");
    }
    let eula = options.require("--eula")?.into();
    let license = take_path(&mut options, "--license")?;
    let library_metadata = options.require("--library-metadata")?.into();
    let content = options.require("--content")?.into();
    let homes: Vec<PathBuf> = options.take_all("--home")?.into_iter().map(PathBuf::from).collect();
    let jars = match take_path(&mut options, "--jar-checksums")? {
        Some(table) if homes.is_empty() => JarSource::Table(table),
        None if !homes.is_empty() => JarSource::Homes(homes),
        _ => bail!("state either --jar-checksums or --home"),
    };
    let runtime = Runtime::take(&mut options)?;
    let output = options.require("--output")?.into();
    options.finish()?;
    Ok(Options {
        subject,
        namespace,
        creator,
        created,
        eula,
        license,
        library_metadata,
        content,
        jars,
        runtime,
        output,
    })
}

fn take_subject(options: &mut cli::Options) -> anyhow::Result<Subject> {
    let artifact = take_path(options, "--artifact")?;
    let name = match (options.take("--name")?, &artifact) {
        (Some(name), None) if !name.is_empty() => name,
        (None, Some(file)) => file
            .file_name()
            .and_then(|name| name.to_str())
            .with_context(|| format!("--artifact has no file name: {}", file.display()))?
            .to_owned(),
        _ => bail!("state either --artifact or --name"),
    };
    let download_url = options.take("--download-url")?;
    if download_url.is_some() && artifact.is_none() {
        bail!("--download-url needs --artifact");
    }
    Ok(Subject {
        artifact,
        name,
        version: options.require("--version")?,
        download_url,
    })
}

/// Takes an optional option that must not be empty.
fn take_path(options: &mut cli::Options, name: &str) -> anyhow::Result<Option<PathBuf>> {
    match options.take(name)? {
        Some(value) if value.is_empty() => bail!("{name} must not be empty"),
        value => Ok(value.map(PathBuf::from)),
    }
}

fn is_utc_instant(value: &str) -> bool {
    const FORM: &[u8] = b"0000-00-00T00:00:00Z";
    value.len() == FORM.len()
        && value.bytes().zip(FORM).all(|(byte, form)| match form {
            b'0' => byte.is_ascii_digit(),
            separator => byte == *separator,
        })
}

fn write_document(options: &Options) -> anyhow::Result<()> {
    let metadata = metadata::read(&options.library_metadata)?;
    let jars = content::read_library_jars(&options.content)?;
    let jar_checksums = resolve_jar_checksums(&options.jars, jars.keys())?;
    // The year of the build.
    let own_license = license::jetbrains_user_agreement(&options.eula, &options.created[..4])?;
    let custom_license = options.license.as_deref().map(license::read).transpose()?;
    let distribution_license = custom_license.as_ref().unwrap_or(&own_license);

    let mut builder = Builder::new(&options.subject.name, &options.namespace, &options.creator, &options.created);
    let root = add_subject(&mut builder, &options.subject)?;
    let mut contained = Vec::new();
    if let Some(runtime) = &options.runtime {
        contained.push(runtime.add_packages(&mut builder, &options.creator, distribution_license)?);
    }
    let mut jar_packages = BTreeMap::new();
    for (path, checksums) in &jar_checksums {
        let package = builder.add_package(Package::new(format!("./{path}"), options.subject.version.clone()));
        builder.add_file(package, &format!("./{path}"), checksums);
        claim(&mut builder, package, &options.creator, distribution_license);
        builder.verify_files(package, &[package]);
        jar_packages.insert(path.as_str(), package);
        contained.push(package);
    }
    if options.subject.artifact.is_some() {
        for package in &contained {
            builder.relate(root, *package, RelationshipType::Contains, None);
        }
        claim(&mut builder, root, &options.creator, distribution_license);
        contained.push(root);
        builder.verify_files(root, &contained);
    } else {
        // The build wrote no artifact, so the document makes no statement about its files and its license.
        builder.package(root).supplier.clone_from(&options.creator);
    }
    libraries::add_libraries(
        &mut builder,
        &metadata,
        &jars,
        &jar_packages,
        &own_license,
        &options.subject.version,
    )
    .with_context(|| options.library_metadata.display().to_string())?;

    let mut text = serde_json::to_string_pretty(&builder.finish()).context("cannot serialize the document")?;
    text.push('\n');
    fs::write(&options.output, text).with_context(|| format!("cannot write {}", options.output.display()))
}

fn add_subject(builder: &mut Builder, subject: &Subject) -> anyhow::Result<PackageId> {
    let mut package = Package::new(subject.name.clone(), subject.version.clone());
    package.download_location = subject.download_url.clone().unwrap_or_else(|| NOASSERTION.to_owned());
    let root = builder.add_package(package);
    if let Some(artifact) = &subject.artifact {
        builder.add_file(root, &subject.name, &Checksums::of_file(artifact)?);
    }
    builder.describe(root);
    Ok(root)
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

/// The checksums of each path of `jars`, by the path.
fn resolve_jar_checksums<'a>(source: &JarSource, jars: impl Iterator<Item = &'a String>) -> anyhow::Result<BTreeMap<String, Checksums>> {
    match source {
        JarSource::Table(file) => {
            let mut table = JarChecksums::read(file)?.jars;
            jars.map(|path| {
                let checksums = table
                    .remove(path)
                    .with_context(|| format!("{} has no checksums of {path}", file.display()))?;
                Ok((path.clone(), checksums))
            })
            .collect()
        }
        JarSource::Homes(homes) => jars
            .map(|path| Ok((path.clone(), Checksums::of_file(&find_jar(homes, path)?)?)))
            .collect(),
    }
}

fn find_jar(homes: &[PathBuf], path: &str) -> anyhow::Result<PathBuf> {
    homes
        .iter()
        .map(|home| home.join(path))
        .find(|file| file.is_file())
        .with_context(|| format!("no --home has the jar {path}"))
}

fn read_text(path: &Path) -> anyhow::Result<String> {
    fs::read_to_string(path).with_context(|| format!("cannot read {}", path.display()))
}

#[cfg(test)]
mod tests;
