// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `license/third-party-libraries.json` and `license/third-party-libraries.html` of an installer product, rendered from
//! the library metadata of the product.
//!
//! The rule `library_metadata` writes the metadata. Its `licenses` list holds each license entry of the product, with the
//! version that the Maven coordinates give. The JSON is then `generateJson` of `LibraryLicensesListGenerator` and the HTML is
//! `generateHtml` over the same entries, byte for byte.
//!
//! The build scripts also add the license entries of a prepared layout asset source to `allLibraryLicenses`, such as
//! the npm packages of the Jupyter frontend. No library target has them, so the tool adds them to the entries of the
//! metadata.

use std::collections::HashSet;
use std::path::{Path, PathBuf};

use anyhow::{Context, bail};
use serde_json::Value;

/// The style block of `generateHtml`, after `trimIndent`.
const HTML_HEADER: &str = "<style>\ntable {\n  width: 560px;\n}\n\nth {\n  border:0pt;\n  text - align: left;\n}\n\ntd {\n  \
padding - bottom: 11px;\n}\n\n  .firstColumn {\n    width: 410px;\n    padding - left: 16px;\n    padding - right: 50px;\n  \
}\n\n  .secondColumn {\n    width: 150px;\n    padding - right: 28px;\n  }\n\n  .name {\n    color: #4a78c2;\n    \
margin - right: 5px;\n  }\n\n  .version {\n    color: #888888;\n    line - height: 1.5em;\n    white - space: nowrap;\n  \
}\n\n  .licence {\n    color: #779dbd;\n  }\n</style >";

/// One entry of the license files: the fields that `generateJson` writes, where `url`, `version` and `licenseUrl` can be `null`.
struct Library<'a> {
    name: &'a str,
    url: Option<&'a str>,
    version: Option<&'a str>,
    license: &'a str,
    license_url: Option<&'a str>,
}

fn field<'a>(entry: &'a Value, name: &str, index: usize) -> anyhow::Result<Option<&'a str>> {
    match entry.get(name) {
        Some(Value::String(value)) => Ok(Some(value)),
        Some(Value::Null) => Ok(None),
        _ => bail!("entry {index} has no string or null `{name}`"),
    }
}

fn required<'a>(entry: &'a Value, name: &str, index: usize) -> anyhow::Result<&'a str> {
    field(entry, name, index)?.with_context(|| format!("entry {index} has a null `{name}`"))
}

/// The five fields of the license files from an entry of the metadata or of a prepared source.
fn parse_library(entry: &Value, index: usize) -> anyhow::Result<Library<'_>> {
    Ok(Library {
        name: required(entry, "name", index)?,
        url: field(entry, "url", index)?,
        version: field(entry, "version", index)?,
        license: required(entry, "license", index)?,
        license_url: field(entry, "licenseUrl", index)?,
    })
}

/// The entries of the `licenses` list of the metadata, without the libraries of JetBrains.
fn parse_metadata(metadata: &Value) -> anyhow::Result<Vec<Library<'_>>> {
    let Some(entries) = metadata.get("licenses").and_then(Value::as_array) else {
        bail!("the library metadata has no array `licenses`");
    };
    let mut libraries = Vec::new();
    for (index, entry) in entries.iter().enumerate() {
        let library = parse_library(entry, index)?;
        if library.license != JETBRAINS_OWN {
            libraries.push(library);
        }
    }
    Ok(libraries)
}

/// The two license files of an installer product.
pub(crate) struct Licenses {
    /// `license/third-party-libraries.json`.
    pub(crate) json: String,
    /// `license/third-party-libraries.html`.
    pub(crate) html: String,
}

/// One license entry of a prepared source: the library and the two fields that the license files do not have.
/// Every field takes part in the identity of an entry, as in the `LibraryLicense` set of `generateLicenses`.
struct LicenseEntry<'a> {
    library: Library<'a>,
    attached_to: Option<&'a str>,
    spdx_identifier: Option<&'a str>,
}

/// The license entries of a prepared source, as the preparation writes the fields of each `LibraryLicense`.
fn parse_entries<'a>(file: &Path, entries: &'a Value) -> anyhow::Result<Vec<LicenseEntry<'a>>> {
    let Some(entries) = entries.as_array() else {
        bail!("the license entries of {} are not an array", file.display());
    };
    entries
        .iter()
        .enumerate()
        .map(|(index, entry)| {
            // `getLibraryLicenseUrl` falls back to a URL of a predefined license, which the tool does not know.
            required(entry, "licenseUrl", index)?;
            Ok(LicenseEntry {
                library: parse_library(entry, index)?,
                attached_to: field(entry, "attachedTo", index)?,
                spdx_identifier: field(entry, "spdxIdentifier", index)?,
            })
        })
        .collect::<anyhow::Result<Vec<_>>>()
        .with_context(|| file.display().to_string())
}

