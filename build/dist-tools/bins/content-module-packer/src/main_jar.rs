// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The merge of a main jar: the content modules that the layout file of the plugin places in the main jar.
//!
//! The recipe states every candidate, because the analysis cannot read the descriptors. The layout file names the
//! candidates that merge. The others go to the unused inputs list of the action, so a change of their bytes does not
//! rerun it.

use std::fmt::Write as _;

use anyhow::{Context as _, Result, bail};
use jarpack::{MainJarMerge, MergeSpec, Source};
use pluginlayout::Layout;

/// Appends a `module=` source to `spec` for each content module that the layout merges, in the order of the layout, and
/// writes the unused inputs list. A merged module that no candidate names fails, because the jar would lack its
/// classes.
pub(crate) fn resolve(spec: &mut MergeSpec, merge: &MainJarMerge) -> Result<()> {
    let layout = Layout::read(&merge.layout)?;
    let mut used = vec![false; merge.candidates.len()];
    for module in layout.main_jar_modules() {
        let Some(index) = merge.candidates.iter().position(|candidate| candidate.module == module) else {
            bail!(
                "{}: the layout {} merges the content module {module} into the main jar, and the recipe names no candidate of it",
                spec.output.display(),
                merge.layout.display()
            );
        };
        used[index] = true;
        spec.sources.push(Source::module(&merge.candidates[index].path));
    }
    if let Some(list) = &merge.unused_inputs_list {
        let mut text = String::new();
        for (candidate, _) in merge.candidates.iter().zip(&used).filter(|(_, used)| !**used) {
            let _ = writeln!(text, "{}", candidate.recipe_path);
        }
        std::fs::write(list, text).with_context(|| list.display().to_string())?;
    }
    Ok(())
}

#[cfg(test)]
mod tests;
