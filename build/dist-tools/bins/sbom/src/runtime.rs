// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The bundled JetBrains Runtime: its archive, the unpacked files, and the OpenJDK that it is built from.
//!
//! The runtime has no Chromium. JCEF is a library of its own, and the library metadata describes it.

use std::path::Path;

use anyhow::Context as _;
use checksums::ArchiveChecksums;
use serde::Deserialize;

use crate::document::{Builder, Package, PackageId, RelationshipType};
use crate::license::DistributionLicense;
use crate::{claim, read_text};

/// `archive-checksums.json` of the repository that has the unpacked runtime.
#[derive(Deserialize)]
pub(crate) struct Runtime {
    #[serde(flatten)]
    archive: ArchiveChecksums,
    version: String,
    url: String,
}

impl Runtime {
    pub(crate) fn read(file: &Path) -> anyhow::Result<Self> {
        let runtime: Self = serde_json::from_str(&read_text(file)?)
            .with_context(|| format!("{} does not describe the archive of a runtime", file.display()))?;
        runtime.archive.checksums.validate().with_context(|| file.display().to_string())?;
        Ok(runtime)
    }

    /// Adds the packages of the runtime, and returns the package of the unpacked files.
    pub(crate) fn add_packages(&self, builder: &mut Builder, creator: &str, license: &DistributionLicense) -> anyhow::Result<PackageId> {
        let Self {
            archive: ArchiveChecksums { archive_name, checksums },
            version,
            url,
        } = self;
        let openjdk = openjdk(version)?;
        let mut package = Package::new(archive_name.clone(), version.clone());
        package.download_location.clone_from(url);
        let archive = builder.add_package(package);
        builder.add_file(archive, archive_name, checksums);
        claim(builder, archive, creator, license);
        builder.verify_files(archive, &[archive]);

        let unpacked = builder.add_package(Package::new("./jbr/**".to_owned(), version.clone()));
        claim(builder, unpacked, creator, license);
        builder.relate(unpacked, archive, RelationshipType::ExpandedFromArchive, None);

        let openjdk = builder.add_package(openjdk);
        builder.relate(archive, openjdk, RelationshipType::VariantOf, None);
        Ok(unpacked)
    }
}

/// The OpenJDK of the runtime `runtime_version`. Its version is the part before the build of JetBrains, such as `25.0.5.1`
/// of `25.0.5.1b773.43`. `JAVA_VERSION` in the file `release` of the runtime has the same value.
fn openjdk(runtime_version: &str) -> anyhow::Result<Package> {
    let version = runtime_version
        .split_once('b')
        .map(|(version, _)| version)
        .filter(|version| {
            version
                .split('.')
                .all(|part| !part.is_empty() && part.bytes().all(|byte| byte.is_ascii_digit()))
        })
        .with_context(|| format!("the version of the runtime is not <Java version>b<build>: {runtime_version:?}"))?;
    let feature = version.split('.').next().unwrap_or_default();
    let mut openjdk = Package::new("OpenJDK".to_owned(), version.to_owned());
    "Organization: Oracle Corporation and/or its affiliates".clone_into(&mut openjdk.supplier);
    openjdk.source_info = Some(format!("Version {version} of https://github.com/openjdk/jdk{feature}u"));
    Ok(openjdk)
}
