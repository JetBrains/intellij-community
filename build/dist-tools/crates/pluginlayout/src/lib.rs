// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The layout file of one plugin, `layout.json`: where each content module of the plugin goes.
//!
//! The descriptor writer writes the file, because only the descriptors state `<content>` and the `loading` of each
//! module. The packer reads it to merge the content modules of the main jar, and the collector reads it to place the jar
//! of each other content module. So the destination of a content module jar is a fact of the build, not of the
//! analysis.
//!
//! The conventions are those of the `ij_plugin` rule:
//!
//! - an `embedded` module goes to `lib/<module>.jar`, and every other module to `lib/modules/<module>.jar`;
//! - a module merges into the main jar when it is not `embedded`, its descriptor states `package`, and it has exactly
//!   one jar;
//! - the main jar is `lib/<descriptor module>.jar`, without the `intellij.` prefix and with `-` for each `.`.
//!
//! [`Layout::validate`] holds the rules that a file must obey, and every reader applies them. `API.md` beside this
//! crate lists the refused input.

use std::collections::HashSet;
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use serde::{Deserialize, Serialize};

/// The version of the layout format. A reader refuses every other value.
pub const VERSION: u32 = 1;

/// The `loading` attribute of a `<module>` of `<content>`. A module that states none is [`Loading::Optional`].
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "kebab-case")]
pub enum Loading {
    Required,
    Optional,
    Embedded,
    OnDemand,
}

impl Loading {
    /// Reads the `loading` attribute of a `<module>`. An absent attribute is [`Loading::Optional`], as the plugin loader
    /// reads it.
    pub fn parse(attribute: Option<&str>) -> Result<Self> {
        match attribute {
            None | Some("optional") => Ok(Self::Optional),
            Some("required") => Ok(Self::Required),
            Some("embedded") => Ok(Self::Embedded),
            Some("on-demand") => Ok(Self::OnDemand),
            Some(other) => bail!("the loading rule '{other}' is unknown, expected required, optional, embedded or on-demand"),
        }
    }

    /// The value of the attribute.
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Required => "required",
            Self::Optional => "optional",
            Self::Embedded => "embedded",
            Self::OnDemand => "on-demand",
        }
    }

    /// Whether the plugin can load without the module. Only such a module can stay unbound in the standalone community
    /// repository.
    pub const fn is_optional(self) -> bool {
        matches!(self, Self::Optional | Self::OnDemand)
    }
}

/// Where the classes of one content module go.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub enum Placement {
    /// The own jar of the module, at this destination relative to the plugin directory. It is always
    /// [`content_module_destination`] of the module.
    Jar(String),
    /// The module merges into the main jar, and it has no jar of its own.
    MainJar,
}

/// One content module of the plugin, in the order of `<content>`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct ContentModule {
    /// The name that `<module name="...">` states.
    pub name: String,
    pub loading: Loading,
    pub placement: Placement,
    /// Whether the embedded descriptor of the module states `separate-jar="true"`. It is true for a module whose
    /// descriptor states `package` and that has its own jar.
    #[serde(default, skip_serializing_if = "is_false")]
    pub separate_jar: bool,
}

/// The layout of one plugin.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Layout {
    pub version: u32,
    /// The JPS module whose resources hold `META-INF/plugin.xml`.
    pub descriptor_module: String,
    /// Every content module of the descriptor that the plugin ships, in the order of `<content>`.
    pub content_modules: Vec<ContentModule>,
    /// The optional content modules that the plugin binds no target to, in the order of `<content>`. The writer removed
    /// their `<module>` from the descriptor. Only the standalone community repository skips a module.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub skipped_modules: Vec<String>,
}

impl Layout {
    /// Reads and validates a layout file. The error names the file.
    pub fn read(path: &Path) -> Result<Self> {
        let data = std::fs::read(path).with_context(|| path.display().to_string())?;
        Self::from_slice(&data).with_context(|| path.display().to_string())
    }

    /// Decodes and validates one layout document.
    pub fn from_slice(data: &[u8]) -> Result<Self> {
        let layout: Self = serde_json::from_slice(data)?;
        layout.validate()?;
        Ok(layout)
    }

