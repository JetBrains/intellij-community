// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `license/third-party-libraries.html` of an installer product, rendered from `license/third-party-libraries.json`.
//!
//! The plan generator writes the JSON with `LibraryLicensesListGenerator.generateJson`, so the JSON goes to the
//! distribution as it is. The HTML is `LibraryLicensesListGenerator.generateHtml` over the same entries, byte for byte.

use anyhow::{Context, bail};
use serde_json::Value;

/// The style block of `generateHtml`, after `trimIndent`.
const HTML_HEADER: &str = "<style>\ntable {\n  width: 560px;\n}\n\nth {\n  border:0pt;\n  text - align: left;\n}\n\ntd {\n  \
padding - bottom: 11px;\n}\n\n  .firstColumn {\n    width: 410px;\n    padding - left: 16px;\n    padding - right: 50px;\n  \
}\n\n  .secondColumn {\n    width: 150px;\n    padding - right: 28px;\n  }\n\n  .name {\n    color: #4a78c2;\n    \
margin - right: 5px;\n  }\n\n  .version {\n    color: #888888;\n    line - height: 1.5em;\n    white - space: nowrap;\n  \
}\n\n  .licence {\n    color: #779dbd;\n  }\n</style >";

/// One entry of the JSON: the fields that `generateJson` writes, where `url`, `version` and `licenseUrl` can be `null`.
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
        _ => bail!("entry {index} of the table has no string or null `{name}`"),
    }
}

fn required<'a>(entry: &'a Value, name: &str, index: usize) -> anyhow::Result<&'a str> {
    field(entry, name, index)?.with_context(|| format!("entry {index} of the table has a null `{name}`"))
}

fn parse_libraries(table: &Value) -> anyhow::Result<Vec<Library<'_>>> {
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
                version: field(entry, "version", index)?,
                license: required(entry, "license", index)?,
                license_url: field(entry, "licenseUrl", index)?,
            })
        })
        .collect()
}

/// Renders the HTML of `generateHtml` from the text of the JSON. The JSON keeps the order of `generateLicenses`.
pub(crate) fn render_html(json: &str) -> anyhow::Result<String> {
    let table: Value = serde_json::from_str(json).context("the table of the third-party libraries is not JSON")?;
    let mut out = String::from(HTML_HEADER);
    out.push_str("\n<table>");
    out.push_str("\n<tr><th class=\"firstColumn\">Software</th><th class=\"secondColumn\">License</th></tr>");
    for library in parse_libraries(&table)? {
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
    Ok(out)
}

#[cfg(test)]
mod tests;
