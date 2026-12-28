// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Subset of `ProductLaunchModel` (`dist-launch/*.json`) consumed by `linux-archive` (`zip`, `check-zip`, and `nsis`).

use std::fs;
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use serde_json::Value;

/// Installer-relevant fields extracted from a `ProductLaunchModel` JSON file.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct LaunchModel {
    pub(crate) base_file_name: Option<String>,
    pub(crate) product_code: Option<String>,
    pub(crate) language_server: bool,
    pub(crate) mac_root_directory_name: Option<String>,
    /// The root directory of an EAP build, when it is not `mac_root_directory_name`.
    pub(crate) mac_eap_root_directory_name: Option<String>,
    pub(crate) windows_installer: Option<WindowsInstallerModel>,
}

/// `ProductWindowsInstaller`: scalar settings from `WindowsDistributionCustomizer`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct WindowsInstallerModel {
    pub(crate) file_associations: Vec<String>,
    pub(crate) associate_ipr: bool,
    pub(crate) uninstall_feedback_url: Option<String>,
    pub(crate) full_name: Option<String>,
    pub(crate) alternative_full_name: Option<String>,
    pub(crate) install_dir_name: Option<String>,
    #[allow(dead_code, reason = "parsed and validated from ProductLaunchModel JSON; asserted in unit tests")]
    pub(crate) publish_uninstaller: bool,
    #[allow(dead_code, reason = "parsed and validated from ProductLaunchModel JSON; asserted in unit tests")]
    pub(crate) use_big_nsis: bool,
}

/// Reads the installer-relevant fields of a `ProductLaunchModel` JSON file.
pub(crate) fn read_launch_model(path: &Path) -> Result<LaunchModel> {
    let text = fs::read_to_string(path).with_context(|| format!("cannot read launch model {}", path.display()))?;
    let value: Value = serde_json::from_str(&text).with_context(|| format!("cannot parse launch model {}", path.display()))?;
    parse_launch_model(&value).with_context(|| format!("invalid launch model {}", path.display()))
}

fn parse_launch_model(value: &Value) -> Result<LaunchModel> {
    let Some(object) = value.as_object() else {
        bail!("launch model root must be a JSON object");
    };
    let base_file_name = optional_string(object, "baseFileName")?;
    let product_code = optional_string(object, "productCode")?;
    let language_server = optional_bool(object, "languageServer", false)?;

    let (mac_root_directory_name, mac_eap_root_directory_name) = match object.get("macBundle") {
        None | Some(Value::Null) => (None, None),
        Some(Value::Object(mac_bundle)) => (
            optional_string(mac_bundle, "rootDirectoryName")?,
            optional_string(mac_bundle, "eapRootDirectoryName")?,
        ),
        Some(_) => bail!("macBundle must be a JSON object"),
    };

    let windows_installer = match object.get("windowsInstaller") {
        None | Some(Value::Null) => None,
        Some(Value::Object(wi)) => Some(parse_windows_installer(wi)?),
        Some(_) => bail!("windowsInstaller must be a JSON object"),
    };

    Ok(LaunchModel {
        base_file_name,
        product_code,
        language_server,
        mac_root_directory_name,
        mac_eap_root_directory_name,
        windows_installer,
    })
}

fn parse_windows_installer(object: &serde_json::Map<String, Value>) -> Result<WindowsInstallerModel> {
    let file_associations = match object.get("fileAssociations") {
        None | Some(Value::Null) => Vec::new(),
        Some(Value::Array(items)) => items
            .iter()
            .map(|item| {
                item.as_str()
                    .map(str::to_owned)
                    .context("windowsInstaller.fileAssociations entries must be strings")
            })
            .collect::<Result<Vec<_>>>()?,
        Some(_) => bail!("windowsInstaller.fileAssociations must be a JSON array"),
    };
    Ok(WindowsInstallerModel {
        file_associations,
        associate_ipr: optional_bool(object, "associateIpr", true)?,
        uninstall_feedback_url: optional_string(object, "uninstallFeedbackUrl")?,
        full_name: optional_string(object, "fullName")?,
        alternative_full_name: optional_string(object, "alternativeFullName")?,
        install_dir_name: optional_string(object, "installDirName")?,
        publish_uninstaller: optional_bool(object, "publishUninstaller", true)?,
        use_big_nsis: optional_bool(object, "useBigNsis", false)?,
    })
}

fn optional_string(object: &serde_json::Map<String, Value>, field: &str) -> Result<Option<String>> {
    match object.get(field) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(value)) if value.is_empty() => Ok(None),
        Some(Value::String(value)) => Ok(Some(value.clone())),
        Some(_) => bail!("{field} must be a string"),
    }
}

fn optional_bool(object: &serde_json::Map<String, Value>, field: &str, default: bool) -> Result<bool> {
    match object.get(field) {
        None | Some(Value::Null) => Ok(default),
        Some(Value::Bool(value)) => Ok(*value),
        Some(_) => bail!("{field} must be a boolean"),
    }
}

#[cfg(test)]
mod tests;
