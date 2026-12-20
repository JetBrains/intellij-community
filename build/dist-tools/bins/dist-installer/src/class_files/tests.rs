// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::io::{Cursor, Write};
use std::path::{Path, PathBuf};

use serde_json::Value;
use testkit::{TempDir, write_file};
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use super::{Problems, check, read_rules};
use crate::commands::run_command;

/// The cases of this command. Bazel sets `CLASS_FILE_CASES` relative to the start
/// directory of the test. Under `cargo test`, the file is in the community checkout beside this workspace.
fn cases_file() -> PathBuf {
    std::env::var_os("CLASS_FILE_CASES").map_or_else(
        || {
            PathBuf::from(std::env::var_os("CARGO_MANIFEST_DIR").expect("cargo test sets CARGO_MANIFEST_DIR"))
                .join("../../../class-file-rules/testdata/cases.json")
        },
        PathBuf::from,
    )
}

/// The bytes of a file of a case: `{"class": <major version>}`, `{"text": <content>}` or `{"jar": {<entry>: <file>}}`.
fn file_bytes(file: &Value) -> Vec<u8> {
    if let Some(major) = file.get("class") {
        let major = u8::try_from(major.as_u64().unwrap()).unwrap();
        return vec![0xCA, 0xFE, 0xBA, 0xBE, 0, 0, 0, major, 0, 0];
    }
    if let Some(text) = file.get("text") {
        return text.as_str().unwrap().as_bytes().to_vec();
    }
    let mut writer = ZipWriter::new(Cursor::new(Vec::new()));
    for (name, entry) in file["jar"].as_object().unwrap() {
        writer.start_file(name.as_str(), SimpleFileOptions::default()).unwrap();
        writer.write_all(&file_bytes(entry)).unwrap();
    }
    writer.finish().unwrap().into_inner()
}

fn run_case(directory: &Path, case: &Value) -> Result<(), String> {
    let name = case["name"].as_str().unwrap();
    let rule_files: Vec<PathBuf> = case["rules"]
        .as_array()
        .unwrap()
        .iter()
        .enumerate()
        .map(|(index, rules)| {
            let file = directory.join(format!("rules-{index}.json"));
            write_file(&file, rules.to_string());
            file
        })
        .collect();
    let root = directory.join("root");
    for (path, file) in case["files"].as_object().unwrap() {
        write_file(root.join(path), file_bytes(file));
    }

    let result = read_rules(&rule_files).and_then(|rules| check(&rules, &root));
    let problems: Vec<&str> = case.get("problems").map_or_else(Vec::new, |problems| {
        problems.as_array().unwrap().iter().map(|line| line.as_str().unwrap()).collect()
    });
    match (case.get("failure").and_then(Value::as_str), result) {
        (Some(failure), Err(error)) if error.downcast_ref::<Problems>().is_none() && format!("{error:#}").contains(failure) => Ok(()),
        (None, Ok(())) if problems.is_empty() => Ok(()),
        (None, Err(error)) if error.downcast_ref::<Problems>().is_some_and(|found| found.lines() == problems) => Ok(()),
        (failure, result) => Err(format!(
            "{name}: expected the failure {failure:?} and the problems {problems:?}, got {result:?}"
        )),
    }
}

#[test]
fn the_shared_cases_give_the_answers_of_the_kotlin_checker() {
    let cases: Value = serde_json::from_str(&fs::read_to_string(cases_file()).unwrap()).unwrap();
    let cases = cases.as_array().unwrap();
    assert!(cases.len() > 10, "{} cases", cases.len());
    let mut failures = Vec::new();
    for case in cases {
        let directory = TempDir::new();
        if let Err(failure) = run_case(directory.path(), case) {
            failures.push(failure);
        }
    }
    assert!(failures.is_empty(), "{}", failures.join("\n"));
}

