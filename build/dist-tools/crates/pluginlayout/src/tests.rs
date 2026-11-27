// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::{TempDir, require_error, write_file};

use super::*;

/// The layout of a plugin with one module of each placement and one skipped module.
fn sample() -> Layout {
    Layout {
        version: VERSION,
        descriptor_module: "intellij.vagrant".to_owned(),
        content_modules: vec![
            ContentModule {
                name: "intellij.vagrant.core".to_owned(),
                loading: Loading::Embedded,
                placement: Placement::Jar("lib/intellij.vagrant.core.jar".to_owned()),
                separate_jar: false,
            },
            ContentModule {
                name: "intellij.vagrant.remoteRun".to_owned(),
                loading: Loading::Optional,
                placement: Placement::Jar("lib/modules/intellij.vagrant.remoteRun.jar".to_owned()),
                separate_jar: true,
            },
            ContentModule {
                name: "intellij.vagrant.legacy".to_owned(),
                loading: Loading::Required,
                placement: Placement::MainJar,
                separate_jar: false,
            },
        ],
        skipped_modules: vec!["intellij.vagrant.ultimate".to_owned()],
    }
}

const SAMPLE_TEXT: &str = r#"{
  "version": 1,
  "descriptorModule": "intellij.vagrant",
  "contentModules": [
    {
      "name": "intellij.vagrant.core",
      "loading": "embedded",
      "placement": {
        "jar": "lib/intellij.vagrant.core.jar"
      }
    },
    {
      "name": "intellij.vagrant.remoteRun",
      "loading": "optional",
      "placement": {
        "jar": "lib/modules/intellij.vagrant.remoteRun.jar"
      },
      "separateJar": true
    },
    {
      "name": "intellij.vagrant.legacy",
      "loading": "required",
      "placement": "mainJar"
    }
  ],
  "skippedModules": [
    "intellij.vagrant.ultimate"
  ]
}
"#;

#[test]
fn the_text_of_a_layout_is_fixed() {
    assert_eq!(sample().to_text().expect("the sample is valid"), SAMPLE_TEXT);
}

#[test]
fn a_layout_round_trips_through_its_file() {
    let dir = TempDir::new();
    let path = dir.path().join("layout.json");
    write_file(&path, SAMPLE_TEXT);
    assert_eq!(Layout::read(&path).expect("the file reads"), sample());
}

#[test]
fn a_layout_without_skipped_modules_states_no_key() {
    let mut layout = sample();
    layout.skipped_modules.clear();
    let text = layout.to_text().expect("valid");
    assert!(!text.contains("skippedModules"), "{text}");
    assert_eq!(Layout::from_slice(text.as_bytes()).expect("reads"), layout);
}

#[test]
fn the_main_jar_modules_keep_the_content_order() {
    let mut layout = sample();
    layout.content_modules.insert(
        0,
        ContentModule {
            name: "intellij.vagrant.first".to_owned(),
            loading: Loading::OnDemand,
            placement: Placement::MainJar,
            separate_jar: false,
        },
    );
    assert_eq!(
        layout.main_jar_modules().collect::<Vec<_>>(),
        ["intellij.vagrant.first", "intellij.vagrant.legacy"]
    );
    assert_eq!(
        layout.module("intellij.vagrant.legacy").map(|module| module.loading),
        Some(Loading::Required)
    );
    assert!(layout.module("intellij.vagrant.ultimate").is_none());
}

#[test]
fn the_conventions_are_those_of_ij_plugin() {
    assert_eq!(content_module_destination("intellij.a", Loading::Embedded), "lib/intellij.a.jar");
    for loading in [Loading::Required, Loading::Optional, Loading::OnDemand] {
        assert_eq!(content_module_destination("intellij.a", loading), "lib/modules/intellij.a.jar");
    }
    assert_eq!(main_jar_destination("intellij.foo.bar.plugin"), "lib/foo-bar-plugin.jar");
    assert_eq!(main_jar_destination("org.example"), "lib/org-example.jar");

    assert!(merges_into_main_jar(Loading::Optional, true, true));
    assert!(merges_into_main_jar(Loading::Required, true, true));
    assert!(!merges_into_main_jar(Loading::Embedded, true, true));
    assert!(!merges_into_main_jar(Loading::Optional, false, true));
    assert!(!merges_into_main_jar(Loading::Optional, true, false));
}

