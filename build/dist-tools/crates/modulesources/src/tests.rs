// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::TempDir;

use crate::{ModuleSources, SourceEntries, package};

#[test]
fn a_source_file_states_its_package() {
    let cases = [
        ("package com.sample\n\nclass A", "com.sample"),
        ("// Copyright\n/* package wrong; */\npackage com.sample;", "com.sample"),
        (
            "/** The package docs. */\n@ParametersAreNonnullByDefault\npackage com.sample;",
            "com.sample",
        ),
        (
            "@file:Suppress(\"a)\", \"\\\"package wrong\")\n@file:JvmName(\"B\")\n\npackage com.sample",
            "com.sample",
        ),
        ("@file:[JvmName(\"A\") JvmMultifileClass]\npackage com.sample", "com.sample"),
        ("@file: JvmName(\"A\")\npackage com.sample", "com.sample"),
        ("@file : Suppress (\"a\")\npackage com.sample", "com.sample"),
        ("@file: ApiStatus.Internal\npackage com.sample", "com.sample"),
        ("@file: [JvmName(\"A\")]\npackage com.sample", "com.sample"),
        ("package com.`in`.sample // comment", "com.in.sample"),
        ("\u{feff}package com.sample\r\nimport a.b", "com.sample"),
        ("#!/usr/bin/env kotlin\npackage com.sample", "com.sample"),
        ("import com.sample.A\n\nval text = \"\"\"\npackage wrong\n\"\"\"", ""),
        ("class A", ""),
        ("packageName()", ""),
        ("/* open", ""),
        ("", ""),
    ];
    for (text, expected) in cases {
        assert_eq!(package::of_source(text).unwrap(), expected, "{text}");
    }
}

#[test]
fn a_source_file_that_the_scan_cannot_read_fails() {
    let dir = TempDir::new();
    let file = dir.join("A.kt");
    testkit::write_file(&file, "@file:Suppress<String>(\"a\")\npackage com.sample");
    testkit::require_error(
        entries(&[("source", file.clone())]),
        &format!("the package of {file} is unknown: no package statement and no declaration starts at '<String>(\"a\")'"),
    );
}

#[test]
fn a_form_has_the_package_of_its_class() {
    let form = |class: &str| format!(r#"<form xmlns="http://www.intellij.com/uidesigner/form/" version="1" bind-to-class="{class}">"#);
    assert_eq!(package::of_form(&form("com.sample.Panel")).as_deref(), Some("com.sample"));
    assert_eq!(package::of_form(&form("com.sample.Action.Dialog")).as_deref(), Some("com.sample"));
    assert_eq!(package::of_form(&form("Panel")).as_deref(), Some(""));
    assert_eq!(package::of_form("<form/>"), None);
}

fn entries(lines: &[(&str, String)]) -> anyhow::Result<Vec<String>> {
    let mut sources = ModuleSources::default();
    for (key, value) in lines {
        assert!(sources.take_line(key, value)?, "{key}");
    }
    let mut entries = SourceEntries::default();
    entries.add_module(&sources, |file| !file.ends_with(".txt"))?;
    Ok(entries.into_entries().into_iter().map(|entry| entry.archive_name).collect())
}

#[test]
fn a_file_lies_below_its_package_or_its_resource_prefix() {
    let dir = TempDir::new();
    let file = |path: &str, text: &str| {
        let path = dir.join(path);
        testkit::write_file(&path, text);
        path.replace('\\', "/")
    };
    let root = dir.root().replace('\\', "/");

    let names = entries(&[
        ("source", file("src/A.kt", "package com.sample")),
        ("source", file("src/Panel.form", r#"<form bind-to-class="com.sample.ui.Panel"/>"#)),
        ("source", file("src/Main.java", "class Main {}")),
        ("resources", format!("{root}/resources:")),
        ("resource", file("resources/META-INF/plugin.xml", "<idea-plugin/>")),
        ("resource", file("resources/skipped.txt", "")),
        ("resource", file("outside/lost.xml", "")),
        ("resources", format!("{root}/web:static/js")),
        ("resource", file("web/a.js", "")),
    ])
    .unwrap();

    assert_eq!(
        names,
        [
            "com/sample/A.kt",
            "com/sample/ui/Panel.form",
            "Main.java",
            "META-INF/plugin.xml",
            "static/js/a.js"
        ]
    );
}

#[test]
fn two_kotlin_files_of_one_package_with_one_name_both_stay() {
    let dir = TempDir::new();
    let source = |path: &str| {
        let path = dir.join(path);
        testkit::write_file(&path, "package com.sample");
        ("source", path.replace('\\', "/"))
    };

    let names = entries(&[
        source("src/types/adapters.kt"),
        source("src/calls/adapters.kt"),
        source("src/calls/other.kt"),
        source("src/com/sample/package-info.java"),
        source("gen/com/sample/package-info.java"),
    ])
    .unwrap();

    assert_eq!(
        names,
        [
            "com/sample/adapters.kt",
            "com/sample/calls/adapters.kt",
            "com/sample/other.kt",
            "com/sample/package-info.java"
        ]
    );
}

#[test]
fn a_form_without_a_class_fails() {
    let dir = TempDir::new();
    let form = dir.join("Panel.form");
    testkit::write_file(&form, "<form/>");
    testkit::require_error(
        entries(&[("source", form.clone())]),
        &format!("the form {form} binds to no class, so its package is unknown"),
    );
}

#[test]
fn a_resource_needs_its_group() {
    testkit::require_error(
        entries(&[("resource", "a.xml".to_owned())]),
        "the resource 'a.xml' is above the first resource group",
    );
}