#[test]
fn a_rule_file_with_an_unknown_key_is_refused() {
    let directory = TempDir::new();
    let file = directory.path().join("rules.json");
    write_file(&file, r#"{"version": {"": "25"}}"#);
    let error = read_rules(std::slice::from_ref(&file)).unwrap_err();
    assert!(
        format!("{error:#}").contains("is not a rule file: unknown field `version`"),
        "{error:#}"
    );
}

#[test]
fn the_error_of_a_problem_names_the_root_and_each_problem() {
    let directory = TempDir::new();
    let rules = directory.path().join("rules.json");
    write_file(&rules, r#"{"versions": {"": "1.8"}}"#);
    let root = directory.path().join("dist");
    write_file(root.join("A.class"), [0xCA, 0xFE, 0xBA, 0xBE, 0, 0, 0, 53]);
    write_file(root.join("B.class"), [0xCA, 0xFE, 0xBA, 0xBE, 0, 0, 0, 54]);
    let error = check(&read_rules(&[rules]).unwrap(), &root).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        format!(
            "2 problems in the class files under {}:\nA.class: .class file version 53 exceeds expected 52\nB.class: .class file version 54 exceeds expected 52",
            root.display()
        )
    );
}

#[test]
fn the_command_writes_the_output_file_when_the_check_passes() {
    let directory = TempDir::new();
    let platform = directory.path().join("platform.json");
    write_file(&platform, r#"{"versions": {"": "25", "lib/rt.jar": "1.8"}}"#);
    let client = directory.path().join("client.json");
    write_file(&client, r#"{"forbiddenSubPaths": ["license"]}"#);
    let dist = directory.path().join("dist");
    write_file(
        dist.join("lib/rt.jar"),
        file_bytes(&serde_json::json!({"jar": {"r/R.class": {"class": 52}}})),
    );
    write_file(
        dist.join("lib/app.jar"),
        file_bytes(&serde_json::json!({"jar": {"a/A.class": {"class": 69}}})),
    );
    let out = directory.path().join("checked");
    let arguments = [
        format!("--dir={}", dist.display()),
        format!("--rules={}", platform.display()),
        format!("--rules={}", client.display()),
        format!("--out={}", out.display()),
    ];
    run_command("check-class-files", arguments.iter().map(Into::into).collect()).unwrap();
    assert_eq!(fs::read(&out).unwrap(), b"");
}

#[test]
fn the_command_needs_a_rule_file() {
    let directory = TempDir::new();
    let arguments = [
        format!("--dir={}", directory.path().display()),
        format!("--out={}", directory.path().join("checked").display()),
    ];
    let error = run_command("check-class-files", arguments.iter().map(Into::into).collect()).unwrap_err();
    assert!(format!("{error:#}").starts_with("--rules is required"), "{error:#}");
}

#[test]
fn layout_check_validates_class_files_from_resolved_sources() {
    let directory = TempDir::new();
    let rules = directory.path().join("rules.json");
    write_file(&rules, r#"{"versions": {"": "1.8"}}"#);
    let ok_jar = directory.path().join("src/ok.jar");
    write_file(&ok_jar, file_bytes(&serde_json::json!({"jar": {"a/Ok.class": {"class": 52}}})));
    let bad_jar = directory.path().join("src/bad.jar");
    write_file(&bad_jar, file_bytes(&serde_json::json!({"jar": {"b/Bad.class": {"class": 65}}})));
    let ok_layout = directory.path().join("ok.resolved-layout.json");
    write_file(
        &ok_layout,
        serde_json::json!({
            "version": 1,
            "entries": [{"kind": "file", "path": "lib/ok.jar", "source": ok_jar.to_string_lossy(), "mode": 420}]
        })
        .to_string(),
    );
    let out = directory.path().join("checked");
    let args = [
        format!("--layout={}", ok_layout.display()),
        format!("--rules={}", rules.display()),
        format!("--out={}", out.display()),
    ];
    run_command("check-class-files", args.iter().map(Into::into).collect()).unwrap();
    assert_eq!(fs::read(&out).unwrap(), b"");

    let bad_layout = directory.path().join("bad.resolved-layout.json");
    write_file(
        &bad_layout,
        serde_json::json!({
            "version": 1,
            "entries": [{"kind": "file", "path": "lib/bad.jar", "source": bad_jar.to_string_lossy(), "mode": 420}]
        })
        .to_string(),
    );
    let error = format!(
        "{:#}",
        super::check_layout(&read_rules(&[rules]).unwrap(), &bad_layout).unwrap_err()
    );
    assert!(
        error.contains("lib/bad.jar!/b/Bad.class: .class file version 65 exceeds expected 52"),
        "{error}"
    );
}
