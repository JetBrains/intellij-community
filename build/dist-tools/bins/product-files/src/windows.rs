// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The Windows launchers of a product: the native launcher of the launcher archive with the version info and the icon
//! of the product.
//!
//! It ports `WindowsDistributionBuilder.buildWinLauncher` and the launcher generator
//! (`community/tools/launcher-generator`), which `patchLauncher` starts. The patched launcher must be the launcher
//! that the generator writes, byte for byte. The names, the company and the EAP flag come from the application info. The
//! version comes from the build number. The year of the copyright comes from the build date of the action, not from the
//! clock, so the action stays reproducible.

mod icon;
mod pe;
mod resources;
mod version_info;

use anyhow::{Context, bail};
use appinfo::ApplicationInfo;

use resources::{RT_GROUP_ICON, RT_ICON, RT_STRING, RT_VERSION, Resources};
use version_info::VersionInfo;

/// The launcher of a Windows distribution.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum LauncherKind {
    /// `bin/<base>64.exe`, the GUI launcher.
    Gui,
    /// `bin/<base>.exe`, the console launcher.
    Console,
}

impl LauncherKind {
    /// The suffix of the file description, as `buildWinLauncher` writes it.
    const fn description(self) -> &'static str {
        match self {
            Self::Gui => "GUI launcher",
            Self::Console => "console launcher",
        }
    }
}

/// The product facts of a launcher.
pub(crate) struct LauncherProduct<'a> {
    pub application_info: &'a ApplicationInfo,
    pub product_code: &'a str,
    pub build_number: &'a str,
    pub build_date_seconds: i64,
}

/// The identifier of the icon of the launcher, `IDI_WINLAUNCHER` of `resource.h`.
///
/// `LauncherGeneratorMain` reads each line that matches `#define (\w+)\s+(\d+)` as a whole, and the last definition of
/// a name wins.
pub(crate) fn icon_id(resource_header: &str) -> anyhow::Result<u32> {
    let mut found = None;
    for line in resource_header.lines() {
        let Some(rest) = line.strip_prefix("#define ") else {
            continue;
        };
        let name_end = rest.find(|c: char| !(c.is_ascii_alphanumeric() || c == '_')).unwrap_or(rest.len());
        let (name, rest) = rest.split_at(name_end);
        let value = rest.trim_start_matches([' ', '\t', '\u{b}', '\u{c}']);
        if name == "IDI_WINLAUNCHER" && value.len() < rest.len() && !value.is_empty() && value.bytes().all(|byte| byte.is_ascii_digit()) {
            found = Some(
                value
                    .parse()
                    .with_context(|| format!("IDI_WINLAUNCHER of the resource header is too large: {value}"))?,
            );
        }
    }
    found.context("the resource header defines no IDI_WINLAUNCHER")
}

/// `ProductVersion` of the version info: the build number with `SNAPSHOT` as `0`, padded to four parts, then `-` and the
/// product code, such as `271.4375.0.0-JB`.
pub(crate) fn product_version(build_number: &str, product_code: &str) -> anyhow::Result<String> {
    let version = build_number.replace(".SNAPSHOT", ".0").replace("-SNAPSHOT", ".0");
    let dots = version.matches('.').count();
    if dots > 3 {
        bail!("the build number {build_number} has more than four parts");
    }
    Ok(format!("{version}{}-{product_code}", ".0".repeat(3 - dots)))
}

/// The four parts of `ProductVersion` up to its first `-`, as `LauncherGeneratorMain.splitVersion` reads them.
fn version_number(product_version: &str) -> anyhow::Result<[u16; 4]> {
    let number = match product_version.find('-') {
        Some(index) if index > 0 => &product_version[..index],
        _ => product_version,
    };
    let parts: Vec<u16> = number
        .split('.')
        .map(|part| {
            if part.is_empty() || !part.bytes().all(|byte| byte.is_ascii_digit()) {
                bail!("the version {number} has the part {part:?}, which is not a number");
            }
            part.parse::<u16>()
                .with_context(|| format!("the version {number} has the part {part}, which is larger than 65535"))
        })
        .collect::<anyhow::Result<_>>()?;
    parts
        .try_into()
        .map_err(|parts: Vec<u16>| anyhow::anyhow!("the version {number} has {} parts, not four", parts.len()))
}

