// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `bin/brokenPlugins.db`: the plugin versions of the JetBrains Marketplace list `brokenPlugins.json` that are broken in
//! the build of the distribution, as `buildBrokenPlugins` of `brokenPlugins.kt` writes them. The IDE reads the file in
//! `brokenPluginFile.kt`, and it refuses a file of another build.
//!
//! A plugin version is broken when the build is in its original range and outside its current range. The build numbers
//! are read and compared as the private `BuildNumber` of `brokenPlugins.kt` does.

use std::cmp::Ordering;
use std::collections::BTreeMap;

use anyhow::{Context, bail};
use serde::Deserialize;

/// One entry of the Marketplace list. A missing bound is the build of the distribution.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct BrokenPlugin {
    id: String,
    version: String,
    since: Option<String>,
    until: Option<String>,
    original_since: Option<String>,
    original_until: Option<String>,
}

/// The content of `bin/brokenPlugins.db` for the full build number `build`, such as `IU-263.1234`, from the text of the
/// Marketplace list `json`.
///
/// The layout is the Java `DataOutputStream` form: the format version 2 as one byte, `writeUTF(build)`, `writeInt` of the
/// plugin count, then for each plugin id `writeUTF(id)`, `writeShort` of the version count and `writeUTF` of each
/// version. The ids and the versions of an id are in the order of a Java `TreeMap` and `TreeSet` of strings.
pub(crate) fn render_broken_plugins(json: &[u8], build: &str) -> anyhow::Result<Vec<u8>> {
    let plugins: Vec<BrokenPlugin> = serde_json::from_slice(json).context("cannot read the broken plugin list")?;
    let current = BuildNumber::parse(build, build)?.with_context(|| format!("the build number {build:?} names no build"))?;
    let mut broken: BTreeMap<JavaString, Vec<JavaString>> = BTreeMap::new();
    for plugin in &plugins {
        let bound = |value: &Option<String>| -> anyhow::Result<BuildNumber> {
            Ok(BuildNumber::parse(value.as_deref().unwrap_or(""), build)?.unwrap_or_else(|| current.clone()))
        };
        let original_since = bound(&plugin.original_since)?;
        let original_until = bound(&plugin.original_until)?;
        let since = bound(&plugin.since)?;
        let until = bound(&plugin.until)?;
        if original_since <= current && current <= original_until && (current > until || current < since) {
            let versions = broken.entry(JavaString::new(&plugin.id)).or_default();
            let version = JavaString::new(&plugin.version);
            if let Err(index) = versions.binary_search(&version) {
                versions.insert(index, version);
            }
        }
    }

    let mut data = vec![2];
    write_java_utf(&mut data, build)?;
    let count = i32::try_from(broken.len()).context("the broken plugin list has too many plugins")?;
    data.extend_from_slice(&count.to_be_bytes());
    for (id, versions) in &broken {
        write_java_utf(&mut data, &id.text)?;
        let Ok(count) = u16::try_from(versions.len()) else {
            bail!("the plugin {} has too many broken versions: {}", id.text, versions.len());
        };
        data.extend_from_slice(&count.to_be_bytes());
        for version in versions {
            write_java_utf(&mut data, &version.text)?;
        }
    }
    Ok(data)
}

/// A string ordered as a Java `String` is: by its UTF-16 code units.
#[derive(Debug, PartialEq, Eq)]
struct JavaString {
    text: String,
    units: Vec<u16>,
}

impl JavaString {
    fn new(text: &str) -> Self {
        Self {
            text: text.to_owned(),
            units: text.encode_utf16().collect(),
        }
    }
}

