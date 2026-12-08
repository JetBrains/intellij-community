//! Tests of the archive sources of a layout: the mappings, the modes, the links and the archive formats.

use super::*;

/// The shape of the native helper plans: a mapping strips two components, and an executable pattern names the entry
/// before the mapping.
#[test]
fn archive_mapping_strips_two_components() {
    let root = temp();
    let archive = root.path().join("assets.tar.gz");
    write_tar_gz(
        &archive,
        &[
            tar_file("linux/arm64/intellij-rust-native-helper", "arm64", 0o644),
            tar_file("linux/x64/intellij-rust-native-helper", "x64", 0o644),
            tar_file("linux/x64/lib/libhelper.so", "library", 0o644),
        ],
    );
    let transform = LayoutTransform {
        executables: vec!["linux/x64/intellij-rust-native-helper".to_owned()],
        ..archive_tree(0, vec![mapping("linux/x64/**", 2, "")])
    };
    let written = write_execution(&layout_tree_recipe("payload", one_archive(transform)), &archive_catalogue(&archive));
    assert_content(&written.output.join("payload/intellij-rust-native-helper"), "x64");
    assert_mode(&written.output.join("payload/intellij-rust-native-helper"), 0o755);
    assert_content(&written.output.join("payload/lib/libhelper.so"), "library");
    assert_mode(&written.output.join("payload/lib/libhelper.so"), 0o644);
    require_absent(written.output.join("payload/linux"));
}

/// The reader of a `.tar.gz` reads only the first gzip member, as the Kotlin reader did. The first member here holds a
/// tar without the end-of-archive blocks. So a reader of every member would also find the entry of the second member.
#[test]
fn tar_gz_reads_only_the_first_gzip_member() {
    let tar_member = |name: &str, content: &[u8], end_blocks: bool| {
        let mut builder = tar::Builder::new(Vec::new());
        let mut header = tar::Header::new_ustar();
        header.set_path(name).unwrap();
        header.set_mode(0o644);
        header.set_mtime(0);
        header.set_size(content.len() as u64);
        header.set_cksum();
        builder.append(&header, content).unwrap();
        let mut data = builder.into_inner().unwrap();
        if !end_blocks {
            data.truncate(data.len() - 1024);
        }
        let mut encoder = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::default());
        encoder.write_all(&data).unwrap();
        encoder.finish().unwrap()
    };
    let root = temp();
    let archive = root.path().join("assets.tar.gz");
    let mut data = tar_member("first.txt", b"first", false);
    data.extend(tar_member("second.txt", b"second", true));
    write_file(&archive, &data);
    let written = write_execution(
        &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
        &archive_catalogue(&archive),
    );
    assert_content(&written.output.join("payload/first.txt"), "first");
    require_absent(written.output.join("payload/second.txt"));
}

/// One case per executor case of `LayoutAssetPreparationTest`, under the same name.
#[test]
fn archive_mappings_select_the_first_matching_candidate_and_preserve_the_file_mode() {
    let root = temp();
    let archive = root.path().join("assets.tar.gz");
    write_tar_gz(
        &archive,
        &[
            tar_file("fallback/bin/tool", "fallback", 0o644),
            tar_file("candidate/bin/tool", "selected", 0o751),
        ],
    );
    let layout = one_archive(archive_tree(0, vec![mapping("candidate/**", 1, ""), mapping("", 0, "")]));
    let written = write_execution(&layout_tree_recipe("payload", layout), &archive_catalogue(&archive));
    assert_content(&written.output.join("payload/bin/tool"), "selected");
    assert_mode(&written.output.join("payload/bin/tool"), 0o755);
    require_absent(written.output.join("payload/fallback"));
}

#[test]
fn archive_modes_keep_only_the_executable_bit() {
    let root = temp();
    let archive = root.path().join("assets.tar.gz");
    write_tar_gz(
        &archive,
        &[tar_file("data.txt", "data", 0o664), tar_file("bin/tool", "tool", 0o751)],
    );
    let written = write_execution(
        &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
        &archive_catalogue(&archive),
    );
    assert_mode(&written.output.join("payload/data.txt"), 0o644);
    assert_mode(&written.output.join("payload/bin/tool"), 0o755);
}