#[test]
fn the_loading_attribute_reads_as_the_plugin_loader_reads_it() {
    assert_eq!(Loading::parse(None).expect("absent"), Loading::Optional);
    for loading in [Loading::Required, Loading::Optional, Loading::Embedded, Loading::OnDemand] {
        assert_eq!(Loading::parse(Some(loading.as_str())).expect("known"), loading);
    }
    assert!(Loading::OnDemand.is_optional() && Loading::Optional.is_optional());
    assert!(!Loading::Required.is_optional() && !Loading::Embedded.is_optional());
    require_error(Loading::parse(Some("lazy")), "the loading rule 'lazy' is unknown");
}

#[test]
fn an_invalid_layout_is_refused() {
    type Change = fn(&mut Layout);
    let cases: [(&str, Change, &str); 9] = [
        ("version", |layout| layout.version = 2, "unsupported layout version 2"),
        (
            "descriptor module",
            |layout| layout.descriptor_module = "a/b".to_owned(),
            "\"a/b\" is not a module name",
        ),
        (
            "twice",
            |layout| layout.content_modules[1].name = "intellij.vagrant.core".to_owned(),
            "the content module 'intellij.vagrant.core' is stated twice",
        ),
        (
            "destination",
            |layout| layout.content_modules[1].placement = Placement::Jar("lib/intellij.vagrant.remoteRun.jar".to_owned()),
            "the optional content module 'intellij.vagrant.remoteRun' goes to lib/modules/intellij.vagrant.remoteRun.jar",
        ),
        (
            "embedded merge",
            |layout| layout.content_modules[0].placement = Placement::MainJar,
            "the embedded content module 'intellij.vagrant.core' cannot merge",
        ),
        (
            "separate merge",
            |layout| layout.content_modules[2].separate_jar = true,
            "merges into the main jar, so it has no separate jar",
        ),
        (
            "skipped twice",
            |layout| layout.skipped_modules.push("intellij.vagrant.legacy".to_owned()),
            "the skipped content module 'intellij.vagrant.legacy' is stated twice",
        ),
        (
            "empty name",
            |layout| layout.content_modules[0].name = String::new(),
            "\"\" is not a module name",
        ),
        (
            "dot name",
            |layout| layout.skipped_modules[0] = "..".to_owned(),
            "\"..\" is not a module name",
        ),
    ];
    for (name, change, want) in cases {
        let mut layout = sample();
        change(&mut layout);
        let error = layout.validate().expect_err(name);
        assert!(format!("{error:#}").contains(want), "{name}: {error:#}");
        let text = serde_json::to_string(&layout).expect("serializes");
        assert!(Layout::from_slice(text.as_bytes()).is_err(), "{name}: the reader accepts it");
        assert!(layout.to_text().is_err(), "{name}: the writer accepts it");
    }
}

#[test]
fn an_unknown_key_or_shape_is_refused() {
    for (name, text, want) in [
        (
            "unknown key",
            SAMPLE_TEXT.replace("\"version\"", "\"extra\": 1, \"version\""),
            "unknown field `extra`",
        ),
        (
            "unknown loading",
            SAMPLE_TEXT.replace("\"required\"", "\"lazy\""),
            "unknown variant `lazy`",
        ),
        (
            "unknown placement",
            SAMPLE_TEXT.replace("\"mainJar\"", "\"elsewhere\""),
            "unknown variant `elsewhere`",
        ),
        (
            "missing placement",
            SAMPLE_TEXT.replace(",\n      \"placement\": \"mainJar\"", ""),
            "missing field `placement`",
        ),
    ] {
        let error = Layout::from_slice(text.as_bytes()).expect_err(name);
        assert!(format!("{error:#}").contains(want), "{name}: {error:#}");
    }
}

#[test]
fn a_missing_file_names_the_path() {
    let dir = TempDir::new();
    let path = dir.path().join("absent.json");
    require_error(Layout::read(&path), "absent.json");
}
