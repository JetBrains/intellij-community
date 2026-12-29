// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The plugins of `runtime-module-repository-layout.json`, as the installer steps select them.

use std::fs;
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use serde::Deserialize;

const BUILT_IN_HELP_MODULE: &str = "intellij.platform.builtInHelp";
const MODULE_KIND: &str = "module";

#[derive(Debug, Deserialize)]
pub(crate) struct RuntimeLayout {
    plugins: Vec<RuntimePlugin>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct RuntimePlugin {
    descriptor_module: String,
    #[serde(default)]
    additional_frontend_only_plugin: bool,
    entries: Vec<RuntimeEntry>,
}

#[derive(Debug, Deserialize)]
struct RuntimeEntry {
    kind: String,
    name: String,
    path: Option<String>,
}

/// One module of a plugin and its jar relative to the home, in slash form.
#[derive(Clone, Copy)]
pub(crate) struct ModuleJar<'a> {
    pub(crate) module: &'a str,
    pub(crate) jar: &'a str,
}

/// A bundled plugin that this build packs.
pub(crate) struct BundledPlugin<'a> {
    pub(crate) main_module: &'a str,
    /// The jar with `META-INF/plugin.xml`, relative to the home in slash form.
    pub(crate) main_jar: &'a str,
    pub(crate) content_modules: Vec<ModuleJar<'a>>,
}

impl BundledPlugin<'_> {
    /// The directory of the plugin below `plugins/`.
    pub(crate) fn directory(&self) -> Result<&str> {
        self.main_jar
            .strip_prefix("plugins/")
            .and_then(|path| path.split_once('/'))
            .map(|(directory, _)| directory)
            .with_context(|| {
                format!(
                    "the main jar {} of the plugin {} is in no plugin directory",
                    self.main_jar, self.main_module
                )
            })
    }
}

impl RuntimeLayout {
    /// Reads a layout. A layout without a placed plugin fails, because its first placed plugin is the core plugin.
    pub(crate) fn read(path: &Path) -> Result<Self> {
        let text = fs::read_to_string(path).with_context(|| format!("cannot read {}", path.display()))?;
        let mut layout: Self =
            serde_json::from_str(&text).with_context(|| format!("{} is not a runtime module repository layout", path.display()))?;
        layout.plugins.retain(|plugin| !plugin.additional_frontend_only_plugin);
        if layout.plugins.is_empty() {
            bail!("The layout {} has no plugin", path.display());
        }
        Ok(layout)
    }

    /// The modules of the core plugin with their jars.
    pub(crate) fn core_modules(&self) -> Result<Vec<ModuleJar<'_>>> {
        self.plugins[0].modules()
    }

    /// The bundled plugins without the core plugin and the built-in help plugin. A plugin without a main jar fails.
    pub(crate) fn bundled_plugins(&self) -> Result<Vec<BundledPlugin<'_>>> {
        self.plugins[1..]
            .iter()
            .filter(|plugin| plugin.descriptor_module != BUILT_IN_HELP_MODULE)
            .map(|plugin| {
                let main_module = plugin.descriptor_module.as_str();
                let (main, content_modules): (Vec<_>, Vec<_>) =
                    plugin.modules()?.into_iter().partition(|entry| entry.module == main_module);
                let [main] = main[..] else {
                    bail!("the plugin {main_module} has {} main jars, not one", main.len());
                };
                Ok(BundledPlugin {
                    main_module,
                    main_jar: main.jar,
                    content_modules,
                })
            })
            .collect()
    }
}

impl RuntimePlugin {
    fn modules(&self) -> Result<Vec<ModuleJar<'_>>> {
        self.entries
            .iter()
            .filter(|entry| entry.kind == MODULE_KIND)
            .map(|entry| {
                let Some(jar) = entry.path.as_deref() else {
                    bail!("The module {} of the plugin {} has no path", entry.name, self.descriptor_module);
                };
                Ok(ModuleJar { module: &entry.name, jar })
            })
            .collect()
    }
}
