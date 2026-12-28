// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The bundled JetBrains Runtime: its archive, the unpacked files, and the projects that it is built from.

use std::path::{Path, PathBuf};

use anyhow::{Context as _, bail};
use checksums::Checksums;
use platform::{Arch, Os, Platform};
use serde::Deserialize;

use crate::document::{Builder, Package, PackageId, RelationshipType};
use crate::license::DistributionLicense;
use crate::{claim, read_text, take_path};

const CEF_AUTHORS: &str = "Organization: The Chromium Embedded Framework Authors";

/// The archive of the runtime, or the checksums that Bazel states for the downloaded archive.
enum Archive {
    File(PathBuf),
    Checksums(PathBuf),
}

/// `archive-checksums.json` of `extracted_download_repo`.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ArchiveChecksums {
    archive_name: String,
    #[serde(flatten)]
    checksums: Checksums,
}

pub(crate) struct Runtime {
    archive: Archive,
    platform: Platform,
    version: String,
    url: String,
    cef_version: String,
    jcef_revision: String,
    openjdk_tag: String,
}

impl Runtime {
    /// Takes the options of the runtime. A distribution without a bundled runtime states none of them.
    pub(crate) fn take(options: &mut cli::Options) -> anyhow::Result<Option<Self>> {
        const VALUES: [&str; 6] = [
            "--runtime-platform",
            "--runtime-version",
            "--runtime-url",
            "--cef-version",
            "--jcef-revision",
            "--openjdk-tag",
        ];
        let archive = match (take_path(options, "--runtime-archive")?, take_path(options, "--runtime-checksums")?) {
            (Some(file), None) => Archive::File(file),
            (None, Some(file)) => Archive::Checksums(file),
            (Some(_), Some(_)) => bail!("state either --runtime-archive or --runtime-checksums"),
            (None, None) => {
                for name in VALUES {
                    if options.take(name)?.is_some() {
                        bail!("{name} needs --runtime-archive or --runtime-checksums");
                    }
                }
                return Ok(None);
            }
        };
        let [platform, version, url, cef_version, jcef_revision, openjdk_tag] = VALUES.map(|name| options.require(name));
        Ok(Some(Self {
            archive,
            platform: Platform::parse(&platform?)?,
            version: version?,
            url: url?,
            cef_version: cef_version?,
            jcef_revision: jcef_revision?,
            openjdk_tag: openjdk_tag?,
        }))
    }

    /// Adds the packages of the runtime, and returns the package of the unpacked files.
    pub(crate) fn add_packages(&self, builder: &mut Builder, creator: &str, license: &DistributionLicense) -> anyhow::Result<PackageId> {
        let (name, checksums) = self.archive.checksums()?;
        let mut package = Package::new(name.clone(), self.version.clone());
        package.download_location.clone_from(&self.url);
        let archive = builder.add_package(package);
        builder.add_file(archive, &name, &checksums);
        claim(builder, archive, creator, license);
        builder.verify_files(archive, &[archive]);

        let unpacked = builder.add_package(Package::new("./jbr/**".to_owned(), self.version.clone()));
        claim(builder, unpacked, creator, license);
        builder.relate(unpacked, archive, RelationshipType::ExpandedFromArchive, None);
        self.add_origins(builder, archive);
        Ok(unpacked)
    }

    fn add_origins(&self, builder: &mut Builder, archive: PackageId) {
        let cef_archive = format!("cef_binary_{}_{}.tar.bz2", self.cef_version, cef_platform(self.platform));
        let mut cef = Package::new(cef_archive.clone(), self.cef_version.clone());
        CEF_AUTHORS.clone_into(&mut cef.supplier);
        cef.download_location = format!("https://cef-builds.spotifycdn.com/{cef_archive}");

        let mut jcef = Package::new("Java Chromium Embedded Framework".to_owned(), self.jcef_revision.clone());
        CEF_AUTHORS.clone_into(&mut jcef.supplier);
        jcef.source_info = Some(format!(
            "Revision {} of https://github.com/chromiumembedded/java-cef",
            self.jcef_revision
        ));

        let mut openjdk = Package::new("OpenJDK".to_owned(), self.openjdk_tag.clone());
        "Organization: Oracle Corporation and/or its affiliates".clone_into(&mut openjdk.supplier);
        openjdk.source_info = Some(format!("Tag {} of https://github.com/openjdk/jdk17u", self.openjdk_tag));

        for (origin, relationship_type, comment) in [
            (cef, RelationshipType::DependsOn, Some("repacked from")),
            (openjdk, RelationshipType::VariantOf, None),
            (jcef, RelationshipType::VariantOf, None),
        ] {
            let origin = builder.add_package(origin);
            builder.relate(archive, origin, relationship_type, comment);
        }
    }
}

impl Archive {
    /// The file name and the checksums of the archive.
    fn checksums(&self) -> anyhow::Result<(String, Checksums)> {
        match self {
            Self::File(file) => {
                let name = file
                    .file_name()
                    .and_then(|name| name.to_str())
                    .with_context(|| format!("--runtime-archive has no file name: {}", file.display()))?;
                Ok((name.to_owned(), Checksums::of_file(file)?))
            }
            Self::Checksums(file) => read_checksums(file),
        }
    }
}

fn read_checksums(file: &Path) -> anyhow::Result<(String, Checksums)> {
    let content: ArchiveChecksums =
        serde_json::from_str(&read_text(file)?).with_context(|| format!("{} does not have the checksums of an archive", file.display()))?;
    content.checksums.validate().with_context(|| file.display().to_string())?;
    Ok((content.archive_name, content.checksums))
}

/// The platform in the name of an archive of the Chromium Embedded Framework.
const fn cef_platform(platform: Platform) -> &'static str {
    match (platform.os, platform.arch) {
        (Os::Linux, Arch::AArch64) => "linuxarm64",
        (Os::Linux, Arch::X64) => "linux64",
        (Os::MacOS, Arch::AArch64) => "macosarm64",
        (Os::MacOS, Arch::X64) => "macosx64",
        (Os::Windows, Arch::AArch64) => "windowsarm64",
        (Os::Windows, Arch::X64) => "windows64",
    }
}
