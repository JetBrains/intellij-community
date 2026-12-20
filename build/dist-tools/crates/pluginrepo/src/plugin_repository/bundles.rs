// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write as _;
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail, ensure};
use serde::{Deserialize, Serialize};

use super::escape;
use crate::blockmap::base64;
use crate::java_properties::parse_properties;
use crate::join_slash;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Manifest {
    bundles: Vec<BundleDefinition>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BundleDefinition {
    id: String,
    included: Vec<String>,
    #[serde(default)]
    recommended: Vec<String>,
    icon_svg: Option<String>,
    product_code: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Bundle {
    id: String,
    name: String,
    vendor: String,
    description: String,
    included: Vec<String>,
    recommended: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    icon: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    product_code: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    replaces: Option<String>,
}

#[derive(Serialize)]
struct Descriptor<'a> {
    #[serde(flatten)]
    bundle: &'a Bundle,
    version: &'a str,
    since: &'a str,
    until: &'a str,
}

/// One bundle specification with display text already resolved, for callers that do not read a `.properties` file.
pub struct BundleInput {
    pub id: String,
    pub name: String,
    pub vendor: String,
    pub description: String,
    pub included: Vec<String>,
    pub recommended: Vec<String>,
    pub icon_svg: Option<PathBuf>,
    pub product_code: Option<String>,
    pub replaces: Option<String>,
}

/// Validates and constructs bundles from resolved inputs, sorted by bundle id.
pub fn from_inputs(inputs: Vec<BundleInput>) -> Result<Vec<Bundle>> {
    let mut bundles = Vec::with_capacity(inputs.len());
    let mut ids = BTreeSet::new();
    for input in inputs {
        validate_bundle_id(&input.id, &mut ids)?;
        ensure!(!input.name.trim().is_empty(), "bundle {:?} requires a nonblank name", input.id);
        ensure!(!input.vendor.trim().is_empty(), "bundle {:?} requires a nonblank vendor", input.id);
        ensure!(
            !input.description.trim().is_empty(),
            "bundle {:?} requires a nonblank description",
            input.id
        );
        validate_bundle_plugins(&input.id, &input.included, &input.recommended)?;
        let icon = input.icon_svg.as_deref().map(read_icon_file).transpose()?;
        bundles.push(Bundle {
            id: input.id,
            name: input.name,
            vendor: input.vendor,
            description: input.description,
            included: input.included,
            recommended: input.recommended,
            icon,
            product_code: input.product_code,
            replaces: input.replaces,
        });
    }
    bundles.sort_by(|first, second| first.id.cmp(&second.id));
    Ok(bundles)
}

fn validate_bundle_id(id: &str, seen_lowercase: &mut BTreeSet<String>) -> Result<()> {
    let valid_id = id
        .bytes()
        .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'_' | b'.' | b'-'));
    ensure!(!id.is_empty() && valid_id, "invalid plugin bundle id {id:?}");
    ensure!(seen_lowercase.insert(id.to_ascii_lowercase()), "duplicate plugin bundle id {id:?}");
    Ok(())
}

fn validate_bundle_plugins(id: &str, included: &[String], recommended: &[String]) -> Result<()> {
    let mut seen = BTreeSet::new();
    ensure!(
        included
            .iter()
            .chain(recommended)
            .all(|plugin| !plugin.trim().is_empty() && seen.insert(plugin)),
        "bundle {id:?} requires distinct nonblank plugin ids"
    );
    Ok(())
}

fn read_icon_file(file: &Path) -> Result<String> {
    let bytes = fs::read(file).with_context(|| format!("cannot read {}", file.display()))?;
    Ok(format!("data:image/svg+xml;base64,{}", base64(&bytes)))
}

/// Reads the bundle definitions, display text and icons before the repository writes artifacts.
pub fn read_bundles(file: &Path, assets: &Path) -> Result<Vec<Bundle>> {
    read_bundles_with_icons(file, Some(assets), &BTreeMap::new())
}

