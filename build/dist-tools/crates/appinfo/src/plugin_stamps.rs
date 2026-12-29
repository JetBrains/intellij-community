// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The version and the since and until range of a plugin.
//!
//! This is the part of `doPatchPluginXml`
//! (`community/platform/build-scripts/src/org/jetbrains/intellij/build/impl/PluginXmlPatcher.kt`) that reads the build
//! number. The descriptor of a build from the sources states only the version of `build.txt`, see
//! [`write_plugin_version`]. The tools that write a published plugin zip or the jars of an installer replace it with the
//! whole [`VersionStamp`] of their build number.
//!
//! The **position** of a created element is data, not a detail. A new `version` goes straight after the first of `id` or
//! `name`, and to position 0 when the descriptor states neither. A new `idea-version` goes straight after the `version`.

use std::fmt;

use anyhow::{Result, bail};

use crate::descriptorxml::{Element, Node};

/// `SnapshotBuildNumber.SNAPSHOT_SUFFIX`
/// (`community/platform/build-scripts/src/org/jetbrains/intellij/build/impl/SnapshotBuildNumber.kt:21`).
const SNAPSHOT_SUFFIX: &str = ".SNAPSHOT";

/// `SNAPSHOT_VERSION_SEGMENT` of the same file: what a `.SNAPSHOT` suffix becomes. A fixed number and not the build
/// date, so that two builds of one commit state one version.
const SNAPSHOT_VERSION_SEGMENT: &str = "99999999";

/// `CompatibleBuildRange` (`community/platform/build-scripts/src/org/jetbrains/intellij/build/CompatibleBuildRange.kt`).
///
/// `ANY_WITH_SAME_BASELINE` is deprecated in the platform, and no plugin of this population states it.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CompatibleBuildRange {
    /// The plugin is compatible with this build number alone.
    Exact,
    /// The plugin is compatible with builds of the same release (`<major>.<minor>.*`).
    RestrictedToSameRelease,
    /// The plugin is compatible with the newer builds of the same baseline.
    NewerWithSameBaseline,
}

impl CompatibleBuildRange {
    /// Reads the name of the range. No rule states `RESTRICTED_TO_SAME_RELEASE` in plugin stamps, so it is refused like
    /// an unknown name.
    pub fn parse(value: &str) -> Result<Self> {
        match value {
            "EXACT" => Ok(Self::Exact),
            "NEWER_WITH_SAME_BASELINE" => Ok(Self::NewerWithSameBaseline),
            other => bail!("the compatible build range '{other}' is not supported, only EXACT and NEWER_WITH_SAME_BASELINE are"),
        }
    }
}

/// `computePluginBuildNumber` (`community/platform/build-scripts/src/org/jetbrains/intellij/build/impl/SnapshotBuildNumber.kt`).
///
/// It replaces the `.SNAPSHOT` suffix with a fixed number, and it appends `.0` when the result has one dot or none. The
/// semantic-version check of the platform stays. A build number that the platform refuses must not reach a jar through
/// this binary instead.
pub fn plugin_build_number(build_number: &str) -> Result<String> {
    let mut value = if build_number.ends_with(SNAPSHOT_SUFFIX) {
        build_number.replace(SNAPSHOT_SUFFIX, &format!(".{SNAPSHOT_VERSION_SEGMENT}"))
    } else {
        build_number.to_owned()
    };
    if value.matches('.').count() <= 1 {
        value.push_str(".0");
    }
    if !is_semantic_version(&value) {
        bail!("the plugin build number {value} is expected to match the Semantic Versioning, see https://semver.org");
    }
    Ok(value)
}

/// `SemVer.parseFromText(text) != null` (`community/platform/util/base/src/com/intellij/util/text/SemVer.java:189-217`).
///
/// It is a port of that reader and not of the specification. The platform accepts a leading zero and a numeric segment
/// of any width, and it reads the patch up to the first `-` or `+`.
fn is_semantic_version(text: &str) -> bool {
    let Some((major, rest)) = text.split_once('.') else {
        return false;
    };
    let Some((minor, rest)) = rest.split_once('.') else {
        return false;
    };
    let patch = rest.find(['-', '+']).map_or(rest, |end| &rest[..end]);
    is_non_negative_integer(major) && is_non_negative_integer(minor) && is_non_negative_integer(patch)
}

/// `StringUtilRt.parseInt(text, -1) >= 0`, which is what the three segment checks come down to.
///
/// A segment is an optional sign, then decimal digits, within 64 bits. `Integer.parseInt` accepts only 32 bits, and no
/// build number has a longer segment.
fn is_non_negative_integer(text: &str) -> bool {
    text.parse::<i64>().is_ok_and(|value| value >= 0)
}

