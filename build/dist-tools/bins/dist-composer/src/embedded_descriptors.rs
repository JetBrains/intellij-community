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
//! same rule.
//!
//! An installer also changes `META-INF/plugin.xml` of each bundled plugin: it stamps the version and the range, and ZKM
//! renames the classes of a plugin that it scrambles. The record of the plugin directory embeds the round trip of that
//! descriptor, so the record takes the round trip of the new one. A plugin whose jar does not embed each content
//! module has bodies only in its record, and such a record takes only the stamp. Any other record or change fails, and so does a change
//! of `META-INF/plugin.xml` outside a plugin directory and a descriptor that only the replacement has.

use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use appinfo::descriptorxml::{self, Element, Node};
use appinfo::plugin_stamps::VersionStamp;
use component::manifest::ComponentEntry;
use component::plugin_classpath::{FORMAT_VERSION, Reader};
use jarpack::Jar;

use crate::compose::{DevBuildComponent, ReplacedFiles};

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
    let mut reader = Reader::new(data);
    let descriptor = reader.prefix()?;
    reader.finish()?;
    let descriptor = reembed(descriptor, changed).context("the product descriptor of the prefix")?;
    let mut result = vec![FORMAT_VERSION];
    append_sized(&mut result, &descriptor)?;
    Ok(result)
}

/// The records of a part with the changed descriptors (`writePluginClassPathEntryData`): the jar count, the plugin
/// directory, the sized descriptor and the jar names of each record. The record of a plugin directory with a changed
/// plugin descriptor takes the round trip of the new descriptor first.
pub(crate) fn reembed_part(data: &[u8], changed: &DescriptorChanges) -> Result<Vec<u8>> {
    let mut reader = Reader::new(data);
    let mut result = Vec::with_capacity(data.len());
    while !reader.is_empty() {
        let record = reader.record()?;
        let directory = record.plugin_directory;
        let mut descriptor = record.descriptor.to_owned();
        if let Some(plugin) = changed.plugins.get(directory) {
            descriptor = replace_plugin_descriptor(&descriptor, plugin).with_context(|| format!("the record of the plugin {directory}"))?;
        }
        let descriptor = reembed(&descriptor, &changed.modules).with_context(|| format!("the record of the plugin {directory}"))?;
        // The jars keep their order and their number, which the collector checked.
        result.extend_from_slice(&u16::try_from(record.jars.len())?.to_be_bytes());
        append_java_utf(&mut result, directory)?;
        append_sized(&mut result, &descriptor)?;
        for jar in record.jars {
            append_java_utf(&mut result, jar)?;
        }
    }
    Ok(result)
}

/// The record descriptor `record` with the change `plugin` of the plugin descriptor.
///
/// The record of a plugin can embed content modules that its jar does not embed. The record then keeps the bodies, and only
/// the version and the range of the plugin can change.
fn replace_plugin_descriptor(record: &str, plugin: &ChangedDescriptor) -> Result<String> {
    let original = round_trip(&plugin.original).with_context(|| format!("the replaced {PLUGIN_DESCRIPTOR}"))?;
    let replacement = round_trip(&plugin.replacement).with_context(|| format!("the new {PLUGIN_DESCRIPTOR}"))?;
    if record == original {
        return Ok(replacement);
    }
    let mut root = descriptorxml::read_written(record)?;
    let mut stamped = descriptorxml::read(&plugin.original)?;
    if round_trip(&descriptorxml::write(&without_bodies_of_record_only(&root, &stamped)))? != original {
        bail!("the record is not the round trip of the replaced {PLUGIN_DESCRIPTOR}, so the new descriptor cannot take its place");
    }
    let stamp = VersionStamp::read(&descriptorxml::read(&plugin.replacement)?);
    if let Some(stamp) = &stamp {
        stamp.write(&mut stamped);
        stamp.write(&mut root);
    }
    if stamp.is_none() || descriptorxml::write(&stamped) != replacement {
        bail!(
            "the jar does not embed each content module, and the new {PLUGIN_DESCRIPTOR} changes more than the version and the range, so \
             the record cannot take the change"
        );
    }
    Ok(descriptorxml::write(&root))
}

/// The record descriptor `record` without the bodies that the jar descriptor `jar` does not have.
///
/// The jar of such a plugin still embeds the body of a content module that the mode of the product refuses, so that body
/// stays.
fn without_bodies_of_record_only(record: &Element, jar: &Element) -> Element {
    let bodiless: BTreeSet<&str> = jar
        .children
        .iter()
        .filter_map(Node::as_element)
        .filter(|child| child.name == "content")
        .flat_map(|content| content.children.iter().filter_map(Node::as_element))
        .filter(|module| module.children.is_empty())
        .filter_map(|module| module.attribute("name"))
        .collect();
    let mut record = record.clone();
    for content in record.children.iter_mut().filter_map(Node::as_element_mut) {
        if content.name == "content" {
            for module in content.children.iter_mut().filter_map(Node::as_element_mut) {
                if module.attribute("name").is_some_and(|name| bodiless.contains(name)) {
                    module.children.retain(|child| !matches!(child, Node::CData(_)));
                }
            }
        }
    }
    record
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
