// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::{Path, PathBuf};

use jarpack::{MainJarMerge, MergeCandidate, MergeSpec, Source};
use testkit::{TempDir, read_text, require_error, write_file};

use super::resolve;

const LAYOUT: &str = r#"{
  "version": 1,
  "descriptorModule": "intellij.cron",
  "contentModules": [
    {"name": "intellij.cron.b", "loading": "optional", "placement": "mainJar"},
    {"name": "intellij.cron.c", "loading": "embedded", "placement": {"jar": "lib/intellij.cron.c.jar"}},
    {"name": "intellij.cron.a", "loading": "required", "placement": "mainJar"}
  ]
}"#;

fn candidate(dir: &TempDir, module: &str) -> MergeCandidate {
    MergeCandidate {
        module: module.to_owned(),
        path: dir.path().join(format!("{module}.jar")),
        recipe_path: format!("bazel-out/{module}.jar"),
    }
}

fn merge(dir: &TempDir, modules: &[&str]) -> MainJarMerge {
    let layout = dir.path().join("layout.json");
    write_file(&layout, LAYOUT);
    MainJarMerge {
        layout,
        candidates: modules.iter().map(|module| candidate(dir, module)).collect(),
        unused_inputs_list: Some(dir.path().join("unused.txt")),
    }
}

#[test]
fn the_layout_selects_the_merged_candidates_in_its_order() {
    let dir = TempDir::new();
    let main = dir.path().join("cron.jar");
    let mut spec = MergeSpec {
        output: dir.path().join("out/cron.jar"),
        sources: vec![Source::module(&main)],
        ..MergeSpec::default()
    };
    let merge = merge(&dir, &["intellij.cron.a", "intellij.cron.b", "intellij.cron.c"]);
    resolve(&mut spec, &merge).expect("the layout resolves");
    let paths: Vec<PathBuf> = spec
        .sources
        .iter()
        .filter_map(|source| source.path().map(Path::to_path_buf))
        .collect();
    assert_eq!(
        paths,
        [main, dir.path().join("intellij.cron.b.jar"), dir.path().join("intellij.cron.a.jar")]
    );
    assert_eq!(read_text(dir.path().join("unused.txt")), "bazel-out/intellij.cron.c.jar\n");
}

#[test]
fn a_merged_module_without_a_candidate_is_refused() {
    let dir = TempDir::new();
    let mut spec = MergeSpec {
        output: dir.path().join("cron.jar"),
        ..MergeSpec::default()
    };
    require_error(
        resolve(&mut spec, &merge(&dir, &["intellij.cron.a"])),
        "merges the content module intellij.cron.b into the main jar, and the recipe names no candidate of it",
    );
}