/// `buildNumberRegex` (`community/platform/build-scripts/src/org/jetbrains/intellij/build/impl/PluginXmlPatcher.kt:24`),
/// which is `(\d+\.)+\d+`. It is a scan and not a regular expression, so the two shapes below read together.
fn build_number_shape(build_number: &str) -> bool {
    let segments: Vec<&str> = build_number.split('.').collect();
    segments.len() >= 2
        && segments
            .iter()
            .all(|segment| !segment.is_empty() && segment.bytes().all(|byte| byte.is_ascii_digit()))
}

/// `digitDotDigitRegex` (`PluginXmlPatcher.kt:25`), which is `\d+\.\d+`.
fn digit_dot_digit_shape(build_number: &str) -> bool {
    build_number_shape(build_number) && build_number.matches('.').count() == 1
}

/// `getCompatiblePlatformVersionRange`
/// (`community/platform/build-scripts/src/org/jetbrains/intellij/build/impl/PluginXmlPatcher.kt:27-49`).
///
/// It returns the `since-build` and the `until-build` that the stamps stage writes.
pub fn compatible_platform_version_range(compatible_build_range: CompatibleBuildRange, build_number: &str) -> (String, String) {
    if compatible_build_range == CompatibleBuildRange::Exact || !build_number_shape(build_number) {
        return (build_number.to_owned(), build_number.to_owned());
    }

    // A build number of this shape has at least one dot.
    let last_dot = build_number.rfind('.').unwrap_or(build_number.len());
    let since_build = if digit_dot_digit_shape(build_number) {
        build_number
    } else {
        &build_number[..last_dot]
    };
    let until_build = match compatible_build_range {
        CompatibleBuildRange::RestrictedToSameRelease => format!("{since_build}.*"),
        CompatibleBuildRange::NewerWithSameBaseline => {
            let end = build_number.find('.').unwrap_or(build_number.len());
            format!("{}.*", &build_number[..end])
        }
        CompatibleBuildRange::Exact => unreachable!(),
    };
    (since_build.to_owned(), until_build)
}

/// The version that a plugin states: [`plugin_build_number`] of `build_number` with `version_suffix`, such as `-IJ`.
pub fn plugin_version(build_number: &str, version_suffix: &str) -> Result<String> {
    Ok(plugin_build_number(build_number)? + version_suffix)
}

/// Writes `version` into `root`. A stated `version` keeps its position and takes the new text.
pub fn write_plugin_version(root: &mut Element, version: &str) {
    get_or_create_top_element(root, "version", &["id", "name"]).set_text(version);
}

/// The version and the since and until range that a plugin descriptor states.
///
/// A published zip and an installer take the stamp of a plugin from [`VersionStamp::compute`]. A tool that keeps two forms
/// of one descriptor equal copies the stamp with [`VersionStamp::read`] and [`VersionStamp::write`].
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct VersionStamp {
    pub version: String,
    pub since_build: String,
    pub until_build: String,
}

impl VersionStamp {
    /// The version is [`plugin_version`], and the range is [`compatible_platform_version_range`].
    pub fn compute(build_number: &str, version_suffix: &str, compatible_build_range: CompatibleBuildRange) -> Result<Self> {
        let version = plugin_version(build_number, version_suffix)?;
        let (since_build, until_build) = compatible_platform_version_range(compatible_build_range, build_number);
        Ok(Self {
            version,
            since_build,
            until_build,
        })
    }

    /// The stamp that `root` states, or `None` when the descriptor lacks the version or an end of the range.
    pub fn read(root: &Element) -> Option<Self> {
        let idea_version = root.child("idea-version")?;
        Some(Self {
            version: root.child("version")?.text().trim().to_owned(),
            since_build: idea_version.attribute("since-build")?.to_owned(),
            until_build: idea_version.attribute("until-build")?.to_owned(),
        })
    }

    /// Writes the stamp into `root`. A stated `version` or `idea-version` keeps its position and takes the stamp, and the
    /// descriptor gets each missing element.
    pub fn write(&self, root: &mut Element) {
        write_plugin_version(root, &self.version);
        let idea_version = get_or_create_top_element(root, "idea-version", &["version"]);
        idea_version.set_attribute("since-build", &self.since_build);
        idea_version.set_attribute("until-build", &self.until_build);
    }
}

impl fmt::Display for VersionStamp {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(formatter, "{} ({} to {})", self.version, self.since_build, self.until_build)
    }
}

/// `getOrCreateTopElement` (`PluginXmlPatcher.kt:296-315`).
///
/// It returns the existing child when the root has one. Otherwise it creates one, straight after the first of `anchors`
/// that the root states, or at position 0 when the root states none of them.
fn get_or_create_top_element<'r>(root: &'r mut Element, name: &str, anchors: &[&str]) -> &'r mut Element {
    let index = if let Some(index) = root.child_index(name) {
        index
    } else {
        let index = anchors
            .iter()
            .find_map(|anchor| root.child_index(anchor))
            .map_or(0, |anchor| anchor + 1);
        root.insert_child(index, Element::new(name));
        index
    };
    match &mut root.children[index] {
        Node::Element(element) => element,
        _ => unreachable!("the index points at an element"),
    }
}

#[cfg(test)]
mod tests;
