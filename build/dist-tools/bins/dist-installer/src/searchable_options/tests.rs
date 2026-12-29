// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;

use testkit::{TempDir, write_file};

use super::run_spec;
use crate::installer_jars::tests::{has_index_entry, read_jar_entries, write_jar};

#[test]
fn run_spec_injects_entries_in_place_and_refuses_duplicates() {
    let temp = TempDir::new();
    let plugin_jar = temp.path().join("plugin.jar");
    let untouched_jar = temp.path().join("untouched.jar");
    write_jar(&plugin_jar, &[("META-INF/plugin.xml", b"<idea-plugin/>")]);
    write_jar(&untouched_jar, &[("a.txt", b"keep")]);

    let opt_file = temp.path().join("p-demo-searchableOptions.json");
    write_file(&opt_file, r#"{"id":"demo"}"#);

    let spec = temp.path().join("spec.json");
    write_file(
        &spec,
        serde_json::json!([
            {
                "jar": plugin_jar,
                "entries": [{"name": "p-demo-searchableOptions.json", "file": opt_file}]
            },
            {
                "jar": untouched_jar,
                "entries": []
            }
        ])
        .to_string(),
    );

    let report = run_spec(&spec).unwrap();
    assert_eq!(report.injected_jars, 1);
    assert!(has_index_entry(&plugin_jar));
    assert_eq!(
        read_jar_entries(&plugin_jar),
        BTreeMap::from([
            ("META-INF/plugin.xml".to_owned(), b"<idea-plugin/>".to_vec()),
            ("p-demo-searchableOptions.json".to_owned(), br#"{"id":"demo"}"#.to_vec()),
        ])
    );

    // Re-running on the same jar refuses the already-present entry.
    let err = run_spec(&spec).unwrap_err();
    assert!(format!("{err:#}").contains("is already present in"), "{err:#}");

    // Duplicate jar entries in one spec are refused.
    let dup_spec = temp.path().join("dup-spec.json");
    write_file(
        &dup_spec,
        serde_json::json!([
            {"jar": untouched_jar, "entries": [{"name": "a.json", "file": opt_file}]},
            {"jar": untouched_jar, "entries": [{"name": "b.json", "file": opt_file}]}
        ])
        .to_string(),
    );
    let err = run_spec(&dup_spec).unwrap_err();
    assert!(format!("{err:#}").contains("more than once"), "{err:#}");
}
