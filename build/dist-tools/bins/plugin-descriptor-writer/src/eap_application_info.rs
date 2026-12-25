// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `--eap-application-info` mode: the executor of `dist_eap_application_info`.

use std::path::PathBuf;

use anyhow::{Result, bail};
use appinfo::{ApplicationInfoElements, descriptorxml};

use crate::{read_text, write_resolved};

/// The declared inputs of `dist_eap_application_info`.
#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct EapApplicationInfoRequest {
    pub output: PathBuf,
    pub source: PathBuf,
    /// Whether the build is an EAP. A release has `false`.
    pub eap: bool,
}

pub(crate) fn run(options: cli::Options) -> Result<()> {
    let parsed = parse_eap_application_info_request(options)?;
    write_resolved(&parsed.output, resolve_eap_application_info(&parsed), || {
        format!("could not set the EAP state of the application info ({})", parsed.source.display())
    })
}

/// States the EAP state of the build in the application info of a product whose source always describes an EAP.
///
/// A release has no version suffix, and it keeps the release date. An EAP keeps the suffix, and it has no release date,
/// so a reader takes the build date.
pub(crate) fn resolve_eap_application_info(parsed: &EapApplicationInfoRequest) -> Result<String> {
    let mut info = ApplicationInfoElements::parse(&read_text(&parsed.source)?, &parsed.source)?;
    if parsed.eap {
        info.version_mut().set_attribute("eap", "true");
        info.build_mut().remove_attribute("majorReleaseDate");
    } else {
        info.version_mut().set_attribute("eap", "false");
        info.version_mut().remove_attribute("suffix");
    }
    Ok(descriptorxml::write(info.root()))
}

pub(crate) fn parse_eap_application_info_request(mut options: cli::Options) -> Result<EapApplicationInfoRequest> {
    let request = EapApplicationInfoRequest {
        output: options.require("--out")?.into(),
        source: options.require("--source")?.into(),
        eap: match options.require("--eap")?.as_str() {
            "true" => true,
            "false" => false,
            value => bail!("--eap is 'true' or 'false', and {value:?} is not"),
        },
    };
    options.finish()?;
    Ok(request)
}

#[cfg(test)]
mod tests;