#[test]
fn archive_links_remain_links_and_cannot_escape_the_prepared_tree() {
    let root = temp();
    let safe = root.path().join("safe.tar.gz");
    write_tar_gz(&safe, &[tar_file("bin/tool", "tool", 0o755), tar_link("bin/current", "tool")]);
    let recipe = layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new())));
    let written = write_execution(&recipe, &archive_catalogue(&safe));
    assert_link(&written.output.join("payload/bin/current"), "tool");
    assert!(
        written
            .inventory
            .iter()
            .any(|entry| entry.relative_path == "payload/bin/current" && entry.entry_type == filemeta::EntryType::Symlink),
        "the inventory misses the link"
    );
    let unsafe_archive = root.path().join("unsafe-link.tar.gz");
    write_tar_gz(&unsafe_archive, &[tar_link("bin/current", "../../outside")]);
    expect_write_failure(&recipe, &archive_catalogue(&unsafe_archive), "escapes its tree");
}

#[test]
fn zip_zstd_archives_supply_selected_terminal_files() {
    let root = temp();
    let archive = root.path().join("terminal.zip.zst");
    write_zstd(
        &archive,
        &zip_bytes(&[
            unix_zip_entry("linux-x64/libghostty.so", "native", 0o755, 3),
            zip_link("linux-x64/libghostty.so.1", "libghostty.so", 3),
            unix_zip_entry("darwin-aarch64/libghostty.dylib", "other", 0o755, 3),
        ]),
    );
    let layout = one_archive(archive_tree(0, vec![mapping("linux-x64/**", 1, "")]));
    let written = write_execution(&layout_tree_recipe("terminal", layout), &archive_catalogue(&archive));
    assert_content(&written.output.join("terminal/libghostty.so"), "native");
    assert_mode(&written.output.join("terminal/libghostty.so"), 0o644);
    assert_content(&written.output.join("terminal/libghostty.so.1"), "libghostty.so");
    assert_mode(&written.output.join("terminal/libghostty.so.1"), 0o644);
    require_absent(written.output.join("terminal/libghostty.dylib"));
}

#[test]
fn archive_preparation_accepts_a_bazel_transport_link() {
    let root = temp();
    let (recipe, catalogue) = transported_archive(root.path(), "assets.zip");
    let written = write_execution(&recipe, &catalogue);
    assert_content(&written.output.join("payload/payload.txt"), "payload");
}

#[test]
fn archive_preparation_rejects_a_mismatched_transport_path() {
    let root = temp();
    let (recipe, catalogue) = transported_archive(root.path(), "other.zip");
    expect_write_failure(&recipe, &catalogue, "path conflicts");
}

#[test]
fn unsafe_archive_paths_fail_before_writing_outside_the_prepared_tree() {
    let root = temp();
    let archive = root.path().join("unsafe.zip");
    write_zip(&archive, &[zip_entry("../outside", "bad")]);
    expect_write_failure(
        &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
        &archive_catalogue(&archive),
        "unsafe archive path",
    );
    require_absent(root.path().join("outside"));
}

/// The zip creator rule, the streamed `.zip.zst` flattening, the link target spelling, and the duplicate policy of
/// each reader.
#[test]
fn a_tar_link_target_loses_its_trailing_and_repeated_slashes() {
    let root = temp();
    let archive = root.path().join("assets.tar.gz");
    write_tar_gz(
        &archive,
        &[
            tar_file("bin/tool", "tool", 0o755),
            tar_link("bin/current", "tool/"),
            tar_link("bin/latest", ".//tool"),
        ],
    );
    let written = write_execution(
        &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
        &archive_catalogue(&archive),
    );
    assert_link(&written.output.join("payload/bin/current"), "tool");
    assert_link(&written.output.join("payload/bin/latest"), "./tool");
}

#[test]
fn a_unix_creator_carries_modes_and_a_relative_link() {
    for creator in [3, 19] {
        let root = temp();
        let archive = root.path().join("assets.zip");
        write_zip(
            &archive,
            &[
                unix_zip_entry("bin/", "", 0o775, creator),
                unix_zip_entry("bin/tool", "tool", 0o775, creator),
                unix_zip_entry("data.txt", "data", 0o664, creator),
                zip_link("bin/current", "tool", creator),
            ],
        );
        let written = write_execution(
            &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
            &archive_catalogue(&archive),
        );
        assert_mode(&written.output.join("payload/bin"), 0o755);
        assert_mode(&written.output.join("payload/bin/tool"), 0o755);
        assert_mode(&written.output.join("payload/data.txt"), 0o644);
        assert_link(&written.output.join("payload/bin/current"), "tool");
    }
}

