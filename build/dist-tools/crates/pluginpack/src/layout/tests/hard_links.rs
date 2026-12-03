//! Tests of the hard links of a tar archive.

use super::*;

/// The hard link rule of the tar reader: a hard link is a file with the bytes of its target. The GDB archives have such
/// a link, from `bin/ld.bfd` to `bin/ld`.
#[test]
fn a_hard_link_becomes_a_copy_of_its_target() {
    let [ld, ld_bfd] = ld_and_hard_link(0o755);
    let written = write_tar_payload(&[
        ld,
        ld_bfd,
        tar_hard_link("./x/bin/ld", "./bin/ld", 0o755),
        tar_file("bin/gdb", "gdb", 0o755),
    ]);
    for name in ["payload/bin/ld", "payload/bin/ld.bfd", "payload/x/bin/ld"] {
        assert_content(&written.output.join(name), "ld");
        assert_mode(&written.output.join(name), 0o755);
    }
    assert_content(&written.output.join("payload/bin/gdb"), "gdb");
    assert!(
        written
            .inventory
            .iter()
            .any(|entry| entry.relative_path == "payload/bin/ld.bfd" && entry.entry_type == filemeta::EntryType::File),
        "the inventory misses the hard link as a file"
    );
}

#[test]
fn a_hard_link_to_a_hard_link_reads_the_first_file() {
    let [ld, ld_bfd] = ld_and_hard_link(0o755);
    let written = write_tar_payload(&[ld, ld_bfd, tar_hard_link("bin/ld.gold", "bin/ld.bfd", 0o755)]);
    assert_content(&written.output.join("payload/bin/ld.gold"), "ld");
    assert_mode(&written.output.join("payload/bin/ld.gold"), 0o755);
}

#[test]
fn a_hard_link_without_a_file_target_fails() {
    let root = temp();
    let recipe = layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new())));
    let missing = root.path().join("missing.tar.gz");
    write_tar_gz(&missing, &[tar_hard_link("bin/ld.bfd", "bin/ld", 0o755)]);
    expect_write_failure(
        &recipe,
        &archive_catalogue(&missing),
        r#"hard link target "bin/ld" is not a file of"#,
    );
    let directory = root.path().join("directory.tar.gz");
    write_tar_gz(
        &directory,
        &[tar_directory("bin/", 0o755), tar_hard_link("bin/ld.bfd", "bin/", 0o755)],
    );
    expect_write_failure(
        &recipe,
        &archive_catalogue(&directory),
        r#"hard link target "bin" is not a file of"#,
    );
    let unsafe_archive = root.path().join("unsafe.tar.gz");
    write_tar_gz(&unsafe_archive, &[tar_hard_link("bin/ld.bfd", "../outside", 0o755)]);
    expect_write_failure(&recipe, &archive_catalogue(&unsafe_archive), "has the unsafe target");
}

#[test]
fn a_hard_link_keeps_its_bytes_when_the_includes_drop_its_target() {
    let root = temp();
    let archive = gdb_archive(root.path(), &ld_and_hard_link(0o644));
    let transform = LayoutTransform {
        includes: strings(&["!bin/ld"]),
        executables: strings(&["bin/*"]),
        ..archive_tree(0, Vec::new())
    };
    let written = write_execution(&layout_tree_recipe("payload", one_archive(transform)), &archive_catalogue(&archive));
    assert_content(&written.output.join("payload/bin/ld.bfd"), "ld");
    assert_mode(&written.output.join("payload/bin/ld.bfd"), 0o755);
    require_absent(written.output.join("payload/bin/ld"));
}

#[test]
fn a_single_visit_reads_the_target_from_the_archive_again() {
    let root = temp();
    let archive = gdb_archive(root.path(), &ld_and_hard_link(0o755));
    let mut reader = LayoutArchive::Tar {
        file: archive,
        hard_link_targets: None,
    };
    let mut kinds = Vec::new();
    reader
        .visit(&mut |entry| {
            kinds.push(entry.kind);
            if entry.name == "bin/ld.bfd" {
                assert_eq!(entry.content()?, b"ld");
            }
            Ok(())
        })
        .unwrap();
    assert_eq!(kinds, [EntryKind::File, EntryKind::File]);
    let LayoutArchive::Tar { hard_link_targets, .. } = &reader else {
        unreachable!()
    };
    assert!(
        hard_link_targets.as_ref().is_some_and(|targets| targets.contains("bin/ld")),
        "the visit recorded {hard_link_targets:?}"
    );
}

/// The layout of the binutils links in the Linux GDB archive. A transform without mappings visits the archive once, so
/// the first link that it writes finds a target before it, and a later link finds a target that comes after that link.
#[test]
fn a_single_visit_keeps_the_targets_before_and_after_the_first_link() {
    let root = temp();
    let archive = root.path().join("gdb.tar.gz");
    write_tar_gz(
        &archive,
        &[
            tar_file("bin/nm", "nm", 0o755),
            tar_file("bin/ld", "ld", 0o755),
            tar_hard_link("bin/ld.bfd", "bin/ld", 0o755),
            tar_file("bin/objcopy", "objcopy", 0o755),
            tar_hard_link("x/bin/nm", "bin/nm", 0o755),
            tar_hard_link("x/bin/ld.bfd", "bin/ld.bfd", 0o755),
            tar_hard_link("x/bin/objcopy", "bin/objcopy", 0o755),
        ],
    );
    let written = write_execution(
        &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
        &archive_catalogue(&archive),
    );
    for (name, content) in [
        ("payload/bin/ld.bfd", "ld"),
        ("payload/x/bin/nm", "nm"),
        ("payload/x/bin/ld.bfd", "ld"),
        ("payload/x/bin/objcopy", "objcopy"),
    ] {
        assert_content(&written.output.join(name), content);
    }
}
