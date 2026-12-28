// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The packages of the libraries of a distribution, with their origins.

use std::collections::{BTreeMap, BTreeSet, HashMap};

use anyhow::{Context as _, bail};
use spdx::{Expression, ParseMode};

use crate::content::LibraryFile;
use crate::document::{Builder, Checksum, ExternalRef, NOASSERTION, Package, PackageId, RelationshipType};
use crate::license::{DistributionLicense, JETBRAINS};
use crate::metadata::{Component, License, MavenJar, Metadata, Upstream};

const JETBRAINS_SITES: [&str; 3] = [
    "https://github.com/JetBrains/",
    "https://github.com/Kotlin/",
    "https://github.com/ktorio/",
];

/// The SPDX license list still has its deprecated identifiers, such as `GPL-2.0`.
const LISTED_LICENSES: ParseMode = ParseMode {
    allow_deprecated: true,
    ..ParseMode::STRICT
};

const CACHE_REDIRECTOR: &str = "https://cache-redirector.jetbrains.com/";
const CACHED_MAVEN_CENTRAL: &str = "https://cache-redirector.jetbrains.com/maven-central";
/// The default repository of a Maven package URL.
const MAVEN_CENTRAL: &str = "https://repo1.maven.org/maven2";
/// A repository that only JetBrains can read. The document is public, so it does not name the repository.
const PRIVATE_REPOSITORY: &str = "https://cache-redirector.jetbrains.com/maven/ultimate-private";

/// Adds a package for each library of `jars`, and relates each jar to its libraries. Libraries with equal coordinates, and
/// local jars with one license entry, share a package.
pub(crate) fn add_libraries(
    builder: &mut Builder,
    metadata: &Metadata,
    jars: &BTreeMap<String, BTreeSet<LibraryFile>>,
    jar_packages: &BTreeMap<&str, PackageId>,
    own_license: &DistributionLicense,
    product_version: &str,
) -> anyhow::Result<()> {
    let mut packages: HashMap<&str, PackageId> = HashMap::new();
    for (path, libraries) in jars {
        let mut related = BTreeSet::new();
        for library in libraries {
            let component = metadata.component(library)?;
            let key = match &component {
                Component::Maven { artifact, .. } => artifact.coordinates.as_str(),
                Component::Local { name, .. } => name,
            };
            if !related.insert(key) {
                continue;
            }
            let package = if let Some(package) = packages.get(key) {
                *package
            } else {
                let package = add_library(builder, &component, own_license, product_version)
                    .with_context(|| format!("the library {}", library.label))?;
                packages.insert(key, package);
                package
            };
            builder.relate(
                jar_packages[path.as_str()],
                package,
                RelationshipType::DependsOn,
                Some("repacked from"),
            );
        }
    }
    Ok(())
}

fn add_library(
    builder: &mut Builder,
    component: &Component<'_>,
    own_license: &DistributionLicense,
    product_version: &str,
) -> anyhow::Result<PackageId> {
    let (mut package, license) = match component {
        Component::Maven { artifact, license } => (maven_package(artifact)?, *license),
        Component::Local { name, version, license } => (
            Package::new((*name).to_owned(), version.unwrap_or(product_version).to_owned()),
            Some(*license),
        ),
    };
    package.supplier = supplier(license);
    if let Some(copyright) = copyright_text(license, own_license) {
        copyright.clone_into(&mut package.copyright_text);
    }
    if let Some(license) = license {
        package.license_declared = declared_license(builder, license, own_license)?;
    }
    let Some(origin) = license.and_then(|license| license.forked_from.as_ref()) else {
        return Ok(builder.add_package(package));
    };
    if let (Some(version), Some(repository)) = (&origin.version, &origin.maven_repository_url) {
        let origin_package = upstream_package(origin, version, repository);
        package.originator = Some(origin_package.supplier.clone());
        let origin_package = builder.add_package(origin_package);
        let package = builder.add_package(package);
        builder.relate(package, origin_package, RelationshipType::VariantOf, None);
        return Ok(package);
    }
    package.source_info = origin.source_code_url.as_ref().map(|url| match &origin.revision {
        Some(revision) => format!("Forked from a revision {revision} of {url}"),
        None => format!("Forked from {url}, exact revision is not available"),
    });
    Ok(builder.add_package(package))
}

