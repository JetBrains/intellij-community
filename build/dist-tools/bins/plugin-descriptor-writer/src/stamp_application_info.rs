// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `--stamp-application-info` mode: the executor of `dist_product_application_info`.

use std::path::{Path, PathBuf};

use anyhow::{Result, bail};
use appinfo::{Replacement, format_build_date_time, replace_markers};

use crate::{read_text, write_resolved};

/// The declared inputs of the application info of a product. The application-info module ships it as
/// `idea/<prefix>ApplicationInfo.xml`.
///
/// The rule states the build number only for an installer build, which sets `ide_build_number`, and the build date only
/// for a build that sets `ide_build_date_in_seconds`.
#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct StampApplicationInfoRequest {
    pub output: PathBuf,
    pub source: PathBuf,
    /// `ProductProperties.appInfoXmlReplacements`, in their order.
    pub replacements: Vec<Replacement>,
    /// The file whose text is the build number of the installer build.
    pub build_number: Option<PathBuf>,
    /// `ApplicationInfoProperties.productCode`. A request with a build number states it.
    pub product_code: Option<String>,
    /// The build date of the installer build, in seconds since the epoch.
    pub build_date_seconds: Option<i64>,
}

pub(crate) fn run(options: cli::Options) -> Result<()> {
    let parsed = parse_stamp_application_info_request(options)?;
    write_resolved(&parsed.output, stamp_application_info(&parsed), || {
        format!(
            "could not replace the markers of the application info ({})",
            parsed.source.display()
        )
    })
}

/// `computeAppInfoXml` (`ApplicationInfoPropertiesImpl.kt`) for a distribution that Bazel builds.
///
/// The mode replaces the markers of the product replacements, then the markers that [`stamp_markers`] stamps. The markers
/// are replaced in the text, and the text keeps its comments and its layout. The platform loads and writes the text again
/// only for `applyApplicationInfoOverrides`, and the rule states no override.
pub(crate) fn stamp_application_info(parsed: &StampApplicationInfoRequest) -> Result<String> {
    let source = read_text(&parsed.source)?;
    let replacements = parsed.replacements.iter().map(|it| Replacement::new(&it.key, &it.value)).collect();
    let stamps = BuildStamps {
        build_number: parsed.build_number.as_deref(),
        product_code: parsed.product_code.as_deref(),
        build_date_seconds: parsed.build_date_seconds,
    };
    stamp_markers(&source, replacements, &stamps)
}

/// The build number and the build date of an installer build, which `computeAppInfoXml` stamps when the build is not a dev
/// distribution.
pub(crate) struct BuildStamps<'a> {
    /// The file whose text is the build number of the installer build.
    pub build_number: Option<&'a Path>,
    /// `ApplicationInfoProperties.productCode`, the prefix of `__BUILD_NUMBER__`.
    pub product_code: Option<&'a str>,
    /// The build date of the installer build, in seconds since the epoch.
    pub build_date_seconds: Option<i64>,
}

/// Replaces the markers of `replacements`, then `__BUILD_NUMBER__`, `__BUILD_DATE__` and `__BUILD__` in the order of
/// `computeAppInfoXml`.
///
/// Without a build number, `__BUILD__` and `__BUILD_NUMBER__` stay, and the run time reads the build number from
/// `build.txt`. Without a product code, `__BUILD_NUMBER__` stays. Without a build date, `__BUILD_DATE__` stays, and the
/// run time takes the start time as the build time.
pub(crate) fn stamp_markers(source: &str, mut replacements: Vec<Replacement>, stamps: &BuildStamps<'_>) -> Result<String> {
    let build_number = match stamps.build_number {
        Some(file) => {
            let build_number = read_text(file)?.trim().to_owned();
            if build_number.is_empty() {
                bail!("the build number is empty: {}", file.display());
            }
            Some(build_number)
        }
        None => None,
    };
    if let (Some(build_number), Some(product_code)) = (&build_number, stamps.product_code) {
        replacements.push(Replacement::new("BUILD_NUMBER", &format!("{product_code}-{build_number}")));
    }
    if let Some(seconds) = stamps.build_date_seconds {
        replacements.push(Replacement::new("BUILD_DATE", &format_build_date_time(seconds)));
    }
    if let Some(build_number) = &build_number {
        replacements.push(Replacement::new("BUILD", build_number));
    }
    Ok(replace_markers(source, &replacements))
}

/// Takes `--build-date-seconds`, the build date of an installer build in seconds since the epoch.
pub(crate) fn take_build_date_seconds(options: &mut cli::Options) -> Result<Option<i64>> {
    match options.take("--build-date-seconds")? {
        Some(value) => match value.parse::<i64>() {
            Ok(seconds) => Ok(Some(seconds)),
            Err(_) => bail!("--build-date-seconds is not a number of seconds: '{value}'"),
        },
        None => Ok(None),
    }
}

/// The markers that the mode stamps itself. A product replacement must not state one of them.
const STAMPED_MARKERS: [&str; 3] = ["BUILD_NUMBER", "BUILD_DATE", "BUILD"];

pub(crate) fn parse_stamp_application_info_request(mut options: cli::Options) -> Result<StampApplicationInfoRequest> {
    let replacements = Replacement::parse_all(&options.take_all("--replacement")?)?;
    let output = options.require("--out")?.into();
    let source = options.require("--source")?.into();
    let build_number = options.take("--build-number")?.map(PathBuf::from);
    let product_code = options.take("--product-code")?;
    let build_date_seconds = take_build_date_seconds(&mut options)?;
    options.finish()?;
    if build_number.is_some() != product_code.as_deref().is_some_and(|code| !code.is_empty()) {
        bail!("--build-number and a non-empty --product-code go together");
    }
    if let Some(replacement) = replacements.iter().find(|it| STAMPED_MARKERS.contains(&it.key.as_str())) {
        bail!(
            "the replacement {:?} names a marker that the build number or the build date stamps",
            replacement.key
        );
    }
    if replacements.is_empty() && build_number.is_none() && build_date_seconds.is_none() {
        bail!(
            "--replacement, --build-number or --build-date-seconds is required, because a product without them has no application info action"
        );
    }
    Ok(StampApplicationInfoRequest {
        output,
        source,
        replacements,
        build_number,
        product_code,
        build_date_seconds,
    })
}

#[cfg(test)]
mod tests;