#[test]
fn a_non_unix_creator_carries_no_mode_and_no_link() {
    let root = temp();
    let archive = root.path().join("assets.zip");
    write_zip(
        &archive,
        &[unix_zip_entry("bin/tool", "tool", 0o755, 10), zip_link("bin/current", "tool", 10)],
    );
    let written = write_execution(
        &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
        &archive_catalogue(&archive),
    );
    assert_mode(&written.output.join("payload/bin/tool"), 0o644);
    assert_content(&written.output.join("payload/bin/current"), "tool");
    assert_mode(&written.output.join("payload/bin/current"), 0o644);
}

#[test]
fn a_zip_keeps_the_first_entry_of_a_shared_destination() {
    let root = temp();
    let archive = root.path().join("assets.zip");
    write_zip(&archive, &[zip_entry("a/x", "first"), zip_entry("b/x", "second")]);
    let written = write_execution(
        &layout_tree_recipe("payload", one_archive(archive_tree(1, Vec::new()))),
        &archive_catalogue(&archive),
    );
    assert_content(&written.output.join("payload/x"), "first");
}

/// Two central-directory records with one name. The `zip` crate keeps only the last record of a name, and the former
/// reader wrote the first. No real input repeats a name, so the packer refuses the archive.
#[test]
fn a_zip_that_repeats_an_entry_name_fails() {
    for name in ["assets.zip", "assets.zip.zst"] {
        let root = temp();
        let archive = root.path().join(name);
        let bytes = zip_bytes(&[zip_entry("x", "first"), zip_entry("x", "second")]);
        if name.ends_with(".zst") {
            write_zstd(&archive, &bytes);
        } else {
            write_file(&archive, &bytes);
        }
        expect_write_failure(
            &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
            &archive_catalogue(&archive),
            "repeats the entry name \"x\"",
        );
    }
}

#[test]
fn a_zip_zstd_archive_fails_on_a_shared_destination() {
    let root = temp();
    let archive = root.path().join("assets.zip.zst");
    write_zstd(&archive, &zip_bytes(&[zip_entry("a/x", "first"), zip_entry("b/x", "second")]));
    expect_write_failure(
        &layout_tree_recipe("payload", one_archive(archive_tree(1, Vec::new()))),
        &archive_catalogue(&archive),
        "duplicate archive destination",
    );
}

#[test]
fn a_zip_zstd_archive_refuses_data_after_its_frame() {
    let root = temp();
    let archive = root.path().join("assets.zip.zst");
    write_zstd(&archive, &zip_bytes(&[zip_entry("x", "x")]));
    let mut data = read_bytes(&archive);
    data.extend_from_slice(&data.clone());
    write_file(&archive, &data);
    expect_write_failure(
        &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
        &archive_catalogue(&archive),
        "data after its zstd frame",
    );
}

#[test]
fn a_strip_count_drops_the_entries_above_it() {
    let root = temp();
    let archive = root.path().join("jcef.tar.gz");
    write_tar_gz(
        &archive,
        &[
            tar_directory("jcef/", 0o755),
            tar_directory("jcef/lib/", 0o755),
            tar_file("jcef/lib/libcef.so", "cef", 0o644),
        ],
    );
    let written = write_execution(
        &layout_tree_recipe("", one_archive(archive_tree(1, Vec::new()))),
        &archive_catalogue(&archive),
    );
    assert_content(&written.output.join("lib/libcef.so"), "cef");
    require_absent(written.output.join("jcef"));
    assert_eq!(written.inventory.len(), 2, "{:?}", written.inventory);
}

#[test]
fn a_tar_of_the_current_directory_loses_its_dot_root_and_dot_slash_prefixes() {
    let written = write_tar_payload(&[
        tar_directory("./", 0o755),
        tar_directory("./bin/", 0o755),
        tar_file("./bin/gdb", "gdb", 0o755),
        tar_file("././share/doc.txt", "doc", 0o644),
    ]);
    assert_content(&written.output.join("payload/bin/gdb"), "gdb");
    assert_content(&written.output.join("payload/share/doc.txt"), "doc");
    assert_eq!(written.inventory.len(), 5, "{:?}", written.inventory);
}

