//! The descriptors of the content modules that `plugins/plugin-classpath.txt` embeds, kept in step with the replaced
//! jars.
//!
//! The prefix and the records of the plugin classpath embed the descriptor `<module>.xml` of each content module as the
//! CDATA body of its `<module>` element. A replacement jar can change such a descriptor: ZKM renames the classes that the
//! descriptor names. The build scripts write the plugin classpath after the scrambling step, so they embed the changed
//! descriptor. The composer does the same: [`changed_descriptors`] compares the root descriptors of each replaced jar
//! with the ones of its replacement, and [`reembed_prefix`] and [`reembed_part`] put each changed descriptor in place of
//! the old body.
//!
//! The embedded body of a module is the round trip of its `<module>.xml` through `appinfo::descriptorxml`, the form of
//! the descriptor writer. A body that is not the round trip of the old descriptor fails, so the new body follows the
//! same rule. ZKM also renames the classes of `META-INF/plugin.xml` of a bundled plugin that it scrambles. The record of
//! the plugin directory embeds the round trip of that descriptor, so the record takes the round trip of the new one. A
//! record that is not the round trip of the old descriptor fails, and so does a change of `META-INF/plugin.xml` outside a
//! plugin directory and a descriptor that only the replacement has.

use std::collections::BTreeMap;
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use appinfo::descriptorxml;
use component::manifest::ComponentEntry;
use jarpack::Jar;

use crate::compose::{DevBuildComponent, ReplacedFiles};

/// `PLUGIN_CLASSPATH_FORMAT_VERSION` of `classpath.kt`, the first byte of the prefix.
const PLUGIN_CLASSPATH_FORMAT_VERSION: u8 = 3;
const PLUGIN_DESCRIPTOR: &str = "META-INF/plugin.xml";
const CDATA_START: &str = "<![CDATA[";
const CDATA_END: &str = "]]></module>";

/// The descriptor of a content module in the replaced jar and in its replacement.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct ChangedDescriptor {
    pub(crate) original: String,
    pub(crate) replacement: String,
}

/// The changed descriptors of the replaced jars: the content-module descriptors by module name, and the plugin
/// descriptors `META-INF/plugin.xml` by plugin directory.
#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct DescriptorChanges {
    pub(crate) modules: BTreeMap<String, ChangedDescriptor>,
    pub(crate) plugins: BTreeMap<String, ChangedDescriptor>,
}

impl DescriptorChanges {
    pub(crate) fn is_empty(&self) -> bool {
        self.modules.is_empty() && self.plugins.is_empty()
    }
}

/// The changed descriptors of the replaced jars of `components`. A replaced file that is no jar has no descriptor.
pub(crate) fn changed_descriptors(components: &[DevBuildComponent], replaced: &ReplacedFiles<'_>) -> Result<DescriptorChanges> {
    let mut changed = DescriptorChanges::default();
    for component in components {
        for entry in &component.manifest.entries {
            let ComponentEntry::ComponentFile { relative_path, source, .. } = entry else {
                continue;
            };
            let Some(replacement) = replaced.get(relative_path.as_str()).filter(|_| relative_path.ends_with(".jar")) else {
                continue;
            };
            let Some(bindings) = &component.source_bindings else {
                bail!(
                    "The component {} has no source bindings, so the replaced jar {relative_path} has no original",
                    component.manifest.kind
                );
            };
            let (original, _) = bindings.resolve(source)?;
            let (plugin, modules) =
                jar_changes(&original, replacement.source).with_context(|| format!("the replacement of {relative_path}"))?;
            if let Some(plugin) = plugin {
                let Some(directory) = relative_path
                    .strip_prefix("plugins/")
                    .and_then(|path| path.split_once('/'))
                    .map(|(directory, _)| directory)
                else {
                    bail!("the replacement of {relative_path} changes {PLUGIN_DESCRIPTOR}, and the jar is in no plugin directory");
                };
                if changed.plugins.insert(directory.to_owned(), plugin).is_some() {
                    bail!("Two replaced jars hold {PLUGIN_DESCRIPTOR} of the plugin directory {directory}");
                }
            }
            for (module, descriptor) in modules {
                if changed.modules.insert(module.clone(), descriptor).is_some() {
                    bail!("Two replaced jars hold the descriptor of the content module {module}");
                }
            }
        }
    }
    Ok(changed)
}