    /// The text of the file: indented JSON with a final line end. The fields keep their declaration order, so one layout
    /// has one text.
    pub fn to_text(&self) -> Result<String> {
        self.validate()?;
        let mut text = serde_json::to_string_pretty(self)?;
        text.push('\n');
        Ok(text)
    }

    /// Checks the rules that the type cannot state. Each refusal names the module.
    pub fn validate(&self) -> Result<()> {
        if self.version != VERSION {
            bail!("unsupported layout version {}, expected {VERSION}", self.version);
        }
        check_module_name(&self.descriptor_module)?;
        let mut names = HashSet::with_capacity(self.content_modules.len() + self.skipped_modules.len());
        for module in &self.content_modules {
            check_module_name(&module.name)?;
            if !names.insert(module.name.as_str()) {
                bail!("the content module '{}' is stated twice", module.name);
            }
            match &module.placement {
                Placement::Jar(destination) => {
                    let expected = content_module_destination(&module.name, module.loading);
                    if *destination != expected {
                        bail!(
                            "the {} content module '{}' goes to {expected}, not to {destination}",
                            module.loading.as_str(),
                            module.name
                        );
                    }
                }
                Placement::MainJar => {
                    if module.loading == Loading::Embedded {
                        bail!("the embedded content module '{}' cannot merge into the main jar", module.name);
                    }
                    if module.separate_jar {
                        bail!(
                            "the content module '{}' merges into the main jar, so it has no separate jar",
                            module.name
                        );
                    }
                }
            }
        }
        for name in &self.skipped_modules {
            check_module_name(name)?;
            if !names.insert(name.as_str()) {
                bail!("the skipped content module '{name}' is stated twice");
            }
        }
        Ok(())
    }

    /// The content module of this name.
    pub fn module(&self, name: &str) -> Option<&ContentModule> {
        self.content_modules.iter().find(|module| module.name == name)
    }

    /// The content modules that merge into the main jar, in the order of `<content>`. The packer merges them in this
    /// order, after the descriptor module.
    pub fn main_jar_modules(&self) -> impl Iterator<Item = &str> {
        self.content_modules
            .iter()
            .filter(|module| module.placement == Placement::MainJar)
            .map(|module| module.name.as_str())
    }
}

/// The destination of the own jar of a content module, relative to the plugin directory: `lib/<module>.jar` for an
/// `embedded` module, `lib/modules/<module>.jar` for every other one. `IjPluginPackager.packContentModuleJars` places
/// the jar the same way.
pub fn content_module_destination(name: &str, loading: Loading) -> String {
    match loading {
        Loading::Embedded => format!("lib/{name}.jar"),
        _ => format!("lib/modules/{name}.jar"),
    }
}

/// The destination of the main jar, relative to the plugin directory: `intellij.foo.bar` gives `lib/foo-bar.jar`. It is
/// `generateNameForPluginDescriptorJar` of `IjPluginPackager.kt`.
pub fn main_jar_destination(descriptor_module: &str) -> String {
    format!(
        "lib/{}.jar",
        descriptor_module
            .strip_prefix("intellij.")
            .unwrap_or(descriptor_module)
            .replace('.', "-")
    )
}

/// Whether a content module merges into the main jar: it is not `embedded`, its descriptor states `package`, and it has
/// exactly one jar. It is `ContentModuleData.shouldBeMergedToMainJar` of `IjPluginPackager.kt`.
pub const fn merges_into_main_jar(loading: Loading, states_package: bool, has_one_jar: bool) -> bool {
    !matches!(loading, Loading::Embedded) && states_package && has_one_jar
}

/// Refuses a module name that cannot name a jar file: an empty name, a name with a path separator, a name with a
/// control character, and `.` or `..`.
pub fn check_module_name(name: &str) -> Result<()> {
    if name.is_empty() || name == "." || name == ".." || name.contains(['/', '\\']) || name.chars().any(char::is_control) {
        bail!("{name:?} is not a module name that can name a jar");
    }
    Ok(())
}

const fn is_false(value: &bool) -> bool {
    !*value
}

#[cfg(test)]
mod tests;