fn maven_package(artifact: &MavenJar) -> anyhow::Result<Package> {
    let parts: Vec<&str> = artifact.coordinates.split(':').collect();
    let &[group, name, version] = parts.as_slice() else {
        bail!("{:?} is not <group>:<artifact>:<version>", artifact.coordinates);
    };
    let directory = format!("/{}/{name}/{version}/", group.replace('.', "/"));
    let Some((repository, _)) = artifact.url.rsplit_once(directory.as_str()) else {
        bail!("the URL {} is not the URL of {}", artifact.url, artifact.coordinates);
    };
    let repository = (repository != PRIVATE_REPOSITORY).then(|| public_url(repository));
    let mut package = Package::new(format!("{group}:{name}"), version.to_owned());
    if repository.is_some() {
        package.download_location = public_url(&artifact.url);
    }
    package.checksums.push(Checksum::sha256(&artifact.sha256));
    package
        .external_refs
        .push(ExternalRef::purl(maven_purl(group, name, version, repository.as_deref())));
    Ok(package)
}

fn upstream_package(origin: &Upstream, version: &str, repository: &str) -> Package {
    let Upstream { group_id, artifact_id, .. } = origin;
    let repository = repository.trim_end_matches('/');
    let mut package = Package::new(format!("{group_id}:{artifact_id}"), version.to_owned());
    package.supplier = origin.supplier.clone().unwrap_or_else(|| NOASSERTION.to_owned());
    package.download_location = format!(
        "{repository}/{}/{artifact_id}/{version}/{artifact_id}-{version}.jar",
        group_id.replace('.', "/")
    );
    package
        .external_refs
        .push(ExternalRef::purl(maven_purl(group_id, artifact_id, version, Some(repository))));
    package
}

fn maven_purl(group: &str, name: &str, version: &str, repository: Option<&str>) -> String {
    let qualifier = repository
        .filter(|repository| *repository != MAVEN_CENTRAL)
        .map_or_else(String::new, |repository| format!("?repository_url={repository}"));
    format!("pkg:maven/{group}/{name}@{version}{qualifier}")
}

/// The URL that the cache redirector stands for. The redirector serves a repository below its host name, such as
/// `dl.google.com/dl/android/maven2`, or below an alias. `maven-central` is the alias of Maven Central. Another alias, such as
/// `maven/ultimate-public`, is itself public.
fn public_url(url: &str) -> String {
    if let Some(path) = url.strip_prefix(CACHED_MAVEN_CENTRAL) {
        return format!("{MAVEN_CENTRAL}{path}");
    }
    match url.strip_prefix(CACHE_REDIRECTOR) {
        Some(path) if path.split('/').next().is_some_and(|host| host.contains('.')) => format!("https://{path}"),
        _ => url.to_owned(),
    }
}

/// Whether the site or the license page of a library starts with one of `prefixes`.
fn has_site(license: &License, prefixes: &[&str]) -> bool {
    [&license.url, &license.license_url]
        .into_iter()
        .flatten()
        .any(|url| prefixes.iter().any(|prefix| url.starts_with(prefix)))
}

/// Whether JetBrains supplies the library. A library without a license entry is one of JetBrains, see [`Component`].
fn is_own(license: Option<&License>) -> bool {
    license.is_none_or(|license| license.is_jetbrains() || has_site(license, &JETBRAINS_SITES))
}

fn is_apache(license: Option<&License>) -> bool {
    license.is_some_and(|license| has_site(license, &["https://github.com/apache/"]))
}

fn supplier(license: Option<&License>) -> String {
    if let Some(supplier) = license.and_then(|license| license.supplier.as_ref()) {
        supplier.clone()
    } else if is_own(license) {
        format!("Organization: {JETBRAINS}")
    } else if is_apache(license) {
        "Organization: The Apache Software Foundation".to_owned()
    } else if license.is_some_and(|license| has_site(license, &["https://github.com/google/"])) {
        "Organization: Google LLC".to_owned()
    } else {
        NOASSERTION.to_owned()
    }
}

fn copyright_text<'a>(license: Option<&'a License>, own_license: &'a DistributionLicense) -> Option<&'a str> {
    if is_own(license) {
        return Some(&own_license.copyright_text);
    }
    let text = license.and_then(|license| license.copyright_text.as_deref());
    text.or_else(|| is_apache(license).then_some("Copyright (C) The Apache Software Foundation"))
}

fn declared_license(builder: &mut Builder, license: &License, own_license: &DistributionLicense) -> anyhow::Result<String> {
    if license.is_jetbrains() {
        return Ok(builder.extracted_license(own_license));
    }
    match (&license.spdx_identifier, &license.license_url) {
        (Some(expression), Some(_)) => {
            Expression::parse_mode(expression, LISTED_LICENSES)
                .with_context(|| format!("{expression:?} is not an SPDX license expression"))?;
            Ok(expression.clone())
        }
        _ => Ok(NOASSERTION.to_owned()),
    }
}