/// The plugin descriptor and the content-module descriptors at the root of `original` that `replacement` changes.
fn jar_changes(original: &Path, replacement: &Path) -> Result<(Option<ChangedDescriptor>, BTreeMap<String, ChangedDescriptor>)> {
    let before = descriptors(original)?;
    let after = descriptors(replacement)?;
    let plugin = match (before.get(PLUGIN_DESCRIPTOR), after.get(PLUGIN_DESCRIPTOR)) {
        (Some(original), Some(replacement)) if original != replacement => Some(ChangedDescriptor {
            original: original.clone(),
            replacement: replacement.clone(),
        }),
        (original, replacement) if original.is_some() != replacement.is_some() => {
            bail!("{PLUGIN_DESCRIPTOR} is only in one of the replaced jar and its replacement");
        }
        _ => None,
    };
    let mut changed = BTreeMap::new();
    for (name, replacement_text) in after {
        let Some(module) = name.strip_suffix(".xml").filter(|_| !name.contains('/')) else {
            continue;
        };
        let Some(original_text) = before.get(&name) else {
            bail!("{name} is only in the replacement");
        };
        if *original_text != replacement_text {
            changed.insert(
                module.to_owned(),
                ChangedDescriptor {
                    original: original_text.clone(),
                    replacement: replacement_text,
                },
            );
        }
    }
    Ok((plugin, changed))
}

/// The descriptors of a jar: the XML entries at the root, and `META-INF/plugin.xml`.
fn descriptors(jar_file: &Path) -> Result<BTreeMap<String, String>> {
    let jar = Jar::open(jar_file).with_context(|| format!("cannot read {}", jar_file.display()))?;
    let mut result = BTreeMap::new();
    for entry in jar.entries() {
        let name = entry.name;
        if name == PLUGIN_DESCRIPTOR || (name.ends_with(".xml") && !name.contains('/')) {
            let data = jar.data(&entry).with_context(|| format!("{}!{name}", jar_file.display()))?;
            let Ok(text) = String::from_utf8(data.into_owned()) else {
                bail!("{}!{name} is not UTF-8 text", jar_file.display());
            };
            result.insert(name.to_owned(), text);
        }
    }
    Ok(result)
}

/// The prefix with the changed descriptors: the format version, the size and the product descriptor.
pub(crate) fn reembed_prefix(data: &[u8], changed: &BTreeMap<String, ChangedDescriptor>) -> Result<Vec<u8>> {
    let mut reader = Reader { data, offset: 0 };
    let version = reader.bytes(1)?[0];
    if version != PLUGIN_CLASSPATH_FORMAT_VERSION {
        bail!("the prefix has the format version {version}, not {PLUGIN_CLASSPATH_FORMAT_VERSION}");
    }
    let descriptor = reader.sized_text()?;
    reader.finish()?;
    let descriptor = reembed(descriptor, changed).context("the product descriptor of the prefix")?;
    let mut result = vec![PLUGIN_CLASSPATH_FORMAT_VERSION];
    append_sized(&mut result, &descriptor)?;
    Ok(result)
}

/// The records of a part with the changed descriptors (`writePluginClassPathEntryData`): the jar count, the plugin
/// directory, the sized descriptor and the jar names of each record. The record of a plugin directory with a changed
/// plugin descriptor takes the round trip of the new descriptor first.
pub(crate) fn reembed_part(data: &[u8], changed: &DescriptorChanges) -> Result<Vec<u8>> {
    let mut reader = Reader { data, offset: 0 };
    let mut result = Vec::with_capacity(data.len());
    while !reader.is_empty() {
        let count = reader.u16()?;
        let directory = reader.java_utf()?;
        let mut descriptor = reader.sized_text()?.to_owned();
        if let Some(plugin) = changed.plugins.get(directory) {
            let expected = round_trip(&plugin.original).with_context(|| format!("the replaced {PLUGIN_DESCRIPTOR} of {directory}"))?;
            if descriptor != expected {
                bail!(
                    "the record of the plugin {directory} is not the round trip of the replaced {PLUGIN_DESCRIPTOR}, so the \
                     new descriptor cannot take its place"
                );
            }
            descriptor = round_trip(&plugin.replacement).with_context(|| format!("the new {PLUGIN_DESCRIPTOR} of {directory}"))?;
        }
        let descriptor = reembed(&descriptor, &changed.modules).with_context(|| format!("the record of the plugin {directory}"))?;
        result.extend_from_slice(&count.to_be_bytes());
        append_java_utf(&mut result, directory)?;
        append_sized(&mut result, &descriptor)?;
        for _ in 0..count {
            append_java_utf(&mut result, reader.java_utf()?)?;
        }
    }
    Ok(result)
}

