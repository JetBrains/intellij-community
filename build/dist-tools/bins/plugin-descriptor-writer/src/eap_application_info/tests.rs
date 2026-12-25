// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The cases of the `--eap-application-info` mode.

use std::path::Path;

use testkit::{TempDir, read_text, require_absent, write_file};

use crate::test_support::{path_string, run_request};

const SOURCE: &str = r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2027" minor="1" eap="true" suffix="EAP 1 D" />
  <build number="RD-__BUILD__" date="__BUILD_DATE__" majorReleaseDate="20270401" />
  <names product="Rider" fullname="JetBrains Rider" />
</component>
"#;

fn run(dir: &Path, output: &Path, eap: &str) -> u8 {
    let source = dir.join("source.xml");
    write_file(&source, SOURCE);
    run_request(
        dir,
        &[
            "--eap-application-info".to_owned(),
            format!("--out={}", path_string(output)),
            format!("--source={}", path_string(&source)),
            format!("--eap={eap}"),
        ],
    )
}

#[test]
fn a_release_has_no_suffix_and_keeps_the_release_date() {
    let dir = TempDir::new();
    let output = dir.path().join("release.xml");
    assert_eq!(run(dir.path(), &output, "false"), 0);
    let text = read_text(&output);
    assert!(text.contains(r#"<version major="2027" minor="1" eap="false""#), "{text}");
    assert!(!text.contains("suffix"), "{text}");
    assert!(text.contains(r#"majorReleaseDate="20270401""#), "{text}");
}

#[test]
fn an_eap_keeps_the_suffix_and_has_no_release_date() {
    let dir = TempDir::new();
    let output = dir.path().join("eap.xml");
    assert_eq!(run(dir.path(), &output, "true"), 0);
    let text = read_text(&output);
    assert!(text.contains(r#"eap="true" suffix="EAP 1 D""#), "{text}");
    assert!(!text.contains("majorReleaseDate"), "{text}");
    assert!(text.contains(r#"number="RD-__BUILD__" date="__BUILD_DATE__""#), "{text}");
}

#[test]
fn another_eap_value_is_refused() {
    let dir = TempDir::new();
    let output = dir.path().join("refused.xml");
    assert_eq!(run(dir.path(), &output, "yes"), 1);
    require_absent(&output);
}
