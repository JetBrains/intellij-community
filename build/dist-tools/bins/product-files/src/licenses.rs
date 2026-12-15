// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `license/third-party-libraries.json` and `license/third-party-libraries.html` of an installer product, rendered from
//! the table of the plan generator.
//!
//! The plan generator writes the table with `LibraryLicensesListGenerator.writeJson`. An entry whose version a
//! repository library gives states the name of the library in `library` in place of `version`. An `.iml` file or a
//! project library file of `.idea/libraries` declares the library. The tool reads the version from it, as
//! `generateLicenses` reads it from the JPS model. So a library update changes no table. The JSON is then `generateJson` and the HTML is `generateHtml` over the same entries, byte for
//! byte.
//!
//! The build scripts also add the license entries of a prepared layout asset source to `allLibraryLicenses`, such as
//! the npm packages of the Jupyter frontend. The plan generator cannot know them, so the tool adds them to the table.
//!
//! The plan generator writes each entry of the tables of all installer products once, in a catalog. The table of a
//! product is the list of the keys of its entries, see [`resolve`].

use std::collections::hash_map::Entry;
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};

use anyhow::{Context, bail};
use appinfo::descriptorxml::{self, Element, Node};
use serde_json::Value;

/// The style block of `generateHtml`, after `trimIndent`.
const HTML_HEADER: &str = "<style>\ntable {\n  width: 560px;\n}\n\nth {\n  border:0pt;\n  text - align: left;\n}\n\ntd {\n  \
padding - bottom: 11px;\n}\n\n  .firstColumn {\n    width: 410px;\n    padding - left: 16px;\n    padding - right: 50px;\n  \
}\n\n  .secondColumn {\n    width: 150px;\n    padding - right: 28px;\n  }\n\n  .name {\n    color: #4a78c2;\n    \
margin - right: 5px;\n  }\n\n  .version {\n    color: #888888;\n    line - height: 1.5em;\n    white - space: nowrap;\n  \
}\n\n  .licence {\n    color: #779dbd;\n  }\n</style >";

/// One entry of the table: the fields that `generateJson` writes, where `url`, `version` and `licenseUrl` can be `null`.
struct Library<'a> {
    name: &'a str,
    url: Option<&'a str>,
    version: Option<&'a str>,
    license: &'a str,
    license_url: Option<&'a str>,
}

/// The version of a repository library and the file that declares it.
struct Declared {
    version: String,
    file: PathBuf,
}

fn field<'a>(entry: &'a Value, name: &str, index: usize) -> anyhow::Result<Option<&'a str>> {
    match entry.get(name) {
        Some(Value::String(value)) => Ok(Some(value)),
        Some(Value::Null) => Ok(None),
        _ => bail!("entry {index} of the table has no string or null `{name}`"),
    }
}

fn required<'a>(entry: &'a Value, name: &str, index: usize) -> anyhow::Result<&'a str> {
    field(entry, name, index)?.with_context(|| format!("entry {index} of the table has a null `{name}`"))
}

/// The version of the entry: its `version`, or the version of the library that its `library` names.
fn version<'a>(entry: &'a Value, index: usize, declared: &'a HashMap<String, Declared>) -> anyhow::Result<Option<&'a str>> {
    match (entry.get("version"), entry.get("library")) {
        (Some(_), None) => field(entry, "version", index),
        (None, Some(Value::String(library))) => match declared.get(library) {
            Some(declared) => Ok(Some(&declared.version)),
            None => bail!("entry {index} of the table names the library `{library}`, and no library declaration declares it"),
        },
        (None, Some(_)) => bail!("entry {index} of the table has no string `library`"),
        _ => bail!("entry {index} of the table must state one of `version` and `library`"),
    }
}

fn parse_libraries<'a>(table: &'a Value, declared: &'a HashMap<String, Declared>) -> anyhow::Result<Vec<Library<'a>>> {
    let Some(entries) = table.as_array() else {
        bail!("the table of the third-party libraries is not an array");
    };
    entries
        .iter()
        .enumerate()
        .map(|(index, entry)| {
            Ok(Library {
                name: required(entry, "name", index)?,
                url: field(entry, "url", index)?,
                version: version(entry, index, declared)?,
                license: required(entry, "license", index)?,
                license_url: field(entry, "licenseUrl", index)?,
            })
        })
        .collect()
}

/// The repository libraries that the text of a declaration declares, with the version of each `maven-id`, as
/// `JpsMavenRepositoryLibraryDescriptor` reads them. In an `.iml` file, they are the `<library type="repository">` of
/// each `module-library` order entry. In a project library file, the root `libraryTable` holds the library.
fn read_declaration(text: &str) -> anyhow::Result<Vec<(String, String)>> {
    let root = descriptorxml::read(text)?;
    let library_parents: Vec<&Element> = match root.name.as_str() {
        "module" => children(&root, "component")
            .flat_map(|component| children(component, "orderEntry"))
            .filter(|entry| entry.attribute("type") == Some("module-library"))
            .collect(),
        "component" if root.attribute("name") == Some("libraryTable") => vec![&root],
        name => bail!("the root element <{name}> is neither a module nor a library table"),
    };
    let mut libraries = Vec::new();
    for parent in library_parents {
        for library in children(parent, "library").filter(|library| library.attribute("type") == Some("repository")) {
            let (Some(name), Some(maven_id)) = (
                library.attribute("name"),
                library.child("properties").and_then(|it| it.attribute("maven-id")),
            ) else {
                continue;
            };
            // `JpsMavenRepositoryLibraryDescriptor` splits the id at `:`, and the third part is the version.
            match maven_id.split(':').nth(2) {
                Some(version) if !version.is_empty() => libraries.push((name.to_owned(), version.to_owned())),
                _ => bail!("the library `{name}` has the maven-id `{maven_id}` without a version"),
            }
        }
    }
    Ok(libraries)
}

