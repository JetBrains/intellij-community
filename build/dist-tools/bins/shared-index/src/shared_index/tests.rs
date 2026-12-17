// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;

use testkit::{TempDir, read_text, write_file};

use crate::execute;
use crate::shared_index::argument_hash;

/// The arguments of the JavaScript index of the build scripts, see `PreSharedIndexesGenerator.forJavascriptPlugin`.
fn javascript_arguments() -> Vec<String> {
    [
        "js-predefined-all",
        "--additional-os=windows",
        "--additional-os=linux",
        "--additional-os=mac",
        "--generate-binary-reproducible-maps=true",
    ]
    .map(str::to_owned)
    .to_vec()
}

#[test]
fn the_argument_hash_is_the_one_of_the_build_scripts() {
    // `plugins/javascript/js/js-predefined-d6986cc7102b-0db2df507769.ijx` of the PyCharm build 271.5182.
    assert_eq!(argument_hash(&javascript_arguments()), "d6986cc7102b");
}

#[test]
fn the_index_gets_the_name_of_the_build_scripts_and_the_records_place_both_files() {
    let temporary = TempDir::new();
    let output = temporary.path().join("output");
    write_file(output.join("js-predefined-all.ijx"), "index");
    write_file(
        output.join("js-predefined-all.metadata.json"),
        r#"{"indexes":{"weak_hash":"0db2df507769"}}"#,
    );
    write_file(output.join("js-predefined-all.sha256"), "ignored");
    let out = temporary.path().join("tree");
    let records = temporary.path().join("records.json");
    let mut args = vec![
        format!("--index-output={}", output.display()),
        "--command=js-predefined".to_owned(),
        "--destination=plugins/javascript/js".to_owned(),
        format!("--out={}", out.display()),
        format!("--records={}", records.display()),
    ];
    args.extend(javascript_arguments().iter().map(|argument| format!("--arg={argument}")));
    execute(args.iter().map(OsString::from)).unwrap();

    let name = "js-predefined-d6986cc7102b-0db2df507769";
    assert_eq!(read_text(out.join(format!("{name}.ijx"))), "index");
    assert_eq!(read_text(out.join(format!("{name}.txt"))), javascript_arguments().join(" "));
    assert_eq!(std::fs::read_dir(&out).unwrap().count(), 2);
    let records: serde_json::Value = serde_json::from_str(&read_text(&records)).unwrap();
    let tree = distpath::slash_path(&out).unwrap();
    assert_eq!(
        records,
        serde_json::json!([
            {"source": format!("{tree}/{name}.ijx"), "relativePath": format!("plugins/javascript/js/{name}.ijx"), "executable": false},
            {"source": format!("{tree}/{name}.txt"), "relativePath": format!("plugins/javascript/js/{name}.txt"), "executable": false},
        ])
    );
}

#[test]
fn an_output_without_one_index_or_one_metadata_file_fails() {
    let temporary = TempDir::new();
    let output = temporary.path().join("output");
    write_file(output.join("a.ijx"), "index");
    write_file(output.join("b.ijx"), "index");
    write_file(output.join("a.metadata.json"), r#"{"indexes":{"weak_hash":"1"}}"#);
    let args = |out: &str| {
        vec![
            OsString::from(format!("--index-output={}", output.display())),
            OsString::from("--command=python-sdk"),
            OsString::from("--destination=plugins/x/python-sdk"),
            OsString::from(format!("--out={}", temporary.path().join(out).display())),
            OsString::from(format!("--records={}", temporary.path().join(format!("{out}.json")).display())),
        ]
    };
    let error = format!("{:#}", execute(args("two")).unwrap_err());
    assert!(error.contains("must hold one .ijx file, and it holds 2"), "{error}");

    std::fs::remove_file(output.join("b.ijx")).unwrap();
    write_file(output.join("a.metadata.json"), r#"{"indexes":{}}"#);
    let error = format!("{:#}", execute(args("no-hash")).unwrap_err());
    assert!(error.contains("has no indexes.weak_hash"), "{error}");
}