/// Reads the bundle definitions, display text and icons before the repository writes artifacts.
/// Each `iconSvg` is resolved from `icon_map` first, then relative to `assets` when provided.
pub fn read_bundles_with_icons(file: &Path, assets: Option<&Path>, icon_map: &BTreeMap<String, PathBuf>) -> Result<Vec<Bundle>> {
    for repo_path in icon_map.keys() {
        distpath::validate_relative_path(repo_path).with_context(|| format!("invalid bundle icon path {repo_path:?}"))?;
    }
    let bytes = fs::read(file).with_context(|| format!("cannot read {}", file.display()))?;
    let manifest = serde_json::from_slice(&bytes).with_context(|| format!("cannot parse {}", file.display()))?;
    let properties_file = file.with_extension("properties");
    let text = fs::read_to_string(&properties_file).with_context(|| format!("cannot read {}", properties_file.display()))?;
    let properties = parse_properties(&text).into_iter().collect();
    prepare_bundles(manifest, &properties, assets, icon_map).with_context(|| format!("cannot read plugin bundles from {}", file.display()))
}

fn prepare_bundles(
    manifest: Manifest,
    properties: &BTreeMap<String, String>,
    assets: Option<&Path>,
    icon_map: &BTreeMap<String, PathBuf>,
) -> Result<Vec<Bundle>> {
    let required = |key: &str| {
        properties
            .get(key)
            .filter(|value| !value.trim().is_empty())
            .with_context(|| format!("missing bundle property {key:?}"))
    };
    let vendor = required("vendor")?;
    let mut bundles = Vec::new();
    let mut ids = BTreeSet::new();
    for BundleDefinition {
        id,
        included,
        recommended,
        icon_svg,
        product_code,
    } in manifest.bundles
    {
        validate_bundle_id(&id, &mut ids)?;
        validate_bundle_plugins(&id, &included, &recommended)?;
        bundles.push(Bundle {
            name: required(&format!("{id}.name"))?.clone(),
            vendor: vendor.clone(),
            description: required(&format!("{id}.description"))?.clone(),
            included,
            recommended,
            icon: icon_svg.as_deref().map(|path| read_icon(assets, icon_map, path)).transpose()?,
            product_code,
            replaces: properties.get(&format!("{id}.replaces")).cloned(),
            id,
        });
    }
    bundles.sort_by(|first, second| first.id.cmp(&second.id));
    Ok(bundles)
}

fn read_icon(assets: Option<&Path>, icon_map: &BTreeMap<String, PathBuf>, path: &str) -> Result<String> {
    distpath::validate_relative_path(path)?;
    if let Some(mapped) = icon_map.get(path) {
        return read_icon_file(mapped);
    }
    let Some(assets) = assets else {
        bail!("missing bundle icon {path:?}");
    };
    read_icon_file(&join_slash(assets, path))
}

impl Bundle {
    fn descriptor_path(&self) -> String {
        format!("bundles/{}.json", self.id)
    }

    pub fn write_descriptor(&self, directory: &Path, build: &str) -> Result<()> {
        let file = join_slash(directory, &self.descriptor_path());
        let parent = directory.join("bundles");
        fs::create_dir_all(&parent).with_context(|| format!("cannot create {}", parent.display()))?;
        let descriptor = Descriptor {
            bundle: self,
            version: build,
            since: build,
            until: build,
        };
        let mut json = serde_json::to_string(&descriptor).with_context(|| format!("cannot serialize {}", file.display()))?;
        json.push('\n');
        fs::write(&file, json).with_context(|| format!("cannot write {}", file.display()))
    }

    pub(crate) fn write_record(&self, out: &mut String, build: &str) {
        out.push_str("  <bundle");
        for (attribute, value) in [
            ("id", self.id.as_str()),
            ("name", &self.name),
            ("vendor", &self.vendor),
            ("version", build),
            ("since-build", build),
            ("until-build", build),
            ("download-url", &self.descriptor_path()),
        ] {
            let _ = write!(out, " {attribute}=\"{}\"", escape(value));
        }
        if let Some(replaces) = &self.replaces {
            let _ = write!(out, " replaces=\"{}\"", escape(replaces));
        }
        out.push_str(">\n");
        for (tag, plugins) in [("included-plugin", &self.included), ("recommended-plugin", &self.recommended)] {
            for id in plugins {
                let _ = writeln!(out, "    <{tag} id=\"{}\"/>", escape(id));
            }
        }
        out.push_str("  </bundle>\n");
    }
}
