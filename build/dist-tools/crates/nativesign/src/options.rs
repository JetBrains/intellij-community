// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signing options file of `--sign-options`: what the signing client signs with, and the certificates it must sign
//! with.
//!
//! The file has one `key=value` per line. An empty line states nothing.
//!
//! ```text
//! client-version=<the version of the pinned signing client>
//! mac-content-type=application/x-mac-app-bin
//! mac-extension=<name>=<value>            (repeated)
//! mac-entitlements=<path of the entitlements file>
//! mac-certificate=<SHA-256 fingerprint of the certificate, lowercase hex>
//! mac-certificate-property=<the pin of the fingerprint, for the error text>
//! windows-content-type=application/x-exe
//! windows-extension=<name>=<value>        (repeated)
//! windows-certificate=<SHA-256 fingerprint>
//! windows-certificate-property=<the pin of the fingerprint>
//! ```
//!
//! The client version and the fingerprints only key the action: a new client or a new certificate re-signs every file.

use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, bail};
use nativesig::Kind;

/// The parsed signing options.
#[derive(Debug)]
pub struct SignOptions {
    pub mac: Profile,
    pub windows: Profile,
}

/// What the client signs the files of one kind with, and the certificate it must sign them with.
#[derive(Debug)]
pub struct Profile {
    pub content_type: String,
    /// The extensions of the client, each name with its value, in the order of the file.
    pub extensions: Vec<(String, String)>,
    /// The entitlements file of `mac_codesign_entitlements`.
    pub entitlements: Option<PathBuf>,
    pub certificate: Pin,
}

/// The fingerprint that a certificate must have, and the name of its pin.
#[derive(Debug)]
pub struct Pin {
    pub fingerprint: String,
    pub property: String,
}

impl SignOptions {
    pub fn read(path: &Path) -> anyhow::Result<Self> {
        let text = fs::read_to_string(path).with_context(|| format!("cannot read the signing options {}", path.display()))?;
        Self::parse(&text).with_context(|| format!("the signing options {}", path.display()))
    }

    fn parse(text: &str) -> anyhow::Result<Self> {
        let mut client_version = None;
        let mut mac = Fields::default();
        let mut windows = Fields::default();
        for (index, line) in text.lines().enumerate() {
            if line.is_empty() {
                continue;
            }
            let at_line = || format!("line {}", index + 1);
            let (key, value) = line.split_once('=').with_context(|| format!("{}: expected key=value", at_line()))?;
            if value.is_empty() {
                bail!("{}: {key} has no value", at_line());
            }
            let (fields, field) = if key == "client-version" {
                set_once(&mut client_version, key, value).with_context(at_line)?;
                continue;
            } else if let Some(field) = key.strip_prefix("mac-") {
                (&mut mac, field)
            } else if let Some(field) = key.strip_prefix("windows-") {
                (&mut windows, field)
            } else {
                bail!("{}: unknown key {key}", at_line());
            };
            match field {
                "content-type" => set_once(&mut fields.content_type, key, value),
                "certificate" => set_once(&mut fields.certificate, key, value),
                "certificate-property" => set_once(&mut fields.property, key, value),
                "entitlements" if key == "mac-entitlements" => set_once(&mut fields.entitlements, key, value),
                "extension" => {
                    let (name, value) = value.split_once('=').context("expected an extension as name=value")?;
                    if name.is_empty() || value.is_empty() || name == ENTITLEMENTS_EXTENSION {
                        bail!("{key}: {name:?} is not an extension of name=value with a value");
                    }
                    if value.contains(',') {
                        bail!("{key}: the value of {name} holds a comma, which the client cannot pass");
                    }
                    fields.extensions.push((name.to_owned(), value.to_owned()));
                    Ok(())
                }
                _ => bail!("unknown key {key}"),
            }
            .with_context(at_line)?;
        }
        if client_version.is_none() {
            bail!("client-version is required");
        }
        Ok(Self {
            mac: mac.finish("mac")?,
            windows: windows.finish("windows")?,
        })
    }

    pub const fn profile(&self, kind: Kind) -> &Profile {
        match kind {
            Kind::Mac => &self.mac,
            Kind::Windows | Kind::PowerShell => &self.windows,
        }
    }

    pub fn content_type(&self, kind: Kind) -> &str {
        match kind {
            Kind::Mac => &self.mac.content_type,
            Kind::Windows => &self.windows.content_type,
            Kind::PowerShell => POWERSHELL_CONTENT_TYPE,
        }
    }
}

/// The content type for signing PowerShell scripts (`.ps1`) via JetSign, matching `SignPowershellResources.kt`.
pub const POWERSHELL_CONTENT_TYPE: &str = "application/x-powershell";

/// The extension that carries the entitlements file, as `SignParametersExpandFiles` of JetSign encodes it.
pub const ENTITLEMENTS_EXTENSION: &str = "mac_codesign_entitlements";

#[derive(Default)]
struct Fields {
    content_type: Option<String>,
    extensions: Vec<(String, String)>,
    entitlements: Option<String>,
    certificate: Option<String>,
    property: Option<String>,
}

impl Fields {
    fn finish(self, prefix: &str) -> anyhow::Result<Profile> {
        let required = |value: Option<String>, field: &str| value.with_context(|| format!("{prefix}-{field} is required"));
        let fingerprint = required(self.certificate, "certificate")?;
        if fingerprint.len() != 64
            || !fingerprint
                .bytes()
                .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
        {
            bail!("{prefix}-certificate {fingerprint:?} is not a SHA-256 fingerprint in lowercase hex");
        }
        Ok(Profile {
            content_type: required(self.content_type, "content-type")?,
            extensions: self.extensions,
            entitlements: self.entitlements.map(PathBuf::from),
            certificate: Pin {
                fingerprint,
                property: required(self.property, "certificate-property")?,
            },
        })
    }
}

fn set_once(slot: &mut Option<String>, key: &str, value: &str) -> anyhow::Result<()> {
    if slot.replace(value.to_owned()).is_some() {
        bail!("{key} is stated twice");
    }
    Ok(())
}

#[cfg(test)]
mod tests;
