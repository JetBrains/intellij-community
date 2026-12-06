// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::PathBuf;

use testkit::{read_text, testdata};

use super::render;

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
    let licenses = render(&read_text(testdata("third-party-libraries/plan-table.json")), &declarations()).unwrap();
    assert_eq!(licenses.json, read_text(testdata("third-party-libraries/table.json")));
    assert_eq!(licenses.html, read_text(testdata("third-party-libraries/table.html")));
}

/// A table without a library name needs no declaration, and the JSON of the installer goes through unchanged.
#[test]
fn a_table_with_every_version_is_its_own_json() {
    let table = read_text(testdata("third-party-libraries/table.json"));
    let licenses = render(&table, &[]).unwrap();
    assert_eq!(licenses.json, table);
    assert_eq!(render("[]", &[]).unwrap().json, "[ ]");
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
        let error = render(json, &declarations()).err().unwrap();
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
    let error = render("[]", &two_versions).err().unwrap();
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
    render("[]", &same_version).unwrap();

    let error = render("[]", &[(other.clone(), iml("org.jetbrains:marketplace-zip-signer"))])
        .err()
        .unwrap();
    assert_eq!(
        format!("{error:#}"),
        "other.iml: the library `zip-signer` has the maven-id `org.jetbrains:marketplace-zip-signer` without a version"
    );
    let error = render("[]", &[(other, r#"<component name="ProjectRootManager" />"#.to_owned())])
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
    let licenses = render(table, &[(PathBuf::from("kotlin_stdlib.xml"), file.to_owned())]).unwrap();
    assert_eq!(
        licenses.json,
        "[ {\n  \"name\" : \"Kotlin\",\n  \"url\" : null,\n  \"version\" : \"2.5.0\",\n  \"license\" : \"Apache 2.0\",\n  \"licenseUrl\" : null\n} ]"
    );
}
