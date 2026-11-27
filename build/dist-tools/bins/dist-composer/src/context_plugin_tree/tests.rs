// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::path::Path;

use component::manifest::ComponentManifest;
use testkit::{TempDir, read_text, write_file};

use super::copy_tree;
use crate::test_support::*;

/// The sources of the plugin `cron` below `bazel-out` of `directory`.
fn sources(directory: &Path) -> String {
    let out = directory.join("bazel-out");
    for (name, text) in [
        ("cron.jar", "main"),
        ("a.jar", "a"),
        ("run.sh", "#!/bin/sh\n"),
        ("tool", "tool"),
        ("launcher", "l"),
    ] {
        write_file(out.join(name), text);
    }
    out.to_str().unwrap().to_owned()
}

/// The plugin `cron`: its `lib/` holds the jars and two native files, and `bin/` holds a launcher and a link.
fn cron(out: &str) -> ComponentManifest {
    with_entries(
        test_manifest("intellij.cron"),
        vec![
            directory_entry("plugins/cron/lib", 0o755),
            sourced_entry("plugins/cron/lib/cron.jar", &format!("{out}/cron.jar")),
            sourced_entry("plugins/cron/lib/modules/intellij.cron.a.jar", &format!("{out}/a.jar")),
            file_with_mode("plugins/cron/lib/native/run.sh", &format!("{out}/run.sh"), true, None),
            file_with_mode("plugins/cron/lib/native/tool", &format!("{out}/tool"), false, Some(0o750)),
            file_with_mode("plugins/cron/bin/launcher", &format!("{out}/launcher"), true, None),
            link_entry("plugins/cron/bin/current", "launcher"),
        ],
    )
}

fn empty_tree(directory: &TempDir, name: &str) -> std::path::PathBuf {
    let tree = directory.path().join(name);
    fs::create_dir(&tree).unwrap();
    tree
}

/// The tree holds the files below the prefix, and the rule links the other files of the plugin directory.
#[test]
fn the_tree_holds_each_file_below_the_prefix() {
    let directory = TempDir::new();
    let out = sources(directory.path());
    let tree = empty_tree(&directory, "tree");
    copy_tree(&tree, "plugins/cron/lib", &cron(&out)).expect("the tree");
    assert_eq!(read_text(tree.join("cron.jar")), "main");
    assert_eq!(read_text(tree.join("modules/intellij.cron.a.jar")), "a");
    assert_eq!(read_text(tree.join("native/run.sh")), "#!/bin/sh\n");
    let mut names: Vec<String> = fs::read_dir(&tree)
        .unwrap()
        .map(|entry| entry.unwrap().file_name().into_string().unwrap())
        .collect();
    names.sort();
    assert_eq!(
        names,
        ["cron.jar", "modules", "native"],
        "an entry outside the prefix reached the tree"
    );
    #[cfg(unix)]
    {
        let mode = |relative: &str| testkit::permission_bits(&fs::metadata(tree.join(relative)).unwrap());
        assert_eq!(mode("cron.jar"), 0o644);
        assert_eq!(mode("native/run.sh"), 0o755);
        assert_eq!(mode("native/tool"), 0o755, "an executable exact mode gives 0755");
        assert_eq!(mode("modules"), 0o755);
    }
}

/// A Bazel sandbox stages each input as a link, so the copy takes the bytes of the file that the link names.
#[cfg(unix)]
#[test]
fn the_tree_copies_the_file_of_a_staging_link() {
    let directory = TempDir::new();
    let out = sources(directory.path());
    let staged = directory.path().join("staged.jar");
    testkit::file_symlink(format!("{out}/a.jar"), &staged);
    let manifest = with_entries(
        test_manifest("intellij.cron"),
        vec![sourced_entry("plugins/cron/lib/a.jar", staged.to_str().unwrap())],
    );
    let tree = empty_tree(&directory, "tree");
    copy_tree(&tree, "plugins/cron/lib", &manifest).expect("the tree");
    let copy = tree.join("a.jar");
    assert!(fs::symlink_metadata(&copy).unwrap().is_file(), "the copy is a regular file");
    assert_eq!(read_text(&copy), "a");
}

#[test]
fn the_tree_refuses_what_it_cannot_place() {
    let directory = TempDir::new();
    let out = sources(directory.path());
    let outside = with_entries(
        test_manifest("intellij.cron"),
        vec![
            sourced_entry("plugins/cron/lib/a.jar", &format!("{out}/a.jar")),
            sourced_entry("plugins/other/lib/a.jar", &format!("{out}/a.jar")),
        ],
    );
    let link = with_entries(
        test_manifest("intellij.cron"),
        vec![
            sourced_entry("plugins/cron/lib/a.jar", &format!("{out}/a.jar")),
            link_entry("plugins/cron/lib/current", "a.jar"),
        ],
    );
    let no_file = with_entries(
        test_manifest("intellij.cron"),
        vec![
            directory_entry("plugins/cron/lib", 0o755),
            sourced_entry("plugins/cron/bin/launcher", &format!("{out}/launcher")),
        ],
    );
    let cron = cron(&out);
    for (name, prefix, manifest, want) in [
        (
            "an entry outside",
            "plugins/cron/lib",
            &outside,
            "places 'plugins/other/lib/a.jar', which is not below plugins/cron",
        ),
        (
            "a link below the prefix",
            "plugins/cron/lib",
            &link,
            "places the link 'plugins/cron/lib/current'",
        ),
        (
            "no file below the prefix",
            "plugins/cron/lib",
            &no_file,
            "places no file below plugins/cron/lib",
        ),
        (
            "the plugin directory",
            "plugins/cron",
            &cron,
            "must be `plugins/<directory>/<path>`",
        ),
        ("no plugins prefix", "cron/lib", &cron, "must be `plugins/<directory>/<path>`"),
        (
            "a parent element",
            "plugins/cron/../lib",
            &cron,
            "must be `plugins/<directory>/<path>`",
        ),
    ] {
        let tree = empty_tree(&directory, &format!("tree-{}", name.replace(' ', "-")));
        let error = copy_tree(&tree, prefix, manifest).expect_err(name);
        assert!(format!("{error:#}").contains(want), "{name}: {error:#}");
        assert_eq!(fs::read_dir(&tree).unwrap().count(), 0, "{name}: the tree got an entry");
    }

    let tree = directory.path().join("full");
    write_file(tree.join("left.txt"), "x");
    let error = copy_tree(&tree, "plugins/cron/lib", &cron).expect_err("a full tree");
    assert!(format!("{error:#}").contains("is not empty"), "{error:#}");
}
