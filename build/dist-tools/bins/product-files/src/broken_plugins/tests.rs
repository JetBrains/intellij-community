// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::*;

fn build(text: &str) -> BuildNumber {
    BuildNumber::parse(text, "IU-263.1234").unwrap().unwrap()
}

/// The Java `DataOutputStream` form of `buildBrokenPlugins`, written by hand.
fn expected(build: &str, plugins: &[(&str, &[&str])]) -> Vec<u8> {
    fn utf(data: &mut Vec<u8>, text: &str) {
        data.extend_from_slice(&u16::try_from(text.len()).unwrap().to_be_bytes());
        data.extend_from_slice(text.as_bytes());
    }
    let mut data = vec![2];
    utf(&mut data, build);
    data.extend_from_slice(&i32::try_from(plugins.len()).unwrap().to_be_bytes());
    for (id, versions) in plugins {
        utf(&mut data, id);
        data.extend_from_slice(&u16::try_from(versions.len()).unwrap().to_be_bytes());
        for version in *versions {
            utf(&mut data, version);
        }
    }
    data
}

#[test]
fn a_version_is_broken_inside_its_original_range_and_outside_its_current_range() {
    let json = br#"[
      {"id": "b.plugin", "version": "2.0", "since": "0", "until": "201.0", "originalSince": "0", "originalUntil": "999.99999"},
      {"id": "b.plugin", "version": "1.0", "since": "0", "until": "263.*", "originalSince": "0", "originalUntil": "999.99999"},
      {"id": "b.plugin", "version": "10.0", "since": "264", "until": null, "originalSince": "200", "originalUntil": "999.*"},
      {"id": "a.plugin", "version": "1.0", "since": "0", "until": "242.*", "originalSince": "0", "originalUntil": "263.*"},
      {"id": "a.plugin", "version": "1.0", "since": "0", "until": "242.*", "originalSince": "0", "originalUntil": "263.*"},
      {"id": "c.plugin", "version": "1.0", "since": "0", "until": "201.0", "originalSince": "0", "originalUntil": "262.*"},
      {"id": "d.plugin", "version": "1.0", "until": "201.0", "unknown": 1}
    ]"#;
    let data = render_broken_plugins(json, "IU-263.1234").unwrap();
    assert_eq!(
        data,
        expected(
            "IU-263.1234",
            &[("a.plugin", &["1.0"]), ("b.plugin", &["10.0", "2.0"]), ("d.plugin", &["1.0"])]
        )
    );
}

#[test]
fn an_empty_list_names_the_build_only() {
    assert_eq!(
        render_broken_plugins(b"[]", "JB-271.0.SNAPSHOT").unwrap(),
        expected("JB-271.0.SNAPSHOT", &[])
    );
}

#[test]
fn build_numbers_compare_as_the_kotlin_build_number() {
    assert!(build("263.1234") > build("263.1233"));
    assert!(build("263.1234") < build("263.1234.1"));
    assert!(build("263.*") > build("263.99999"));
    assert_eq!(build("263.*"), build("263.SNAPSHOT.1"));
    assert_eq!(build("IU-263"), build("263.0"));
    assert!(build("264") > build("263.*"));
    assert_eq!(build("__BUILD__"), build("263.1234"));
    assert_eq!(build("9200").components, [81, 9200]);
    assert_eq!(build("263.SNAPSHOT.5").components, [263, SNAPSHOT]);
    assert_eq!(build("263.1.").components, [263, 1]);
    assert!(BuildNumber::parse(" ", "IU-263.1234").unwrap().is_none());
}

#[test]
fn a_component_that_is_no_number_fails() {
    for text in ["263.x", "263..1", ".263"] {
        let error = BuildNumber::parse(text, "IU-263.1234").unwrap_err();
        assert_eq!(format!("{error:#}"), format!("Invalid version number: {text}"));
    }
    let error = render_broken_plugins(br#"[{"id": "a", "version": "1", "until": "263.x"}]"#, "IU-263.1234").unwrap_err();
    assert_eq!(format!("{error:#}"), "Invalid version number: 263.x");
}

#[test]
fn ids_and_versions_take_the_java_string_order_and_modified_utf8() {
    // U+FF21 sorts before U+1F600 by code point, and after it by UTF-16 unit.
    let json = "[{\"id\": \"\u{FF21}\", \"version\": \"\u{E9}\", \"until\": \"1\"}, {\"id\": \"\u{1F600}\", \"version\": \"\\u0000\", \"until\": \"1\"}]";
    let data = render_broken_plugins(json.as_bytes(), "IU-263.1").unwrap();
    let mut expected = vec![2, 0, 8];
    expected.extend_from_slice(b"IU-263.1");
    expected.extend_from_slice(&[0, 0, 0, 2]);
    expected.extend_from_slice(&[0, 6, 0xED, 0xA0, 0xBD, 0xED, 0xB8, 0x80, 0, 1, 0, 2, 0xC0, 0x80]);
    expected.extend_from_slice(&[0, 3, 0xEF, 0xBC, 0xA1, 0, 1, 0, 2, 0xC3, 0xA9]);
    assert_eq!(data, expected);
}

#[test]
fn a_list_that_is_no_json_array_fails() {
    let error = render_broken_plugins(br#"{"id": "a"}"#, "IU-263.1").unwrap_err();
    assert!(
        format!("{error:#}").starts_with("cannot read the broken plugin list: invalid type: map"),
        "{error:#}"
    );
}
