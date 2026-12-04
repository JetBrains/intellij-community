// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The built-in modules file that the IDE command `listBundledPlugins` writes (`BundledPluginsLister.kt`), read as
//! `BuiltinModulesFileData` of `BuildContext.kt`. `product-info.json` states its lists in the keys `bundledPlugins`,
//! `modules`, `fileExtensions` and `layout`, as `productInfoJsonWithBuiltinModules` of `ProductInfoGenerator.kt` merges them.
//!
//! The Kotlin reader refuses an unknown key and an unknown kind, and so does this reader. A list that the file leaves out
//! is empty, as the Kotlin defaults say.

use serde::{Deserialize, Serialize};

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct BuiltinModules {
    /// The ids of the bundled plugins, in the order of the file.
    #[serde(default)]
    pub plugins: Vec<String>,
    /// The layout items, in the order of the file.
    #[serde(default)]
    pub layout: Vec<LayoutItem>,
    /// The file name patterns of the bundled file types, in the order of the file.
    #[serde(default)]
    pub file_extensions: Vec<String>,
}

impl BuiltinModules {
    /// `builtinPluginAliases` of `ProductInfoGenerator.kt`: the name of each plugin alias of the layout, in layout order.
    pub(crate) fn plugin_aliases(&self) -> Vec<&str> {
        self.layout
            .iter()
            .filter(|item| item.kind == LayoutItemKind::PluginAlias)
            .map(|item| item.name.as_str())
            .collect()
    }
}

/// `ProductInfoLayoutItem` of `ProductInfoLayoutItem.kt`. The encoder leaves out an empty class path, as kotlinx does at
/// the default value.
#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct LayoutItem {
    pub name: String,
    pub kind: LayoutItemKind,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub class_path: Vec<String>,
}

/// `ProductInfoLayoutItemKind` of `ProductInfoLayoutItem.kt`.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum LayoutItemKind {
    Plugin,
    PluginAlias,
    ProductModuleV2,
    ModuleV2,
}

pub(crate) fn parse_builtin_modules(text: &[u8]) -> anyhow::Result<BuiltinModules> {
    serde_json::from_slice(text).map_err(|error| anyhow::anyhow!("cannot read the built-in modules: {error}"))
}

#[cfg(test)]
mod tests;
