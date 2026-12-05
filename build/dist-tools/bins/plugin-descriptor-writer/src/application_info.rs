// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `--application-info` mode: the executor of `dist_frontend_application_info`.

use std::path::PathBuf;

use anyhow::{Result, bail};
use appinfo::{ApplicationInfoElements, Replacement, descriptorxml, merge_host_application_info};

use crate::stamp_application_info::{BuildStamps, stamp_markers, take_build_date_seconds};
use crate::{read_text, write_resolved};

/// The declared inputs of `dist_frontend_application_info`.
///
/// The rule states none of the overrides that `applyApplicationInfoOverrides` in `ApplicationInfoPropertiesImpl.kt`
/// applies. So this mode refuses `--eap-override`, `--version-suffix-override`, `--nightly` and `--branch-name` as unknown
/// options. The rule states the build number only for an installer build, which sets `ide_build_number`, and the build
/// date only for a build that sets `ide_build_date_in_seconds`.
#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct ApplicationInfoRequest {
    pub output: PathBuf,
    pub client_application_info: PathBuf,
    pub product_application_info: PathBuf,
    /// The file whose text is the build number of the installer build.
    pub build_number: Option<PathBuf>,
    /// The build date of the installer build, in seconds since the epoch.
    pub build_date_seconds: Option<i64>,
}

pub(crate) fn run(options: cli::Options) -> Result<()> {
    let parsed = parse_application_info_request(options)?;
    write_resolved(&parsed.output, resolve_application_info(&parsed), || {
        "could not produce the frontend application info".to_owned()
    })
}

/// Applies the client markers and the build stamps, then copies the names, the version and the release date of the
/// product.
///
/// The product code is the prefix of the build number of the client template, as `ApplicationInfoPropertiesImpl` reads
/// it. A build number stamps `__BUILD_NUMBER__` with it.
pub(crate) fn resolve_application_info(parsed: &ApplicationInfoRequest) -> Result<String> {
    let client_content = read_text(&parsed.client_application_info)?;
    let template = ApplicationInfoElements::parse(&client_content, &parsed.client_application_info)?;
    let product_code = template
        .build()
        .attribute("number")
        .and_then(|number| number.split_once('-'))
        .map(|(code, _)| code);
    if parsed.build_number.is_some() && product_code.is_none_or(str::is_empty) {
        bail!(
            "the build number of the client template has no product code: {}",
            parsed.client_application_info.display()
        );
    }
    let stamps = BuildStamps {
        build_number: parsed.build_number.as_deref(),
        product_code,
        build_date_seconds: parsed.build_date_seconds,
    };
    let replaced = stamp_markers(&client_content, application_info_replacements().into(), &stamps)?;
    let product_content = read_text(&parsed.product_application_info)?;
    let product = ApplicationInfoElements::parse(&product_content, &parsed.product_application_info)?;
    let mut client = ApplicationInfoElements::parse(&replaced, &parsed.client_application_info)?;
    merge_host_application_info(&mut client, &product, &parsed.product_application_info)?;
    Ok(descriptorxml::write(client.root()))
}

/// The replacement map of `computeAppInfoXml` for the client template of a distribution that Bazel builds, before the
/// build stamps.
///
/// A distribution that Bazel builds has no artifact server, so `BUILTIN_PLUGINS_URL` is empty.
pub(crate) fn application_info_replacements() -> [Replacement; 1] {
    [Replacement::new("BUILTIN_PLUGINS_URL", "")]
}

pub(crate) fn parse_application_info_request(mut options: cli::Options) -> Result<ApplicationInfoRequest> {
    let request = ApplicationInfoRequest {
        output: options.require("--out")?.into(),
        client_application_info: options.require("--client-application-info")?.into(),
        product_application_info: options.require("--product-application-info")?.into(),
        build_number: options.take("--build-number")?.map(PathBuf::from),
        build_date_seconds: take_build_date_seconds(&mut options)?,
    };
    options.finish()?;
    Ok(request)
}

#[cfg(test)]
mod tests;