fn children<'a>(element: &'a Element, name: &'a str) -> impl Iterator<Item = &'a Element> {
    element
        .children
        .iter()
        .filter_map(Node::as_element)
        .filter(move |child| child.name == name)
}

/// The version of each library that the declarations declare, by name. One name with two versions fails.
fn read_declarations(declarations: &[(PathBuf, String)]) -> anyhow::Result<HashMap<String, Declared>> {
    let mut declared = HashMap::<String, Declared>::new();
    for (file, text) in declarations {
        for (name, version) in read_declaration(text).with_context(|| file.display().to_string())? {
            match declared.entry(name) {
                Entry::Vacant(vacant) => {
                    vacant.insert(Declared {
                        version,
                        file: file.clone(),
                    });
                }
                Entry::Occupied(occupied) if occupied.get().version != version => bail!(
                    "the library `{}` has the version {} in {} and {version} in {}",
                    occupied.key(),
                    occupied.get().version,
                    occupied.get().file.display(),
                    file.display()
                ),
                Entry::Occupied(_) => {}
            }
        }
    }
    Ok(declared)
}

/// The two license files of an installer product.
pub(crate) struct Licenses {
    /// `license/third-party-libraries.json`.
    pub(crate) json: String,
    /// `license/third-party-libraries.html`.
    pub(crate) html: String,
}

/// One license entry of a prepared source: the library of the table and the two fields that the table does not write.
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
            Ok(LicenseEntry {
                library: Library {
                    name: required(entry, "name", index)?,
                    url: field(entry, "url", index)?,
                    version: field(entry, "version", index)?,
                    license: required(entry, "license", index)?,
                    // `getLibraryLicenseUrl` falls back to a URL of a predefined license, which the tool does not know.
                    license_url: Some(required(entry, "licenseUrl", index)?),
                },
                attached_to: field(entry, "attachedTo", index)?,
                spdx_identifier: field(entry, "spdxIdentifier", index)?,
            })
        })
        .collect::<anyhow::Result<Vec<_>>>()
        .with_context(|| file.display().to_string())
}

/// Adds the license entries of the prepared sources to the libraries of the table, as `generateLicenses` adds them.
///
/// An entry with the `JetBrains` license is left out. Equal entries are one entry. The libraries are then sorted by name
/// in the order of `String.compareTo`. Libraries with one name keep the order of the table, then of the entries, while
/// `generateLicenses` gives them the order of a hash set.
fn add_entries<'a>(libraries: &mut Vec<Library<'a>>, entries: Vec<LicenseEntry<'a>>) {
    if entries.is_empty() {
        return;
    }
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

/// `LibraryLicense.JETBRAINS_OWN`: the license of a library of JetBrains, which the table leaves out.
const JETBRAINS_OWN: &str = "JetBrains";

/// The table of a product: the entry of the catalog for each key of the product, in the order of the keys.
///
/// The catalog is a JSON object that holds each entry by its key. The keys are a JSON array of strings. A key that the
/// catalog does not have fails.
pub(crate) fn resolve(catalog: &str, keys: &str) -> anyhow::Result<Value> {
    let catalog: Value = serde_json::from_str(catalog).context("the catalog of the third-party libraries is not JSON")?;
    let Some(catalog) = catalog.as_object() else {
        bail!("the catalog of the third-party libraries is not an object");
    };
    let keys: Value = serde_json::from_str(keys).context("the table of the third-party libraries is not JSON")?;
    let Some(keys) = keys.as_array() else {
        bail!("the table of the third-party libraries is not an array");
    };
    keys.iter()
        .enumerate()
        .map(|(index, key)| {
            let Some(key) = key.as_str() else {
                bail!("key {index} of the table is not a string");
            };
            catalog
                .get(key)
                .cloned()
                .with_context(|| format!("the catalog of the third-party libraries has no entry `{key}`"))
        })
        .collect::<anyhow::Result<Vec<_>>>()
        .map(Value::Array)
}

/// Renders the two license files from the table, the path and the text of each library declaration, and the path and
/// the text of each file of license entries.
pub(crate) fn render_table(
    table: &Value,
    declarations: &[(PathBuf, String)],
    license_entries: &[(PathBuf, String)],
) -> anyhow::Result<Licenses> {
    let declared = read_declarations(declarations)?;
    let mut libraries = parse_libraries(table, &declared)?;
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
                Some(value) => push_json_string(&mut out, value).with_context(|| format!("entry {index} of the table"))?,
                None => out.push_str("null"),
            }
        }
        out.push_str("\n}");
    }
    out.push_str(" ]");
    Ok(out)
}

/// Writes `value` as a JSON string with the escapes of the Jackson writer of `generateJson` for `"` and `\`. The table
/// holds no control character, so the function refuses one.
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

/// Renders the HTML of `generateHtml`. The table keeps the order of `generateLicenses`.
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
