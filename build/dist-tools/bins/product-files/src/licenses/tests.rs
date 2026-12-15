// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::PathBuf;

use anyhow::Context;
use serde_json::Value;

use testkit::{read_text, testdata};

use super::{Licenses, render_table, resolve};

/// Renders the two license files from the text of the table, see [`render_table`].
fn render(table: &str, declarations: &[(PathBuf, String)], license_entries: &[(PathBuf, String)]) -> anyhow::Result<Licenses> {
    let table: Value = serde_json::from_str(table).context("the table of the third-party libraries is not JSON")?;
    render_table(&table, declarations, license_entries)
}

/// The declarations of the two libraries that `plan-table.json` names in place of a version.
fn declarations() -> Vec<(PathBuf, String)> {
    ["json-schema-validator.iml.xml", "zip-signer.iml.xml"]
        .into_iter()
        .map(|name| {
            let file = testdata(&format!("third-party-libraries/{name}"));
            let text = read_text(&file);
            (file, text)
        })
        .collect()
}

/// The golden pair is a cut of `license/third-party-libraries.{json,html}` of the JetBrains Light installer of build
/// 271.4375: its first two entries, an entry with null fields, and the last entry. `plan-table.json` is the same cut as
/// the plan generator writes it, with a library name in place of the first and the last version.
#[test]
fn the_files_are_the_files_of_the_build_scripts() {
    let licenses = render(&read_text(testdata("third-party-libraries/plan-table.json")), &declarations(), &[]).unwrap();
    assert_eq!(licenses.json, read_text(testdata("third-party-libraries/table.json")));
    assert_eq!(licenses.html, read_text(testdata("third-party-libraries/table.html")));
}

/// A table without a library name needs no declaration, and the JSON of the installer goes through unchanged.
#[test]
fn a_table_with_every_version_is_its_own_json() {
    let table = read_text(testdata("third-party-libraries/table.json"));
    let licenses = render(&table, &[], &[]).unwrap();
    assert_eq!(licenses.json, table);
    assert_eq!(render("[]", &[], &[]).unwrap().json, "[ ]");
}

