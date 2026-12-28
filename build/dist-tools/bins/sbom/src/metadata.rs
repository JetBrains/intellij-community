// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The library metadata of a product, as the rule `library_metadata` writes it.

use std::collections::HashMap;
use std::path::Path;

use anyhow::{Context as _, bail};
use serde::Deserialize;

use crate::content::{LibraryFile, normalize_label};
use crate::read_text;

#[derive(Deserialize)]
struct MetadataFile {
    libraries: Vec<Library>,
    licenses: Vec<License>,
}

#[derive(Deserialize)]
struct Library {
    label: String,
    jars: Vec<Jar>,
}

/// One jar of a library. A local jar has only the file name.
#[derive(Deserialize)]
struct Jar {
    file: String,
    #[serde(flatten)]
    maven: Option<MavenJar>,
}

/// A jar of a Maven repository.
#[derive(Deserialize)]
pub(crate) struct MavenJar {
    /// `<group>:<artifact>:<version>`.
    pub(crate) coordinates: String,
    pub(crate) sha256: String,
    pub(crate) url: String,
}

/// A `library_license` with the libraries of the product that it covers.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct License {
    pub(crate) name: String,
    pub(crate) url: Option<String>,
    pub(crate) version: Option<String>,
    pub(crate) license: String,
    pub(crate) license_url: Option<String>,
    pub(crate) spdx_identifier: Option<String>,
    pub(crate) supplier: Option<String>,
    pub(crate) copyright_text: Option<String>,
    pub(crate) forked_from: Option<Upstream>,
    /// Whether the entry describes another library inside the jars of `libraries`.
    transitive: bool,
    libraries: Vec<String>,
}

impl License {
    /// Whether the entry has the license of the products of JetBrains, as `JETBRAINS_LICENSE` of `library_license.bzl`.
    pub(crate) fn is_jetbrains(&self) -> bool {
        self.license == "JetBrains"
    }
}

/// The library that a library is a fork of.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Upstream {
    pub(crate) group_id: String,
    pub(crate) artifact_id: String,
    pub(crate) version: Option<String>,
    pub(crate) revision: Option<String>,
    pub(crate) maven_repository_url: Option<String>,
    pub(crate) source_code_url: Option<String>,
    pub(crate) supplier: Option<String>,
}

/// The libraries and the licenses of a product.
pub(crate) struct Metadata {
    /// The jar of the artifact itself, which is the first jar of a library, by the normalized label of the library.
    artifacts: HashMap<String, Jar>,
    /// The label of each jar that has its own label, by its repository and its file name. `None` stands for more than one.
    jar_labels: HashMap<(String, String), Option<String>>,
    licenses: Vec<License>,
    license_by_label: HashMap<String, usize>,
}

/// What the metadata states about one library.
pub(crate) enum Component<'a> {
    Maven {
        artifact: &'a MavenJar,
        /// The metadata rule refuses a third-party library without a license, so a library without one is of JetBrains.
        license: Option<&'a License>,
    },
    /// A library without Maven coordinates, such as a jar of the source tree.
    Local {
        name: &'a str,
        /// `None` for a jar of JetBrains, which has the version of the product.
        version: Option<&'a str>,
        license: &'a License,
    },
}

pub(crate) fn read(file: &Path) -> anyhow::Result<Metadata> {
    let content: MetadataFile =
        serde_json::from_str(&read_text(file)?).with_context(|| format!("{} is not the metadata of libraries", file.display()))?;
    let mut license_by_label = HashMap::new();
    for (index, license) in content.licenses.iter().enumerate().filter(|(_, license)| !license.transitive) {
        for label in &license.libraries {
            if license_by_label.insert(normalize_label(label), index).is_some() {
                bail!("{}: the library {label} has two licenses", file.display());
            }
        }
    }
    let mut artifacts = HashMap::new();
    let mut jar_labels = HashMap::new();
    for library in content.libraries {
        let label = normalize_label(&library.label);
        let Some(jar) = library.jars.into_iter().next() else {
            bail!("{}: the library {label} has no jar", file.display());
        };
        if label.ends_with(&jar.file) {
            jar_labels
                .entry((repository(&label).to_owned(), jar.file.clone()))
                .and_modify(|label| *label = None)
                .or_insert_with(|| Some(label.clone()));
        }
        artifacts.insert(label, jar);
    }
    Ok(Metadata {
        artifacts,
        jar_labels,
        licenses: content.licenses,
        license_by_label,
    })
}

fn repository(label: &str) -> &str {
    label.split_once("//").map_or("", |(repository, _)| repository)
}

impl Metadata {
    /// Finds a library by its label. When a plugin names the jars of a library by file, the metadata has only the labels of
    /// the jars. Then the file name finds the jar. A library that the metadata does not have, or a local one without a
    /// license, is an error.
    pub(crate) fn component(&self, library: &LibraryFile) -> anyhow::Result<Component<'_>> {
        let label = &library.label;
        let (label, jar) = self
            .artifacts
            .get_key_value(label)
            .or_else(|| {
                let jar = (repository(label).to_owned(), library.file.clone()?);
                self.artifacts.get_key_value(self.jar_labels.get(&jar)?.as_ref()?)
            })
            .with_context(|| format!("the distribution has the library {label}, and the library metadata does not"))?;
        let license = self.license_by_label.get(label).map(|index| &self.licenses[*index]);
        match (&jar.maven, license) {
            (Some(artifact), license) => Ok(Component::Maven { artifact, license }),
            // One entry can cover several libraries of JetBrains, so it names none of them.
            (None, Some(license)) if license.is_jetbrains() => Ok(Component::Local {
                name: &jar.file,
                version: None,
                license,
            }),
            (None, Some(license)) => Ok(Component::Local {
                name: &license.name,
                version: license.version.as_deref(),
                license,
            }),
            (None, None) => bail!("the library {label} has no license. Add a library_license for it"),
        }
    }
}
