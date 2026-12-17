// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::path::Path;

use testkit::{TempDir, read_text, require_error, write_file};

use crate::test_support::write_pool;
use crate::update::repository::{check_old_repository, write_repository};

const BUILD: &str = "271.SNAPSHOT";

#[test]
fn write_repository_replaces_the_old_repository() {
    let directory = TempDir::new();
    let pool = write_pool(directory.path());
    let repository = directory.path().join("repo/plugins");
    write_file(repository.join("stale.zip"), "old");
    write_file(directory.path().join("repo/plugins.update-ide-tmp-1"), "a leftover");
    write_file(directory.path().join("repo/plugins.tmp-2026/a.txt"), "a neighbour");
    let plugins_xml_file = write_repository(&repository, &[pool], BUILD).unwrap();
    assert_eq!(plugins_xml_file, repository.join("plugins.xml"));
    assert!(!repository.join("stale.zip").exists());
    assert!(!directory.path().join("repo/plugins.update-ide-tmp-1").exists());
    assert_eq!(read_text(directory.path().join("repo/plugins.tmp-2026/a.txt")), "a neighbour");
    let size = fs::metadata(repository.join("tool.zip")).unwrap().len();
    let text = read_text(&plugins_xml_file);
    assert!(text.contains(&format!("<idea-plugin size=\"{size}\">")), "{text}");
    assert!(text.contains("<download-url>tool.zip</download-url>"), "{text}");
    let mut names: Vec<String> = fs::read_dir(directory.path().join("repo"))
        .unwrap()
        .map(|entry| entry.unwrap().file_name().to_string_lossy().into_owned())
        .collect();
    names.sort();
    assert_eq!(names, ["plugins", "plugins.tmp-2026"]);
    assert!(Path::new(&repository).is_dir());
}

/// The updater removes the old repository. So a `--repository` that names another directory must fail before it.
#[test]
fn a_directory_that_is_not_a_plugin_repository_is_refused() {
    let directory = TempDir::new();
    let repository = directory.path().join("plugins");
    check_old_repository(&repository).unwrap();
    write_file(repository.join("plugins.xml"), "<plugin-repository/>");
    write_file(repository.join("a.zip"), "zip");
    check_old_repository(&repository).unwrap();
    write_file(repository.join(".DS_Store"), "Finder");
    check_old_repository(&repository).unwrap();
    write_file(repository.join("notes.txt"), "user data");
    require_error(
        check_old_repository(&repository),
        "holds notes.txt, which is not a file of a plugin repository",
    );
    let pool = write_pool(directory.path());
    require_error(write_repository(&repository, &[pool], BUILD), "holds notes.txt");
    assert_eq!(read_text(repository.join("notes.txt")), "user data");
}
