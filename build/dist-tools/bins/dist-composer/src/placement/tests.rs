// The tests of the home placement check. They need manifests only.

use std::collections::BTreeMap;

use component::manifest::ComponentManifest;

use crate::placement::{Placement, check_placement};
use crate::test_support::*;

fn placement(files: &[(&str, &str)], trees: &[(&str, &str)], executables: &[&str]) -> Placement {
    let map = |pairs: &[(&str, &str)]| -> BTreeMap<String, String> {
        pairs.iter().map(|(key, value)| ((*key).to_owned(), (*value).to_owned())).collect()
    };
    Placement {
        files: map(files),
        trees: map(trees),
        executables: executables.iter().map(|path| (*path).to_owned()).collect(),
        sources: Vec::new(),
    }
}

fn platform() -> ComponentManifest {
    with_entries(
        test_manifest("platform"),
        vec![
            directory_entry("lib", 0o755),
            sourced_entry("lib/util.jar", "out/util.jar"),
            file_with_mode("bin/restarter", "external/restarter", true, None),
            sourced_entry(
                "lib/jna/darwin/libjnidispatch.jnilib",
                "out/jna/native/darwin/libjnidispatch.jnilib",
            ),
        ],
    )
}

fn plugin() -> ComponentManifest {
    with_entries(
        test_manifest("intellij.kotlin.plugin"),
        vec![
            directory_entry("plugins/Kotlin", 0o755),
            sourced_entry("plugins/Kotlin/lib/kotlin-plugin.jar", "out/remainder/lib/kotlin-plugin.jar"),
            sourced_entry("plugins/Kotlin/lib/modules/intellij.kotlin.base.jar", "out/base.jar"),
            link_entry("plugins/Kotlin/kotlinc/current", "lib"),
        ],
    )
}

/// A plugin places each remainder file and each reused jar as a file, and each tree asset as a tree.
fn complete() -> Placement {
    placement(
        &[
            ("lib/util.jar", "out/util.jar"),
            ("bin/restarter", "external/restarter"),
            ("plugins/Kotlin/lib/kotlin-plugin.jar", "out/remainder/lib/kotlin-plugin.jar"),
            ("plugins/Kotlin/lib/modules/intellij.kotlin.base.jar", "out/base.jar"),
        ],
        &[("lib/jna", "out/jna/native"), ("plugins/Kotlin/kotlinc", "out/remainder/kotlinc")],
        &["bin/restarter"],
    )
}

fn error(placement: &Placement) -> String {
    let (platform, plugin) = (platform(), plugin());
    format!("{:#}", check_placement(&[&platform, &plugin], placement).unwrap_err())
}

#[test]
fn a_complete_placement_passes() {
    let (platform, plugin) = (platform(), plugin());
    check_placement(&[&platform, &plugin], &complete()).unwrap();
}

#[test]
fn an_unplaced_file_fails() {
    let mut placement = complete();
    placement.files.remove("lib/util.jar");
    let message = error(&placement);
    assert!(
        message.contains("'lib/util.jar' of the component 'platform' is not placed"),
        "{message}"
    );
}

#[test]
fn a_file_with_another_source_fails() {
    let mut placement = complete();
    placement.files.insert("lib/util.jar".to_owned(), "out/other.jar".to_owned());
    let message = error(&placement);
    assert!(
        message.contains("'lib/util.jar' comes from out/util.jar, and the placement states out/other.jar"),
        "{message}"
    );
}

#[test]
fn a_placed_file_without_an_entry_fails() {
    let mut placement = complete();
    placement.files.insert("lib/extra.jar".to_owned(), "out/extra.jar".to_owned());
    let message = error(&placement);
    assert!(
        message.contains("the placement states 'lib/extra.jar', which no component manifest names"),
        "{message}"
    );
}

#[test]
fn a_different_executable_flag_fails() {
    let mut placement = complete();
    placement.executables.clear();
    let message = error(&placement);
    assert!(
        message.contains("'bin/restarter' is executable in the manifest and not executable in the placement"),
        "{message}"
    );
}

#[test]
fn a_tree_member_at_another_relative_path_fails() {
    let mut placement = complete();
    placement.trees.insert("lib/jna".to_owned(), "out/jna".to_owned());
    let message = error(&placement);
    assert!(
        message.contains("and the tree at 'lib/jna' holds out/jna/darwin/libjnidispatch.jnilib"),
        "{message}"
    );
}

#[test]
fn a_reused_jar_from_the_remainder_fails() {
    let mut placement = complete();
    placement.files.insert(
        "plugins/Kotlin/lib/modules/intellij.kotlin.base.jar".to_owned(),
        "out/remainder/lib/modules/intellij.kotlin.base.jar".to_owned(),
    );
    let message = error(&placement);
    assert!(
        message.contains(
            "'plugins/Kotlin/lib/modules/intellij.kotlin.base.jar' comes from out/base.jar, and the placement states out/remainder/lib/modules/intellij.kotlin.base.jar"
        ),
        "{message}"
    );
}