/// Replaces the embedded body of each changed module of `descriptor`. A module without a body stays as it is.
pub(crate) fn reembed(descriptor: &str, changed: &BTreeMap<String, ChangedDescriptor>) -> Result<String> {
    let mut result = descriptor.to_owned();
    for (module, change) in changed {
        let Some((start, end)) = body_range(&result, module)? else {
            continue;
        };
        let expected = round_trip(&change.original).with_context(|| format!("the replaced descriptor of {module}"))?;
        if result[start..end] != expected {
            bail!(
                "the embedded body of {module} is not the round trip of the replaced {module}.xml, so the new descriptor \
                 cannot take its place"
            );
        }
        let replacement = round_trip(&change.replacement).with_context(|| format!("the new descriptor of {module}"))?;
        result.replace_range(start..end, &replacement);
    }
    Ok(result)
}

/// The byte range of the CDATA body of the `<module name="<module>">` element of `descriptor`, or `None` when the element
/// has no body. An element that closes itself refers to the module, such as a dependency, and has no body.
fn body_range(descriptor: &str, module: &str) -> Result<Option<(usize, usize)>> {
    let open = format!("<module name=\"{module}\"");
    let mut found = None;
    let mut from = 0;
    while let Some(position) = descriptor[from..].find(&open) {
        from += position + open.len();
        let Some(tag_length) = descriptor[from..].find('>') else {
            bail!("the element of {module} has no end");
        };
        let after_tag = from + tag_length + 1;
        if descriptor[..after_tag].ends_with("/>") || !descriptor[after_tag..].starts_with(CDATA_START) {
            continue;
        }
        let body_start = after_tag + CDATA_START.len();
        let Some(body_length) = descriptor[body_start..].find(CDATA_END) else {
            bail!("the body of {module} has no end");
        };
        if found.is_some() {
            bail!("the descriptor embeds {module} twice");
        }
        found = Some((body_start, body_start + body_length));
    }
    Ok(found)
}

fn round_trip(text: &str) -> Result<String> {
    Ok(descriptorxml::write(&descriptorxml::read(text)?))
}

struct Reader<'a> {
    data: &'a [u8],
    offset: usize,
}

impl<'a> Reader<'a> {
    const fn is_empty(&self) -> bool {
        self.offset == self.data.len()
    }

    fn bytes(&mut self, length: usize) -> Result<&'a [u8]> {
        let Some(slice) = self.data.get(self.offset..self.offset + length) else {
            bail!("the data ends at byte {} inside a field of {length} bytes", self.data.len());
        };
        self.offset += length;
        Ok(slice)
    }

    fn u16(&mut self) -> Result<u16> {
        let bytes = self.bytes(2)?;
        Ok(u16::from_be_bytes([bytes[0], bytes[1]]))
    }

    fn text(&mut self, length: usize) -> Result<&'a str> {
        let offset = self.offset;
        std::str::from_utf8(self.bytes(length)?).with_context(|| format!("the text at byte {offset} is not UTF-8"))
    }

    /// Java `readUTF` of an ASCII name: a big-endian `u16` length and the text.
    fn java_utf(&mut self) -> Result<&'a str> {
        let length = self.u16()?;
        self.text(usize::from(length))
    }

    /// A big-endian `u32` length and the text.
    fn sized_text(&mut self) -> Result<&'a str> {
        let bytes = self.bytes(4)?;
        let length = u32::from_be_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
        self.text(usize::try_from(length).context("the size does not fit the host")?)
    }

    fn finish(&self) -> Result<()> {
        if !self.is_empty() {
            bail!("{} bytes follow the descriptor", self.data.len() - self.offset);
        }
        Ok(())
    }
}

fn append_java_utf(data: &mut Vec<u8>, value: &str) -> Result<()> {
    let length = u16::try_from(value.len()).with_context(|| format!("the name {value:?} is too long"))?;
    data.extend_from_slice(&length.to_be_bytes());
    data.extend_from_slice(value.as_bytes());
    Ok(())
}

fn append_sized(data: &mut Vec<u8>, value: &str) -> Result<()> {
    let length = u32::try_from(value.len()).context("the descriptor does not fit a 32-bit size")?;
    data.extend_from_slice(&length.to_be_bytes());
    data.extend_from_slice(value.as_bytes());
    Ok(())
}

#[cfg(test)]
mod tests;
