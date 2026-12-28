// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The subset of the SPDX 2.3 JSON format that the tool writes, see <https://spdx.github.io/spdx-spec/v2.3/>.

use checksums::{Checksums, sha1_hex};
use serde::Serialize;

use crate::license::DistributionLicense;

pub(crate) const NOASSERTION: &str = "NOASSERTION";
const SPDX_VERSION: &str = "SPDX-2.3";
const DOCUMENT_ID: &str = "SPDXRef-DOCUMENT";

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Document {
    #[serde(rename = "SPDXID")]
    id: &'static str,
    comment: &'static str,
    creation_info: CreationInfo,
    data_license: &'static str,
    document_namespace: String,
    files: Vec<SpdxFile>,
    has_extracted_licensing_infos: Vec<ExtractedLicense>,
    name: String,
    packages: Vec<Package>,
    relationships: Vec<Relationship>,
    spdx_version: &'static str,
}

#[derive(Serialize)]
struct CreationInfo {
    created: String,
    creators: Vec<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SpdxFile {
    #[serde(rename = "SPDXID")]
    id: String,
    checksums: Vec<Checksum>,
    copyright_text: String,
    file_name: String,
    license_concluded: String,
    #[serde(skip)]
    package: PackageId,
    #[serde(skip)]
    sha1: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Checksum {
    algorithm: &'static str,
    checksum_value: String,
}

impl Checksum {
    pub(crate) fn sha256(value: &str) -> Self {
        Self {
            algorithm: "SHA256",
            checksum_value: value.to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ExtractedLicense {
    extracted_text: String,
    license_id: String,
    name: String,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    see_alsos: Vec<String>,
}

/// A package. The builder gives it its ID. A value that the tool does not know is `NOASSERTION`.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Package {
    #[serde(rename = "SPDXID")]
    id: String,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub(crate) checksums: Vec<Checksum>,
    pub(crate) copyright_text: String,
    pub(crate) download_location: String,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub(crate) external_refs: Vec<ExternalRef>,
    files_analyzed: bool,
    pub(crate) license_concluded: String,
    pub(crate) license_declared: String,
    name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(crate) originator: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    package_verification_code: Option<VerificationCode>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(crate) source_info: Option<String>,
    pub(crate) supplier: String,
    version_info: String,
}

impl Package {
    pub(crate) fn new(name: String, version: String) -> Self {
        Self {
            id: String::new(),
            checksums: Vec::new(),
            copyright_text: NOASSERTION.to_owned(),
            download_location: NOASSERTION.to_owned(),
            external_refs: Vec::new(),
            files_analyzed: false,
            license_concluded: NOASSERTION.to_owned(),
            license_declared: NOASSERTION.to_owned(),
            name,
            originator: None,
            package_verification_code: None,
            source_info: None,
            supplier: NOASSERTION.to_owned(),
            version_info: version,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct VerificationCode {
    package_verification_code_value: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ExternalRef {
    reference_category: &'static str,
    reference_locator: String,
    reference_type: &'static str,
}

impl ExternalRef {
    /// A package URL, see <https://github.com/package-url/purl-spec>.
    pub(crate) const fn purl(locator: String) -> Self {
        Self {
            reference_category: "PACKAGE-MANAGER",
            reference_locator: locator,
            reference_type: "purl",
        }
    }
}

#[derive(Serialize, Clone, Copy, PartialEq, Eq)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub(crate) enum RelationshipType {
    Contains,
    DependsOn,
    Describes,
    ExpandedFromArchive,
    VariantOf,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Relationship {
    #[serde(skip_serializing_if = "Option::is_none")]
    comment: Option<&'static str>,
    related_spdx_element: String,
    relationship_type: RelationshipType,
    spdx_element_id: String,
}

/// A package of a [`Builder`].
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) struct PackageId(usize);

/// Collects the elements of a document. The IDs follow the order of the calls, so equal input gives equal bytes.
pub(crate) struct Builder {
    document: Document,
}

impl Builder {
    pub(crate) fn new(name: &str, namespace: &str, creator: &str, created: &str) -> Self {
        Self {
            document: Document {
                id: DOCUMENT_ID,
                comment: "This document represents the ongoing effort in providing the complete SBOM for IntelliJ-based IDEs. \
                          At the moment, it should be considered a work in progress. \
                          The content may lack important details and therefore should not be used to draw any conclusions from it.",
                creation_info: CreationInfo {
                    created: created.to_owned(),
                    creators: vec![creator.to_owned()],
                },
                data_license: "CC0-1.0",
                document_namespace: format!("{}/{SPDX_VERSION}/{name}.spdx", namespace.trim_end_matches('/')),
                files: Vec::new(),
                has_extracted_licensing_infos: Vec::new(),
                name: name.to_owned(),
                packages: Vec::new(),
                relationships: Vec::new(),
                spdx_version: SPDX_VERSION,
            },
        }
    }

    pub(crate) fn add_package(&mut self, mut package: Package) -> PackageId {
        let index = self.document.packages.len();
        package.id = format!("SPDXRef-Package-{index}");
        self.document.packages.push(package);
        PackageId(index)
    }

    pub(crate) fn package(&mut self, package: PackageId) -> &mut Package {
        &mut self.document.packages[package.0]
    }

    /// Adds a file that `package` contains.
    pub(crate) fn add_file(&mut self, package: PackageId, name: &str, checksums: &Checksums) {
        let id = format!("SPDXRef-File-{}", self.document.files.len());
        let package_id = self.document.packages[package.0].id.clone();
        self.document.files.push(SpdxFile {
            id: id.clone(),
            checksums: vec![
                Checksum {
                    algorithm: "SHA1",
                    checksum_value: checksums.sha1.clone(),
                },
                Checksum::sha256(&checksums.sha256),
            ],
            copyright_text: NOASSERTION.to_owned(),
            file_name: name.to_owned(),
            license_concluded: NOASSERTION.to_owned(),
            package,
            sha1: checksums.sha1.clone(),
        });
        self.push_relationship(package_id, id, RelationshipType::Contains, None);
    }

    /// States the license of the files of `package`.
    pub(crate) fn license_files(&mut self, package: PackageId, license: &str, copyright_text: &str) {
        for file in self.document.files.iter_mut().filter(|file| file.package == package) {
            license.clone_into(&mut file.license_concluded);
            copyright_text.clone_into(&mut file.copyright_text);
        }
    }

    /// Gives `package` the verification code of the files of `packages`, which is the SHA-1 of their sorted SHA-1 checksums.
    pub(crate) fn verify_files(&mut self, package: PackageId, packages: &[PackageId]) {
        let mut hashes: Vec<&str> = self
            .document
            .files
            .iter()
            .filter(|file| packages.contains(&file.package))
            .map(|file| file.sha1.as_str())
            .collect();
        hashes.sort_unstable();
        let code = sha1_hex(hashes.concat().as_bytes());
        let package = self.package(package);
        package.files_analyzed = true;
        package.package_verification_code = Some(VerificationCode {
            package_verification_code_value: code,
        });
    }

    /// Adds the text of a license once, and returns the reference to it.
    pub(crate) fn extracted_license(&mut self, license: &DistributionLicense) -> String {
        // A reference has only letters, digits, `.` and `-`.
        let suffix: String = license
            .name
            .chars()
            .map(|char| if char.is_ascii_alphanumeric() || char == '.' { char } else { '-' })
            .collect();
        let id = format!("LicenseRef-{suffix}");
        let licenses = &mut self.document.has_extracted_licensing_infos;
        if licenses.iter().all(|other| other.license_id != id) {
            licenses.push(ExtractedLicense {
                extracted_text: license.text.clone(),
                license_id: id.clone(),
                name: license.name.clone(),
                see_alsos: license.url.iter().cloned().collect(),
            });
        }
        id
    }

    pub(crate) fn describe(&mut self, package: PackageId) {
        let package = self.document.packages[package.0].id.clone();
        self.push_relationship(DOCUMENT_ID.to_owned(), package, RelationshipType::Describes, None);
    }

    pub(crate) fn relate(&mut self, from: PackageId, to: PackageId, relationship_type: RelationshipType, comment: Option<&'static str>) {
        let id = |package: PackageId| self.document.packages[package.0].id.clone();
        self.push_relationship(id(from), id(to), relationship_type, comment);
    }

    fn push_relationship(&mut self, from: String, to: String, relationship_type: RelationshipType, comment: Option<&'static str>) {
        self.document.relationships.push(Relationship {
            comment,
            related_spdx_element: to,
            relationship_type,
            spdx_element_id: from,
        });
    }

    pub(crate) fn finish(self) -> Document {
        self.document
    }
}
