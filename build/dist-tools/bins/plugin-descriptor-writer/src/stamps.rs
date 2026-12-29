// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The stamps stage of the plugin descriptor patch.
//!
//! This is `doPatchPluginXml` (`community/platform/build-scripts/src/org/jetbrains/intellij/build/impl/PluginXmlPatcher.kt`),
//! the stage after `reserialized` in the stage list of `main.rs`, without the version and the range. It runs over the
//! element tree of the round trip, and the descriptor of every plugin reaches it.
//!
//! [`write_snapshot_version`] states the version, after the includes resolve. No stage states a since and until range,
//! because the run time checks no range of a bundled plugin. The tools that write a published plugin zip or the jars of
//! an installer stamp both for their build number, see `appinfo::plugin_stamps`.
//!
//! The stage does two things, and each one moves bytes:
//!
//!  1. it detaches `product-descriptor` for a bundled plugin, or stamps `eap`, `release-date` and `release-version` on
//!     it.
//!  2. it puts the text of `description` and `change-notes` back into a CDATA section. That makes a descriptor
//!     smaller: the round trip escaped that prose, and the CDATA frame removes the escapes.

use anyhow::{Result, bail};
use appinfo::plugin_stamps::{plugin_version, write_plugin_version};

use crate::descriptorxml::{Element, Node};

/// Every fact that the stamps stage reads, and nothing else.
///
/// It is the subset of `PluginDescriptorPatchRequest` (`PluginXmlPatcher.kt:57-77`) that `doPatchPluginXml` takes, without
/// the version and the range. The fields that request holds for the other stages, or for the report, are absent on
/// purpose. A field that this stage
/// must not read must not be reachable from it.
#[derive(Clone, Debug, Default)]
pub(crate) struct Request {
    /// The stamps of a retained `product-descriptor`, or `None` to detach the element. A distribution that Bazel builds
    /// publishes no plugin, so `pluginsToPublish` of the platform is empty and
    /// `retainProductDescriptorForBundledPlugin` alone decides.
    pub product_descriptor: Option<ProductDescriptorStamps>,
}

/// The three facts that a retained `product-descriptor` takes. A distribution that Bazel builds derives them from the
/// baseline of `build.txt`, the pinned build date and the rule, and reads no application info. See
/// `retained_product_stamps` of `main.rs`.
#[derive(Clone, Debug, Default)]
pub(crate) struct ProductDescriptorStamps {
    pub release_date: String,
    pub release_version: String,
    /// Sets or clears the `eap` attribute.
    pub is_eap: bool,
}

/// The two elements whose prose goes back into a CDATA section, in the order the platform visits them
/// (`PluginXmlPatcher.kt:286`).
const CDATA_ELEMENTS: [&str; 2] = ["description", "change-notes"];

/// Runs the stamps stage over the root element, in place.
pub(crate) fn apply(root: &mut Element, request: &Request) {
    if let Some(index) = root.child_index("product-descriptor") {
        let Some(stamps) = &request.product_descriptor else {
            root.children.remove(index);
            return cdata(root);
        };
        if let Node::Element(product_descriptor) = &mut root.children[index] {
            if stamps.is_eap {
                product_descriptor.set_attribute("eap", "true");
            } else {
                product_descriptor.remove_attribute("eap");
            }
            // A release date that the descriptor already states wins, unless it starts with `__`. That prefix is how a
            // descriptor states a placeholder that the build must replace (`PluginXmlPatcher.kt:276-280`).
            if product_descriptor
                .attribute("release-date")
                .is_none_or(|stated| stated.starts_with("__"))
            {
                product_descriptor.set_attribute("release-date", &stamps.release_date);
            }
            product_descriptor.set_attribute("release-version", &stamps.release_version);
        }
    }
    cdata(root);
}

/// States the version of a plugin of a build from the sources: the plugin build number of `build.txt` with the version
/// suffix of the plugin.
///
/// It runs after the includes resolve, so it replaces the version of an included descriptor too. `build.txt` changes once
/// for each baseline, so an installer build does not write the descriptor again.
pub(crate) fn write_snapshot_version(root: &mut Element, build_number: &str, version_suffix: &str) -> Result<()> {
    write_plugin_version(root, &plugin_version(build_number, version_suffix)?);
    Ok(())
}

/// The last step of the stage: the prose of `description` and `change-notes` goes back into a CDATA section.
fn cdata(root: &mut Element) {
    // The round trip escaped this prose as element text, so the frame has to go back on. An empty element keeps its
    // text content, because `CDATA("")` is not what the platform writes there (`PluginXmlPatcher.kt:286-293`).
    for name in CDATA_ELEMENTS {
        let Some(index) = root.child_index(name) else {
            continue;
        };
        if let Node::Element(element) = &mut root.children[index] {
            let text = element.text();
            if !text.is_empty() {
                element.set_cdata(text);
            }
        }
    }
}

/// The `release-version` that a distribution that Bazel builds stamps on a retained `product-descriptor`.
///
/// The baseline of the build number names the release: `271` is the release 2027.1. The value has the shape of
/// `ApplicationInfo.release_version_for_licensing` of the `appinfo` crate, the major version, the main part of the
/// minor version and `00`. So `271.SNAPSHOT` gives `2027100`. A baseline of three digits is the only shape that names
/// a release.
pub(crate) fn release_version_for_licensing(build_number: &str) -> Result<String> {
    let baseline = build_number.split('.').next().unwrap_or_default();
    if baseline.len() != 3 || !baseline.bytes().all(|byte| byte.is_ascii_digit()) {
        bail!("the build number {build_number:?} has no baseline of three digits, so it names no release version");
    }
    Ok(format!("20{}{}00", &baseline[..2], &baseline[2..]))
}

#[cfg(test)]
mod tests;
