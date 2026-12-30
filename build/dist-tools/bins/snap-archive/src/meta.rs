// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The metadata that a snap adds to the home of the IDE: `meta/snap.yaml` and the desktop entry.

use anyhow::{Result, bail};
use appinfo::{ApplicationInfo, linux_frame_class};
use serde_json::json;

/// The longest name, version and summary that the Snap store accepts.
const MAX_NAME_LENGTH: usize = 40;
const MAX_VERSION_LENGTH: usize = 32;
const MAX_SUMMARY_LENGTH: usize = 78;

pub(crate) struct SnapMetadata<'a> {
    /// The name of the snap in the store, which is also the command of the IDE.
    pub(crate) name: &'a str,
    pub(crate) description: &'a str,
    /// The architecture as `snapd` names it: `amd64` or `arm64`.
    pub(crate) architecture: &'a str,
    /// The name of the launcher and of the PNG icon in `bin`.
    pub(crate) base_file_name: &'a str,
}

impl SnapMetadata<'_> {
    /// Each metadata file with its path in the snap. `desktop_entry` is the template that the IDE also uses for its own entry.
    pub(crate) fn files(&self, application_info: &ApplicationInfo, desktop_entry: &str) -> Result<Vec<(String, String)>> {
        Ok(vec![
            ("meta/snap.yaml".to_owned(), self.snap_yaml(application_info)?),
            (
                format!("meta/gui/{}.desktop", self.name),
                self.desktop_entry(application_info, desktop_entry)?,
            ),
        ])
    }

    /// The `meta/snap.yaml` that `snapcraft` writes for a classic snap with one command.
    fn snap_yaml(&self, application_info: &ApplicationInfo) -> Result<String> {
        let name = self.name;
        let valid_name = name.bytes().all(|byte| matches!(byte, b'a'..=b'z' | b'0'..=b'9' | b'-'))
            && name.bytes().any(|byte| byte.is_ascii_lowercase())
            && !name.starts_with('-')
            && !name.ends_with('-')
            && !name.contains("--")
            && name.len() <= MAX_NAME_LENGTH;
        if !valid_name {
            bail!("{name:?} is not a name of a snap");
        }
        if !matches!(self.architecture, "amd64" | "arm64") {
            bail!("the architecture of a snap is amd64 or arm64, not {:?}", self.architecture);
        }
        let version = snap_version(application_info)?;
        let summary = application_info.product_name_with_edition();
        if summary.chars().count() > MAX_SUMMARY_LENGTH {
            bail!("the summary {summary:?} of the snap {name} is longer than {MAX_SUMMARY_LENGTH} characters");
        }
        let grade = if application_info.is_eap { "devel" } else { "stable" };
        // A JSON string is also a double-quoted YAML string.
        let (version, summary, description) = (json!(version), json!(summary), json!(self.description));
        let (architecture, base_file_name) = (self.architecture, self.base_file_name);
        Ok(format!(
            "name: {name}\n\
             version: {version}\n\
             summary: {summary}\n\
             description: {description}\n\
             architectures:\n\
             - {architecture}\n\
             base: core22\n\
             apps:\n  \
               {name}:\n    \
                 command: bin/{base_file_name}\n\
             confinement: classic\n\
             grade: {grade}\n"
        ))
    }

    /// The desktop entry of the menu. `snapd` replaces `${SNAP}` with the directory of the snap.
    fn desktop_entry(&self, application_info: &ApplicationInfo, template: &str) -> Result<String> {
        let product_name = application_info.product_name_with_edition();
        let icon = format!("${{SNAP}}/bin/{}.png", self.base_file_name);
        let frame_class = linux_frame_class(&product_name);
        let mut text = template.to_owned();
        for (placeholder, value) in [
            ("$NAME$", product_name.as_str()),
            ("$ICON$", &icon),
            ("$SCRIPT$", self.name),
            ("$COMMENT$", application_info.motto.as_deref().unwrap_or_default()),
            ("$WM_CLASS$", &frame_class),
        ] {
            if !text.contains(placeholder) {
                bail!("the template of the desktop entry has no {placeholder}");
            }
            text = text.replace(placeholder, value);
        }
        Ok(text)
    }
}

/// The version of the snap, which is also a part of the name of the published file.
fn snap_version(application_info: &ApplicationInfo) -> Result<String> {
    let mut version = format!("{}.{}", application_info.major_version, application_info.minor_version);
    if let Some(suffix) = application_info.version_suffix.as_deref().filter(|suffix| !suffix.is_empty()) {
        version.push('-');
        version.push_str(&suffix.replace(' ', "-"));
    }
    let valid = version.len() <= MAX_VERSION_LENGTH
        && version
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b':' | b'.' | b'+' | b'~' | b'-'));
    if !valid {
        bail!("{version:?} is not a version of a snap");
    }
    Ok(version)
}

#[cfg(test)]
mod tests;
