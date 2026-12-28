// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The license of a distribution, and the user agreement of JetBrains as the license text.

use std::path::Path;

use anyhow::{Context as _, bail};
use serde::Deserialize;

use crate::read_text;

pub(crate) const JETBRAINS: &str = "JetBrains s.r.o.";

/// A license that is not in the SPDX license list.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct DistributionLicense {
    pub(crate) name: String,
    pub(crate) text: String,
    pub(crate) url: Option<String>,
    pub(crate) copyright_text: String,
}

/// Reads the license of a distribution that JetBrains does not supply.
pub(crate) fn read(file: &Path) -> anyhow::Result<DistributionLicense> {
    serde_json::from_str(&read_text(file)?).with_context(|| format!("{} is not a license", file.display()))
}

/// The license of the products and the libraries of JetBrains. `eula` is `eua.html` or `euaEap.html` of the platform.
pub(crate) fn jetbrains_user_agreement(eula: &Path, year: &str) -> anyhow::Result<DistributionLicense> {
    Ok(DistributionLicense {
        name: "JetBrains User Agreement".to_owned(),
        text: html_text(&read_text(eula)?).with_context(|| eula.display().to_string())?,
        url: Some("https://www.jetbrains.com/legal/docs/toolbox/user/".to_owned()),
        copyright_text: format!("Copyright 2000-{year} {JETBRAINS} and contributors"),
    })
}

/// The text of the HTML of a user agreement, with each run of whitespace as one space.
///
/// It is written by hand, because the two agreements have plain tags and comments only. It refuses a character reference.
fn html_text(html: &str) -> anyhow::Result<String> {
    let mut text = String::with_capacity(html.len());
    let mut rest = html;
    while let Some((before, tag)) = rest.split_once('<') {
        text.push_str(before);
        let (end, inline) = if tag.starts_with("!--") {
            ("-->", true)
        } else {
            let name = tag
                .trim_start_matches('/')
                .split(|char: char| !char.is_ascii_alphanumeric())
                .next()
                .unwrap_or_default();
            (">", matches!(name, "a" | "strong"))
        };
        let Some((_, after)) = tag.split_once(end) else {
            bail!("a tag has no end: {:?}", tag.chars().take(20).collect::<String>());
        };
        if !inline {
            text.push(' ');
        }
        rest = after;
    }
    text.push_str(rest);
    if text.contains('&') {
        bail!("the text has a character reference, which the tool does not decode");
    }
    let text = text.split_ascii_whitespace().collect::<Vec<_>>().join(" ");
    if text.is_empty() {
        bail!("the text is empty");
    }
    Ok(text)
}

#[cfg(test)]
mod tests;