/// The strings of the version info, in the order of `buildWinLauncher`, then `OriginalFilename`, which
/// `LauncherGeneratorMain` sets to the name of the output file.
pub(crate) fn launcher_strings(
    product: &LauncherProduct<'_>,
    kind: LauncherKind,
    file_name: &str,
) -> anyhow::Result<Vec<(&'static str, String)>> {
    let info = product.application_info;
    let company = &info.company_name;
    let name = info.product_name_with_edition();
    let date = appinfo::format_build_date_time(product.build_date_seconds);
    let year = &date[..4];
    let strings = vec![
        ("CompanyName", company.clone()),
        ("LegalCopyright", format!("Copyright 2000-{year} {company}")),
        ("ProductName", name.clone()),
        ("ProductVersion", product_version(product.build_number, product.product_code)?),
        ("FileDescription", format!("{name} ({})", kind.description())),
        ("OriginalFilename", file_name.to_owned()),
    ];
    for (key, value) in &strings {
        // `patchLauncher` passes the values through a properties file, which changes such a value.
        if value.starts_with([' ', '\t']) || value.chars().any(|c| !(' '..='~').contains(&c) || c == '\\') {
            bail!(
                "the {key} of the launcher is {value:?}; the tool supports printable ASCII without a backslash and without a leading blank"
            );
        }
    }
    Ok(strings)
}

/// Patches the launcher `template` as `LauncherGenerator` does: the strings of the version info, the product version,
/// the icon `icon_id` from the `.ico` file `icon`, and the layout of the generator.
pub(crate) fn patch_launcher(template: &[u8], strings: &[(&str, String)], icon: Option<(&[u8], u32)>) -> anyhow::Result<Vec<u8>> {
    let mut image = pe::Image::parse(template)?;
    let (section, virtual_address) = image.resources();
    let mut resources = Resources::parse(section, virtual_address)?;
    let mut version_info = VersionInfo::parse(resources.bytes(RT_VERSION, 1)?).context("cannot read the version info of the launcher")?;
    let mut product_version = None;
    for (key, value) in strings {
        version_info.set_string(key, value)?;
        if *key == "ProductVersion" {
            product_version = Some(version_number(value)?);
        }
    }
    let product_version = product_version.context("the strings of the launcher state no ProductVersion")?;
    if let Some((icon, icon_id)) = icon {
        inject_icon(&mut resources, icon, icon_id)?;
    }
    version_info.set_product_version(product_version);
    if let Some(strings) = resources.type_directory(RT_STRING) {
        for id in resources.subdirectory_ids(strings) {
            let table = resources::rewrite_string_table(resources.bytes(RT_STRING, id)?)?;
            resources.set_bytes(RT_STRING, id, table)?;
        }
    }
    resources.set_bytes(RT_VERSION, 1, version_info.write()?)?;
    image
        .replace_resources(|file_offset, virtual_address, file_alignment| resources.write(file_offset, virtual_address, file_alignment))?;
    image.write()
}

/// `IconResourceInjector.injectIcon`: the group icon `icon_id` gets the images of `icon`, and the icon image `n` gets the
/// image `n` of the file. An image that the template lacks is added with the language of the icons.
fn inject_icon(resources: &mut Resources, icon: &[u8], icon_id: u32) -> anyhow::Result<()> {
    let icon = icon::parse_icon(icon)?;
    let language = resources.icon_language()?;
    let icons = resources.type_directory(RT_ICON).context("the launcher has no icon images")?;
    let template_ids = resources.subdirectory_ids(icons);
    if icon.images.len() < template_ids.len() {
        bail!(
            "the launcher has {} icon images, more than the {} images of the icon file",
            template_ids.len(),
            icon.images.len()
        );
    }
    resources.set_bytes(RT_GROUP_ICON, icon_id, icon::group_icon(&icon)?)?;
    for (id, image) in (1u32..).zip(icon.images) {
        if template_ids.contains(&id) {
            resources.set_bytes(RT_ICON, id, image.bytes)?;
        } else {
            resources.add_resource(icons, id, language, image.bytes);
        }
    }
    Ok(())
}

/// The little-endian `u16` at `offset`.
fn u16_at(data: &[u8], offset: usize) -> anyhow::Result<u16> {
    let bytes = data
        .get(offset..offset + 2)
        .with_context(|| format!("the data ends before {:#x}", offset + 2))?;
    Ok(u16::from_le_bytes([bytes[0], bytes[1]]))
}

/// The little-endian `u32` at `offset`.
fn u32_at(data: &[u8], offset: usize) -> anyhow::Result<u32> {
    let bytes = data
        .get(offset..offset + 4)
        .with_context(|| format!("the data ends before {:#x}", offset + 4))?;
    Ok(u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]))
}

#[cfg(test)]
mod tests;
