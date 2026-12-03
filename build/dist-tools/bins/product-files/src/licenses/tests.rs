// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::{read_text, testdata};

use super::render_html;

/// The golden pair is a cut of `license/third-party-libraries.{json,html}` of the JetBrains Light installer of build
/// 271.4375: its first two entries, an entry with null fields, and the last entry.
#[test]
fn the_html_is_the_html_of_the_build_scripts() {
    let json = read_text(testdata("third-party-libraries/table.json"));
    let html = read_text(testdata("third-party-libraries/table.html"));
    assert_eq!(render_html(&json).unwrap(), html);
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
        ("[", "the table of the third-party libraries is not JSON"),
    ] {
        let error = render_html(json).unwrap_err();
        assert_eq!(error.to_string(), message, "{json}");
    }
}
