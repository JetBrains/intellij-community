// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::PathBuf;

use serde_json::Value;

use testkit::{read_text, testdata};

use super::render;

/// The golden pair is a cut of `license/third-party-libraries.{json,html}` of the JetBrains Focus installer of build
/// 271.4375: its first two entries, an entry with null fields, and the last entry. `library-metadata.json` holds the same
/// entries as `library_metadata` writes them, and a library of JetBrains, which the files leave out.
#[test]
fn the_files_are_the_files_of_the_build_scripts() {
    let licenses = render(&read_text(testdata("third-party-libraries/library-metadata.json")), &[]).unwrap();
    assert_eq!(licenses.json, read_text(testdata("third-party-libraries/table.json")));
    assert_eq!(licenses.html, read_text(testdata("third-party-libraries/table.html")));
}

#[test]
fn a_product_without_licenses_has_an_empty_list() {
    assert_eq!(render(r#"{"licenses": []}"#, &[]).unwrap().json, "[ ]");
}

#[test]
fn wrong_metadata_fails() {
    for (json, message) in [
        ("{}", "the library metadata has no array `licenses`"),
        (r#"{"licenses": {}}"#, "the library metadata has no array `licenses`"),
        (
            r#"{"licenses": [{"name": "a", "url": null, "version": null, "license": 1, "licenseUrl": null}]}"#,
            "entry 0 has no string or null `license`",
        ),
        (
            r#"{"licenses": [{"name": "a", "license": "x"}]}"#,
            "entry 0 has no string or null `url`",
        ),
        (r#"{"licenses": [{"name": null, "license": "x"}]}"#, "entry 0 has a null `name`"),
        (
            r#"{"licenses": [{"name": "a\u0001", "url": null, "version": null, "license": "x", "licenseUrl": null}]}"#,
            "the library `a\u{1}`: the value \"a\\u{1}\" holds a control character",
        ),
        ("[", "the library metadata is not JSON: EOF while parsing a list at line 1 column 1"),
    ] {
        let error = render(json, &[]).err().unwrap();
        assert_eq!(format!("{error:#}"), message, "{json}");
    }
}

/// The license entries of a prepared source join the libraries in name order, after a library of the metadata with the
/// same name. An entry with the `JetBrains` license and a second equal entry are left out.
#[test]
fn the_license_entries_of_a_prepared_source_join_the_libraries() {
    let metadata = r#"{"licenses": [{"name": "b", "url": null, "version": "1", "license": "MIT", "licenseUrl": null},
                    {"name": "d", "url": "https://d", "version": "1", "license": "MIT", "licenseUrl": null}]}"#;
    let entry = |name: &str, version: &str, license: &str| {
        format!(
            r#"{{"name": "{name}", "version": "{version}", "url": "https://{name}", "attachedTo": "intellij.jupyter.plugin", "license": "{license}", "licenseUrl": "https://{name}/LICENSE", "spdxIdentifier": null}}"#
        )
    };
    let first = format!(
        "[{}, {}, {}]\n",
        entry("d", "2", "MIT"),
        entry("a", "1", "MIT"),
        entry("own", "1", "JetBrains")
    );
    let second = format!("[{}, {}]\n", entry("a", "1", "MIT"), entry("c", "1", "Apache 2.0"));
    let licenses = render(
        metadata,
        &[(PathBuf::from("first.json"), first), (PathBuf::from("second.json"), second)],
    )
    .unwrap();
    let rows: Vec<(String, String)> = serde_json::from_str::<Value>(&licenses.json)
        .unwrap()
        .as_array()
        .unwrap()
        .iter()
        .map(|entry| {
            (
                entry["name"].as_str().unwrap().to_owned(),
                entry["version"].as_str().unwrap().to_owned(),
            )
        })
        .collect();
    let expected = [("a", "1"), ("b", "1"), ("c", "1"), ("d", "1"), ("d", "2")];
    assert_eq!(rows, expected.map(|(name, version)| (name.to_owned(), version.to_owned())));
    assert!(
        licenses
            .html
            .contains(r#"<a id="c_1_license_url" class="licence" href="https://c/LICENSE">Apache 2.0</a>"#)
    );
}

#[test]
fn wrong_license_entries_fail() {
    for (json, message) in [
        ("{}", "the license entries of entries.json are not an array"),
        (
            r#"[{"name": "a", "url": null, "version": "1", "license": "MIT", "licenseUrl": null}]"#,
            "entries.json: entry 0 has a null `licenseUrl`",
        ),
        (
            "[",
            "the license entries of entries.json are not JSON: EOF while parsing a list at line 1 column 1",
        ),
    ] {
        let error = render(r#"{"licenses": []}"#, &[(PathBuf::from("entries.json"), json.to_owned())])
            .err()
            .unwrap();
        assert_eq!(format!("{error:#}"), message, "{json}");
    }
}
