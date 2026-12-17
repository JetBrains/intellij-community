// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The auto-upload list `build/plugins-autoupload.txt`: the published plugins that go to JetBrains Marketplace. It is a
//! port of `PluginAutoPublishList` of the build scripts.

use std::collections::BTreeSet;

use anyhow::{Result, bail};

/// The rules of the list, in lower case. A rule is a main module, `+<product code>:<main module>`,
/// `-<product code>:<main module>` or `-<product code>:*`.
pub(crate) struct AutoUploadList {
    rules: BTreeSet<String>,
}

impl AutoUploadList {
    /// Reads the rules of `text`. A line loses the text from `//` and from `#` on, and the whitespace around it. An
    /// empty line has no rule. The rules compare without the case, as `String.CASE_INSENSITIVE_ORDER` does.
    pub(crate) fn parse(text: &str) -> Self {
        let rules = text
            .lines()
            .map(|line| {
                let line = line.split("//").next().unwrap_or_default();
                line.split('#').next().unwrap_or_default().trim()
            })
            .filter(|line| !line.is_empty())
            .map(str::to_lowercase)
            .collect();
        Self { rules }
    }

    /// Whether the list publishes the plugin of `module` for the product `product_code`: a rule names the module for
    /// every product or for this product, and no rule excludes it for this product. A rule for this product beside a
    /// rule for every product, or beside an exclusion, is an error.
    pub(crate) fn publishes(&self, product_code: &str, module: &str) -> Result<bool> {
        let has = |rule: &str| self.rules.contains(&rule.to_lowercase());
        let every_product = has(module);
        let this_product = has(&format!("+{product_code}:{module}"));
        let excluded = has(&format!("-{product_code}:{module}")) || has(&format!("-{product_code}:*"));
        if this_product && (excluded || every_product) {
            bail!("the auto-upload list has an unsupported combination of rules for {module} and the product {product_code}");
        }
        Ok(!excluded && (every_product || this_product))
    }
}

#[cfg(test)]
mod tests;