impl PartialOrd for JavaString {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

impl Ord for JavaString {
    fn cmp(&self, other: &Self) -> Ordering {
        self.units.cmp(&other.units)
    }
}

/// Java `writeUTF`: a big-endian `u16` byte length and the modified UTF-8 form of `value`. Modified UTF-8 writes NUL as
/// two bytes and each UTF-16 code unit of a character outside the basic plane as three bytes.
fn write_java_utf(data: &mut Vec<u8>, value: &str) -> anyhow::Result<()> {
    let mut bytes = Vec::with_capacity(value.len());
    for unit in value.encode_utf16() {
        let [high, low] = unit.to_be_bytes();
        match unit {
            0x0001..=0x007F => bytes.push(low),
            0x0000 | 0x0080..=0x07FF => bytes.extend_from_slice(&[0xC0 | high << 2 | low >> 6, 0x80 | (low & 0x3F)]),
            _ => bytes.extend_from_slice(&[0xE0 | high >> 4, 0x80 | (high & 0x0F) << 2 | low >> 6, 0x80 | (low & 0x3F)]),
        }
    }
    let Ok(length) = u16::try_from(bytes.len()) else {
        bail!("the text is too long for writeUTF: {} bytes", bytes.len());
    };
    data.extend_from_slice(&length.to_be_bytes());
    data.extend_from_slice(&bytes);
    Ok(())
}

/// A component that is a snapshot, a placeholder or `*`: above every number, as `SNAPSHOT_VALUE` is.
const SNAPSHOT: i32 = i32::MAX;

/// The components of a build number. The product code takes no part in the order.
#[derive(Clone, Debug)]
struct BuildNumber {
    components: Vec<i32>,
}

impl BuildNumber {
    /// `BuildNumber.fromString` of `brokenPlugins.kt`: `None` for an empty text or an empty baseline, and an error for a
    /// component that is no number. A placeholder stands for `current`.
    fn parse(text: &str, current: &str) -> anyhow::Result<Option<Self>> {
        let version = text.trim_matches(|char: char| char <= ' ');
        if version.is_empty() {
            return Ok(None);
        }
        let code = match version.find('-') {
            Some(separator) if separator > 0 => &version[separator + 1..],
            _ => version,
        };
        if is_placeholder(code) {
            if text == current {
                bail!("the build number {current:?} is a placeholder");
            }
            return Self::parse(current, current);
        }
        match code.find('.') {
            Some(separator) if separator > 0 => {
                if code[..separator].trim_matches(|char: char| char <= ' ').is_empty() {
                    return Ok(None);
                }
                let mut parts: Vec<&str> = code.split('.').collect();
                while parts.last() == Some(&"") {
                    parts.pop();
                }
                let mut components = Vec::with_capacity(parts.len());
                for part in parts {
                    let component = parse_component(version, part)?;
                    components.push(component);
                    if component == SNAPSHOT {
                        break;
                    }
                }
                Ok(Some(Self { components }))
            }
            _ => {
                let build = parse_component(version, code)?;
                // A number up to 2000 is a baseline, a larger one a build of a historic baseline.
                let components = if build <= 2000 {
                    vec![build, 0]
                } else {
                    vec![historic_baseline(build), build]
                };
                Ok(Some(Self { components }))
            }
        }
    }
}

fn is_placeholder(value: &str) -> bool {
    matches!(value, "__BUILD_NUMBER__" | "__BUILD__")
}

fn parse_component(version: &str, code: &str) -> anyhow::Result<i32> {
    if code == "SNAPSHOT" || code == "*" || is_placeholder(code) {
        return Ok(SNAPSHOT);
    }
    code.parse().ok().with_context(|| format!("Invalid version number: {version}"))
}

/// `getBaseLineForHistoricBuilds` of `brokenPlugins.kt`, see https://plugins.jetbrains.com/docs/intellij/build-number-ranges.html.
const fn historic_baseline(build: i32) -> i32 {
    match build {
        10000.. => 88,
        9500.. => 85,
        9100.. => 81,
        8000.. => 80,
        7500.. => 75,
        7200.. => 72,
        6900.. => 69,
        6500.. => 65,
        6000.. => 60,
        5000.. => 55,
        4000.. => 50,
        _ => 40,
    }
}

impl PartialEq for BuildNumber {
    fn eq(&self, other: &Self) -> bool {
        self.cmp(other) == Ordering::Equal
    }
}

impl Eq for BuildNumber {}

impl PartialOrd for BuildNumber {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

impl Ord for BuildNumber {
    fn cmp(&self, other: &Self) -> Ordering {
        for (mine, theirs) in self.components.iter().zip(&other.components) {
            match (*mine == SNAPSHOT, *theirs == SNAPSHOT) {
                (true, true) => return Ordering::Equal,
                (true, false) => return Ordering::Greater,
                (false, true) => return Ordering::Less,
                (false, false) => match mine.cmp(theirs) {
                    Ordering::Equal => {}
                    ordering => return ordering,
                },
            }
        }
        self.components.len().cmp(&other.components.len())
    }
}

#[cfg(test)]
mod tests;