#[test]
fn a_wrong_table_fails() {
    for (json, message) in [
        ("{}", "the table of the third-party libraries is not an array"),
        (
            r#"[{"name": "a", "url": null, "version": null, "license": 1, "licenseUrl": null}]"#,
            "entry 0 of the table has no string or null `license`",
        ),
        (
            r#"[{"name": "a", "license": "x"}]"#,
            "entry 0 of the table has no string or null `url`",
        ),
        (r#"[{"name": null, "license": "x"}]"#, "entry 0 of the table has a null `name`"),
        (
            r#"[{"name": "a", "url": null, "license": "x"}]"#,
            "entry 0 of the table must state one of `version` and `library`",
        ),
        (
            r#"[{"name": "a", "url": null, "version": "1", "library": "b", "license": "x"}]"#,
            "entry 0 of the table must state one of `version` and `library`",
        ),
        (
            r#"[{"name": "a", "url": null, "library": null, "license": "x"}]"#,
            "entry 0 of the table has no string `library`",
        ),
        (
            r#"[{"name": "a", "url": null, "library": "local-jar", "license": "x"}]"#,
            "entry 0 of the table names the library `local-jar`, and no library declaration declares it",
        ),
        (
            r#"[{"name": "a\u0001", "url": null, "version": null, "license": "x", "licenseUrl": null}]"#,
            "entry 0 of the table: the value \"a\\u{1}\" holds a control character",
        ),
        (
            "[",
            "the table of the third-party libraries is not JSON: EOF while parsing a list at line 1 column 1",
        ),
    ] {
        let error = render(json, &declarations(), &[]).err().unwrap();
        assert_eq!(format!("{error:#}"), message, "{json}");
    }
}

#[test]
fn a_wrong_declaration_fails() {
    let iml = |maven_id: &str| {
        format!(
            r#"<module><component name="NewModuleRootManager"><orderEntry type="module-library"><library name="zip-signer" type="repository"><properties maven-id="{maven_id}" /></library></orderEntry></component></module>"#
        )
    };
    let other = PathBuf::from("other.iml");
    let mut two_versions = declarations();
    two_versions.push((other.clone(), iml("org.jetbrains:marketplace-zip-signer:0.1.46")));
    let error = render("[]", &two_versions, &[]).err().unwrap();
    assert_eq!(
        format!("{error:#}"),
        format!(
            "the library `zip-signer` has the version 0.1.45 in {} and 0.1.46 in other.iml",
            testdata("third-party-libraries/zip-signer.iml.xml").display()
        )
    );
    // The same version in a second declaration is one answer.
    let mut same_version = declarations();
    same_version.push((other.clone(), iml("org.jetbrains:marketplace-zip-signer:0.1.45")));
    render("[]", &same_version, &[]).unwrap();

    let error = render("[]", &[(other.clone(), iml("org.jetbrains:marketplace-zip-signer"))], &[])
        .err()
        .unwrap();
    assert_eq!(
        format!("{error:#}"),
        "other.iml: the library `zip-signer` has the maven-id `org.jetbrains:marketplace-zip-signer` without a version"
    );
    let error = render("[]", &[(other, r#"<component name="ProjectRootManager" />"#.to_owned())], &[])
        .err()
        .unwrap();
    assert_eq!(
        format!("{error:#}"),
        "other.iml: the root element <component> is neither a module nor a library table"
    );
}

/// A project library file of `.idea/libraries` declares one library in its library table.
#[test]
fn a_project_library_file_declares_its_library() {
    let file = r#"<component name="libraryTable">
  <library name="kotlin-stdlib" type="repository">
    <properties maven-id="org.jetbrains.kotlin:kotlin-stdlib:2.5.0" />
    <CLASSES>
      <root url="jar://$MAVEN_REPOSITORY$/org/jetbrains/kotlin/kotlin-stdlib/2.5.0/kotlin-stdlib-2.5.0.jar!/" />
    </CLASSES>
  </library>
</component>"#;
    let table = r#"[{"name": "Kotlin", "url": null, "library": "kotlin-stdlib", "license": "Apache 2.0", "licenseUrl": null}]"#;
    let licenses = render(table, &[(PathBuf::from("kotlin_stdlib.xml"), file.to_owned())], &[]).unwrap();
    assert_eq!(
        licenses.json,
        "[ {\n  \"name\" : \"Kotlin\",\n  \"url\" : null,\n  \"version\" : \"2.5.0\",\n  \"license\" : \"Apache 2.0\",\n  \"licenseUrl\" : null\n} ]"
    );
}

/// The license entries of a prepared source join the table in name order, after a library of the table with the same
/// name. An entry with the `JetBrains` license and a second equal entry are left out.
#[test]
fn the_license_entries_of_a_prepared_source_join_the_table() {
    let table = r#"[{"name": "b", "url": null, "version": "1", "license": "MIT", "licenseUrl": null},
                    {"name": "d", "url": "https://d", "version": "1", "license": "MIT", "licenseUrl": null}]"#;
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
        table,
        &[],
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
            "entries.json: entry 0 of the table has a null `licenseUrl`",
        ),
        (
            "[",
            "the license entries of entries.json are not JSON: EOF while parsing a list at line 1 column 1",
        ),
    ] {
        let error = render("[]", &[], &[(PathBuf::from("entries.json"), json.to_owned())])
            .err()
            .unwrap();
        assert_eq!(format!("{error:#}"), message, "{json}");
    }
}

/// The table of a product is the entry of the catalog for each of its keys, in the order of the keys. Two entries of
/// one library name with two versions are two keys, and both reach the files.
#[test]
fn the_keys_of_a_product_resolve_through_the_catalog() {
    let catalog = r#"{
        "Koog | 1": {"name": "Koog", "url": null, "version": "1", "license": "Apache 2.0", "licenseUrl": null},
        "Koog | 2": {"name": "Koog", "url": null, "version": "2", "license": "Apache 2.0", "licenseUrl": null},
        "Other": {"name": "Other", "url": null, "version": null, "license": "MIT", "licenseUrl": null}
    }"#;
    let table = resolve(catalog, r#"["Koog | 2", "Koog | 1"]"#).unwrap();
    let licenses = render_table(&table, &[], &[]).unwrap();
    assert_eq!(
        licenses.json,
        "[ {\n  \"name\" : \"Koog\",\n  \"url\" : null,\n  \"version\" : \"2\",\n  \"license\" : \"Apache 2.0\",\n  \"licenseUrl\" : null\n}, \
         {\n  \"name\" : \"Koog\",\n  \"url\" : null,\n  \"version\" : \"1\",\n  \"license\" : \"Apache 2.0\",\n  \"licenseUrl\" : null\n} ]"
    );
    assert_eq!(render_table(&resolve(catalog, "[]").unwrap(), &[], &[]).unwrap().json, "[ ]");
}

#[test]
fn a_wrong_catalog_or_key_fails() {
    for (catalog, keys, message) in [
        (
            "{}",
            r#"["Koog | 1"]"#,
            "the catalog of the third-party libraries has no entry `Koog | 1`",
        ),
        ("[]", "[]", "the catalog of the third-party libraries is not an object"),
        ("{", "[]", "the catalog of the third-party libraries is not JSON"),
        ("{}", "{}", "the table of the third-party libraries is not an array"),
        ("{}", "[1]", "key 0 of the table is not a string"),
    ] {
        let error = resolve(catalog, keys).err().unwrap();
        assert_eq!(error.to_string(), message, "{catalog} {keys}");
    }
}