/// The Go reader also read `.tgz`. No plan input has that suffix, so the name is refused like any other.
#[test]
fn an_unsupported_archive_name_fails() {
    for name in ["assets.7z", "assets.tgz"] {
        let root = temp();
        let archive = root.path().join(name);
        write_file(&archive, b"not an archive");
        expect_write_failure(
            &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
            &archive_catalogue(&archive),
            "unsupported layout archive",
        );
    }
}

/// Two archive entries spell one name in two ways. The names conflict on every file system, and the check runs before
/// the first write.
#[test]
fn two_spellings_of_one_archive_name_fail_before_the_first_write() {
    let root = temp();
    let archive = root.path().join("assets.zip");
    write_zip(&archive, &[zip_entry("bin/Tool", "upper"), zip_entry("bin/tool", "lower")]);
    let execution = plan(
        &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
        &archive_catalogue(&archive),
    )
    .unwrap();
    let (output, inventory) = (root.path().join("output"), root.path().join("inventory.json"));
    let error = execution.write(&output, &inventory).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        r#"conflicting output destinations "payload/bin/Tool" and "payload/bin/tool""#
    );
    assert_no_outputs(&output, &inventory);
}

/// The shape of the `kotlinc` tree: an archive with links to a directory and to a file. The record holds the inventory
/// bytes of the former packer, which wrote the tree into a scratch directory and copied it.
#[test]
fn an_archive_tree_with_a_directory_link_keeps_its_inventory_bytes() {
    let root = temp();
    let archive = root.path().join("kotlinc.zip");
    write_zip(
        &archive,
        &[
            unix_zip_entry("kotlinc/", "", 0o755, 3),
            unix_zip_entry("kotlinc/bin/", "", 0o755, 3),
            unix_zip_entry("kotlinc/bin/kotlinc", "#!/bin/sh", 0o755, 3),
            zip_link("kotlinc/bin/lib", "../lib", 3),
            zip_link("kotlinc/current", "lib", 3),
            unix_zip_entry("kotlinc/lib/", "", 0o755, 3),
            unix_zip_entry("kotlinc/lib/kotlin-stdlib.jar", "stdlib", 0o644, 3),
            zip_link("kotlinc/lib/stdlib.jar", "kotlin-stdlib.jar", 3),
            unix_zip_entry("kotlinc/license/README.txt", "readme", 0o644, 3),
        ],
    );
    let written = write_execution(
        &layout_tree_recipe("kotlinc", one_archive(archive_tree(1, Vec::new()))),
        &archive_catalogue(&archive),
    );
    assert_link(&written.output.join("kotlinc/current"), "lib");
    assert_content(&written.output.join("kotlinc/current/kotlin-stdlib.jar"), "stdlib");
    let inventory = read_bytes(written.output.parent().unwrap().join("inventory.json"));
    let want = [
        r#"{"relativePath":"kotlinc","type":"directory","size":0,"mode":493,"executable":false}"#,
        r#"{"relativePath":"kotlinc/bin","type":"directory","size":0,"mode":493,"executable":false}"#,
        r#"{"relativePath":"kotlinc/bin/kotlinc","type":"file","hash":5108921881435804409,"size":9,"mode":493,"executable":true}"#,
        r#"{"relativePath":"kotlinc/bin/lib","type":"symlink","hash":-7418996407736896717,"size":0,"mode":0,"executable":false,"symlinkTarget":"../lib"}"#,
        r#"{"relativePath":"kotlinc/current","type":"symlink","hash":-2846974879997547712,"size":0,"mode":0,"executable":false,"symlinkTarget":"lib"}"#,
        r#"{"relativePath":"kotlinc/lib","type":"directory","size":0,"mode":493,"executable":false}"#,
        r#"{"relativePath":"kotlinc/lib/kotlin-stdlib.jar","type":"file","hash":4992520736966536147,"size":6,"mode":420,"executable":false}"#,
        r#"{"relativePath":"kotlinc/lib/stdlib.jar","type":"symlink","hash":757595808864697555,"size":0,"mode":0,"executable":false,"symlinkTarget":"kotlin-stdlib.jar"}"#,
        r#"{"relativePath":"kotlinc/license","type":"directory","size":0,"mode":493,"executable":false}"#,
        r#"{"relativePath":"kotlinc/license/README.txt","type":"file","hash":-3151966577964225959,"size":6,"mode":420,"executable":false}"#,
    ];
    assert_eq!(text(&inventory), format!("{{\"entries\":[{}]}}\n", want.join(",")));
}
