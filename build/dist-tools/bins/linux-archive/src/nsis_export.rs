// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Collects a Windows Bazel export (`export` + `local-layout.json`) into [`nsis::NsisInput::FileList`] inputs.

use std::path::{Path, PathBuf};

use anyhow::{Result, bail};
use component::layout::read_layout;
use homestage::home::{ExportLinks, Metadata, export_home, layout_home_prefix, plan_home};
use homestage::join_slash;

/// Collected files and optional `product-info.json` path from a Windows Bazel export.
#[derive(Debug)]
pub(crate) struct CollectedBazelNsisInput {
    pub(crate) files: Vec<(String, PathBuf)>,
    pub(crate) product_info: Option<PathBuf>,
}

/// Validates and collects the files of a Windows Bazel export for [`nsis::NsisInput::FileList`].
pub(crate) fn collect_bazel_export_nsis_input(export: &Path, layout: &Path) -> Result<CollectedBazelNsisInput> {
    let prefix = layout_home_prefix(layout);
    if !prefix.is_empty() {
        bail!("NSIS installer requires a Windows export at the root, not prefix {prefix:?}");
    }
    let parsed_layout = read_layout(layout)?;
    let export_home = export_home(export, prefix)?;
    let plan = plan_home(&export_home, &parsed_layout, Metadata::LeaveOutDev, ExportLinks::Staged)?;
    if !plan.links.is_empty() {
        bail!(
            "NSIS installer export {} contains {} symbolic link(s), which Windows installers do not support",
            export_home.display(),
            plan.links.len()
        );
    }
    let mut files = Vec::with_capacity(plan.files.len());
    for job in plan.files {
        let source = join_slash(&export_home, &job.path);
        files.push((job.path, source));
    }
    let product_info = export_home.join("product-info.json");
    Ok(CollectedBazelNsisInput {
        files,
        product_info: product_info.is_file().then_some(product_info),
    })
}

#[cfg(test)]
mod tests;
