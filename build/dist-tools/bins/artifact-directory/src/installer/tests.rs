// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::{TempDir, directory_symlink, file_symlink, read_text, require_absent, write_file};

use crate::installer::{read_build_number, write_artifact_directory, write_marketplace_platform_build};

#[test]
fn read_build_number_trims_whitespace_and_rejects_empty_file() {
    let temporary = TempDir::new();
    let padded = temporary.path().join("padded.txt");
    write_file(&padded, "  271.4574 \r\n");
    assert_eq!(read_build_number(&padded).unwrap(), "271.4574");

    for (name, content) in [("empty", ""), ("whitespace", " \t\n\r\n")] {
        let file = temporary.path().join(format!("{name}.txt"));
        write_file(&file, content);
        let error = format!("{:#}", read_build_number(&file).unwrap_err());
        assert!(
            error.contains("is empty") && error.contains(&file.display().to_string()),
            "{name}: {error}"
        );
    }

    let missing = temporary.path().join("missing.txt");
    let error = format!("{:#}", read_build_number(&missing).unwrap_err());
    assert!(
        error.contains("cannot read the build number") && error.contains(&missing.display().to_string()),
        "{error}"
    );
}

#[test]
fn the_artifact_directory_holds_the_files_and_the_trees() {
    let temporary = TempDir::new();
    let modules = temporary.path().join("modules.json");
    write_file(&modules, "{}");
    let table = temporary.path().join("table.html");
    write_file(&table, "<html/>");
    let platform = temporary.path().join("platform.artifacts");
    write_file(platform.join("scramble-logs/app.zip"), "platform log");
    write_file(platform.join("internalUtilities.zip"), "utilities");
    let python = temporary.path().join("python.artifacts");
    write_file(python.join("scramble-logs/python.zip"), "python log");
    let out = temporary.path().join("out");

    let files = [
        ("JB-builtinModules.json".to_owned(), modules),
        ("unified-ide-@BUILD_NUMBER@-third-party-libraries.html".to_owned(), table),
    ];
    write_artifact_directory(&out, Some("271.4574"), &files, &[platform, python]).unwrap();
    assert_eq!(read_text(out.join("JB-builtinModules.json")), "{}");
    assert_eq!(read_text(out.join("unified-ide-271.4574-third-party-libraries.html")), "<html/>");
    assert_eq!(read_text(out.join("scramble-logs/app.zip")), "platform log");
    assert_eq!(read_text(out.join("scramble-logs/python.zip")), "python log");
    assert_eq!(read_text(out.join("internalUtilities.zip")), "utilities");
}

#[test]
fn the_artifact_directory_runs_without_a_build_number_when_no_placeholder_is_used() {
    let temporary = TempDir::new();
    let source = temporary.path().join("data.txt");
    write_file(&source, "ok");
    let out = temporary.path().join("out");
    write_artifact_directory(&out, None, &[("data.txt".to_owned(), source.clone())], &[]).unwrap();
    assert_eq!(read_text(out.join("data.txt")), "ok");

    let stamped_out = temporary.path().join("stamped");
    let error = format!(
        "{:#}",
        write_artifact_directory(&stamped_out, None, &[("file-@BUILD_NUMBER@.txt".to_owned(), source)], &[]).unwrap_err()
    );
    assert!(error.contains("--build-number was not given"), "{error}");
    require_absent(&stamped_out);
}

#[test]
fn a_destination_of_two_inputs_is_refused() {
    let temporary = TempDir::new();
    let first = temporary.path().join("first");
    write_file(first.join("scramble-logs/app.zip"), "first");
    let second = temporary.path().join("second");
    write_file(second.join("scramble-logs/app.zip"), "second");
    let out = temporary.path().join("out");
    let error = format!(
        "{:#}",
        write_artifact_directory(&out, Some("271.4574"), &[], &[first, second]).unwrap_err()
    );
    assert!(error.contains("both write the artifact scramble-logs/app.zip"), "{error}");
    require_absent(&out);
}

#[test]
fn an_invalid_file_destination_is_refused() {
    let temporary = TempDir::new();
    let out = temporary.path().join("out");
    let source = temporary.path().join("x");
    write_file(&source, "x");
    write_artifact_directory(&out, Some("271.4574"), &[("../escape".to_owned(), source)], &[]).unwrap_err();
    require_absent(&out);
}

/// A sandbox stages each file of a tree artifact as a link to the file.
#[test]
fn a_linked_file_of_a_tree_is_copied_and_a_link_to_no_file_is_refused() {
    let temporary = TempDir::new();
    let source = temporary.path().join("source");
    write_file(source.join("internalUtilities.zip"), "utilities");
    std::fs::create_dir_all(source.join("dir")).unwrap();

    let staged = temporary.path().join("staged.artifacts");
    std::fs::create_dir_all(staged.join("scramble-logs")).unwrap();
    file_symlink(source.join("internalUtilities.zip"), staged.join("internalUtilities.zip"));
    let out = temporary.path().join("out");
    write_artifact_directory(&out, Some("271.4574"), &[], std::slice::from_ref(&staged)).unwrap();
    let copied = out.join("internalUtilities.zip");
    assert!(
        std::fs::symlink_metadata(&copied).unwrap().file_type().is_file(),
        "{}",
        copied.display()
    );
    assert_eq!(read_text(&copied), "utilities");

    for (name, link) in [("dangling", "missing.zip"), ("directory", "dir")] {
        let tree = temporary.path().join(format!("{name}.artifacts"));
        std::fs::create_dir_all(&tree).unwrap();
        let target = source.join(link);
        if name == "directory" {
            directory_symlink(&target, tree.join("entry"));
        } else {
            file_symlink(&target, tree.join("entry"));
        }
        let out = temporary.path().join(format!("{name}-out"));
        let error = format!("{:#}", write_artifact_directory(&out, Some("271.4574"), &[], &[tree]).unwrap_err());
        assert!(
            error.contains("the artifact entry of") && error.contains("is no regular file"),
            "{name}: {error}"
        );
        require_absent(&out);
    }
}

#[test]
fn marketplace_platform_build_matches_plugin_xml_patcher() {
    let temporary = TempDir::new();
    for (name, build_number, eap, expected) in [
        ("eap_two_part", "271.4574", true, "271.4574\n271.4574.*"),
        ("eap_three_part", "271.4574.12", true, "271.4574\n271.4574.*"),
        ("release_two_part", "271.4574", false, "271.4574\n271.*"),
        ("release_three_part", "271.4574.12", false, "271.4574\n271.*"),
        ("snapshot", "271.SNAPSHOT", true, "271.SNAPSHOT\n271.SNAPSHOT"),
    ] {
        let out = temporary.path().join(name);
        write_marketplace_platform_build(&out, build_number, eap).unwrap();
        assert_eq!(read_text(out.join("platform-build.txt")), expected, "{name}");
    }
}