#[test]
fn a_link_outside_a_root_fails() {
    let mut placement = complete();
    placement.trees.remove("plugins/Kotlin/kotlinc");
    let message = error(&placement);
    assert!(
        message.contains("'plugins/Kotlin/kotlinc/current' is a link outside a placed directory"),
        "{message}"
    );
}

#[test]
fn an_empty_directory_fails() {
    let mut empty = platform();
    empty.entries.push(directory_entry("lib/empty", 0o755));
    let plugin = plugin();
    let message = format!("{:#}", check_placement(&[&empty, &plugin], &complete()).unwrap_err());
    assert!(message.contains("'lib/empty' is an empty directory"), "{message}");
}

#[test]
fn an_unused_root_fails() {
    let mut placement = complete();
    placement.trees.insert("lib/skiko".to_owned(), "out/skiko/native".to_owned());
    let message = error(&placement);
    assert!(
        message.contains("the placement links 'lib/skiko', and no component manifest names an entry there"),
        "{message}"
    );
}

/// The placement of an `ij_plugin` component names the source of its content module jar, and the manifest names the
/// destination. The directory of that jar holds no other placed file.
#[test]
fn a_file_placed_by_its_source_passes() {
    let manifest = with_entries(
        test_manifest("intellij.cron"),
        vec![
            directory_entry("plugins/cron/lib/modules", 0o755),
            sourced_entry("plugins/cron/lib/cron.jar", "out/cron.jar"),
            sourced_entry("plugins/cron/lib/modules/intellij.cron.a.jar", "out/a/intellij.cron.a.jar"),
        ],
    );
    let mut sourced = placement(&[("plugins/cron/lib/cron.jar", "out/cron.jar")], &[], &[]);
    sourced.sources = vec!["out/a/intellij.cron.a.jar".to_owned()];
    check_placement(&[&manifest], &sourced).expect("the source places the jar");

    // The bridge names every content module jar, and the layout or a mode refusal can leave one out of the manifest.
    let mut unused = sourced.clone();
    unused.sources.push("out/b/intellij.cron.b.jar".to_owned());
    check_placement(&[&manifest], &unused).expect("a placed source of no manifest entry");

    let second = with_entries(
        test_manifest("intellij.other"),
        vec![
            directory_entry("plugins/other/lib/modules", 0o755),
            sourced_entry("plugins/other/lib/modules/intellij.cron.a.jar", "out/a/intellij.cron.a.jar"),
        ],
    );
    check_placement(&[&manifest, &second], &sourced).expect("two components share one placed source");

    let mut twice = manifest;
    twice
        .entries
        .push(sourced_entry("plugins/cron/lib/modules/copy.jar", "out/a/intellij.cron.a.jar"));
    let expected = "the component 'intellij.cron' places 2 files from the placed source out/a/intellij.cron.a.jar";
    let message = check_placement(&[&twice], &sourced).expect_err("two entries of one source");
    assert!(format!("{message:#}").contains(expected), "{message:#}");
    // A second component that places the same source once gives no allowance to the first one.
    let message = check_placement(&[&twice, &second], &sourced).expect_err("two entries of one source in one component");
    assert!(format!("{message:#}").contains(expected), "{message:#}");

    let executable = with_entries(
        test_manifest("intellij.cron"),
        vec![
            sourced_entry("plugins/cron/lib/cron.jar", "out/cron.jar"),
            file_with_mode(
                "plugins/cron/lib/modules/intellij.cron.a.jar",
                "out/a/intellij.cron.a.jar",
                true,
                None,
            ),
        ],
    );
    let message = check_placement(&[&executable], &sourced).expect_err("an executable sourced file");
    assert!(
        format!("{message:#}").contains("comes from the placed source out/a/intellij.cron.a.jar, and it states a mode"),
        "{message:#}"
    );
}

#[test]
fn a_link_of_an_unpacked_archive_is_a_placed_file() {
    let runtime = with_entries(
        test_manifest("platform_assets"),
        vec![
            sourced_entry("jbr/legal/java.base/LICENSE", "external/jbr/legal/java.base/LICENSE"),
            link_entry("jbr/legal/java.desktop/LICENSE", "../java.base/LICENSE"),
        ],
    );
    let placed = placement(
        &[
            ("jbr/legal/java.base/LICENSE", "external/jbr/legal/java.base/LICENSE"),
            ("jbr/legal/java.desktop/LICENSE", "external/jbr/legal/java.desktop/LICENSE"),
        ],
        &[],
        &[],
    );
    check_placement(&[&runtime], &placed).unwrap();
    let executable = placement(
        &[
            ("jbr/legal/java.base/LICENSE", "external/jbr/legal/java.base/LICENSE"),
            ("jbr/legal/java.desktop/LICENSE", "external/jbr/legal/java.desktop/LICENSE"),
        ],
        &[],
        &["jbr/legal/java.desktop/LICENSE"],
    );
    let message = format!("{:#}", check_placement(&[&runtime], &executable).unwrap_err());
    assert!(
        message.contains("'jbr/legal/java.desktop/LICENSE' is a link, and the placement marks it executable"),
        "{message}"
    );
}