/// Adds the license entries of the prepared sources to the libraries of the metadata, as `generateLicenses` adds them.
///
/// An entry with the `JetBrains` license is left out. Equal entries are one entry. The libraries are then sorted by name
/// in the order of `String.compareTo`. Libraries with one name keep the order of the metadata, then of the entries.
fn add_entries<'a>(libraries: &mut Vec<Library<'a>>, entries: Vec<LicenseEntry<'a>>) {
    let mut seen = HashSet::new();
    for LicenseEntry {
        library,
        attached_to,
        spdx_identifier,
    } in entries
    {
        let identity = (
            library.name,
            library.url,
            library.version,
            library.license,
            library.license_url,
            attached_to,
            spdx_identifier,
        );
        if library.license != JETBRAINS_OWN && seen.insert(identity) {
            libraries.push(library);
        }
    }
    libraries.sort_by(|a, b| a.name.encode_utf16().cmp(b.name.encode_utf16()));
}

/// `LibraryLicense.JETBRAINS_OWN`: the license of a library of JetBrains, which the license files leave out.
const JETBRAINS_OWN: &str = "JetBrains";

/// Renders the two license files from the text of the library metadata, and the path and the text of each file of license
/// entries.
pub(crate) fn render(metadata: &str, license_entries: &[(PathBuf, String)]) -> anyhow::Result<Licenses> {
    let metadata: Value = serde_json::from_str(metadata).context("the library metadata is not JSON")?;
    let mut libraries = parse_metadata(&metadata)?;
    let entry_files = license_entries
        .iter()
        .map(|(file, text)| {
            serde_json::from_str::<Value>(text)
                .with_context(|| format!("the license entries of {} are not JSON", file.display()))
                .map(|value| (file, value))
        })
        .collect::<anyhow::Result<Vec<_>>>()?;
    let mut entries = Vec::new();
    for (file, value) in &entry_files {
        entries.extend(parse_entries(file, value)?);
    }
    add_entries(&mut libraries, entries);
    Ok(Licenses {
        json: render_json(&libraries)?,
        html: render_html(&libraries),
    })
}

/// Writes the JSON as the `DefaultPrettyPrinter` of `generateJson` does: `[ {`, the fields at an indent of two spaces,
/// `}, {` between two entries and `} ]` at the end.
fn render_json(libraries: &[Library<'_>]) -> anyhow::Result<String> {
    if libraries.is_empty() {
        return Ok("[ ]".to_owned());
    }
    let mut out = String::from("[ ");
    for (index, library) in libraries.iter().enumerate() {
        if index > 0 {
            out.push_str(", ");
        }
        out.push('{');
        let fields = [
            ("name", Some(library.name)),
            ("url", library.url),
            ("version", library.version),
            ("license", Some(library.license)),
            ("licenseUrl", library.license_url),
        ];
        for (position, (key, value)) in fields.into_iter().enumerate() {
            out.push_str(if position == 0 { "\n  \"" } else { ",\n  \"" });
            out.push_str(key);
            out.push_str("\" : ");
            match value {
                Some(value) => push_json_string(&mut out, value).with_context(|| format!("the library `{}`", library.name))?,
                None => out.push_str("null"),
            }
        }
        out.push_str("\n}");
    }
    out.push_str(" ]");
    Ok(out)
}

/// Writes `value` as a JSON string with the escapes of the Jackson writer of `generateJson` for `"` and `\`. The entries
/// hold no control character, so the function refuses one.
fn push_json_string(out: &mut String, value: &str) -> anyhow::Result<()> {
    out.push('"');
    for character in value.chars() {
        match character {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            character if character < ' ' => bail!("the value {value:?} holds a control character"),
            character => out.push(character),
        }
    }
    out.push('"');
    Ok(())
}

/// Renders the HTML of `generateHtml`. The entries keep the order of `generateLicenses`.
fn render_html(libraries: &[Library<'_>]) -> String {
    let mut out = String::from(HTML_HEADER);
    out.push_str("\n<table>");
    out.push_str("\n<tr><th class=\"firstColumn\">Software</th><th class=\"secondColumn\">License</th></tr>");
    for library in libraries {
        let version = library.version.unwrap_or("");
        // The id works around IDEA-188262.
        let key = format!("{}_{version}", library.name).replace(' ', "_");
        let name = match library.url {
            None => format!("<span class=\"name\">{}</span>", library.name),
            Some(url) => format!("<a id=\"{key}_lib_url\" class=\"name\" href=\"{url}\">{}</a>", library.name),
        };
        let license = match library.license_url {
            Some(url) => format!(
                "<a id=\"{key}_license_url\" class=\"licence\" href=\"{url}\">{}</a>",
                library.license
            ),
            None => format!("<span class=\"licence\">{}</span>", library.license),
        };
        out.push_str(&format!(
            "\n<tr valign=\"top\">\n  <td class=\"firstColumn\">{name} <span class=\"version\">{version}</span></td>\n  <td class=\"secondColumn\">{license}</td>\n</tr>"
        ));
    }
    out.push_str("\n</table>");
    out
}

#[cfg(test)]
mod tests;
