//! Tests of the claims, the includes, the executables and the validation of a layout plan.

use super::*;

/// First claim wins, the kind conflict, and the entries order. The former case of mode 0644 on a layout-tree has no
/// port. The typed layout-tree operation has no mode, because no plan file normalizes the modes of a tree.
#[test]
fn the_first_claim_wins_across_assets_and_a_kind_conflict_fails() {
    let root = temp();
    let (first, second) = (root.path().join("first"), root.path().join("second"));
    write_file(first.join("shared.txt"), b"first");
    write_file(second.join("shared.txt"), b"second");
    write_file(second.join("only.txt"), b"only");
    let layout = layout(
        &[Reference::artifact("first"), Reference::artifact("second")],
        vec![layout_asset("", &[0], None), layout_asset("", &[1], None)],
    );
    let catalogue = catalogue(vec![directory_artifact("first", &first), directory_artifact("second", &second)]);
    let written = write_execution(&layout_tree_recipe("overlay", layout.clone()), &catalogue);
    assert_content(&written.output.join("overlay/shared.txt"), "first");
    assert_content(&written.output.join("overlay/only.txt"), "only");
    fs::create_dir(second.join("conflict")).unwrap();
    write_file(first.join("conflict"), b"a file");
    expect_write_failure(&layout_tree_recipe("overlay", layout), &catalogue, "conflicts with a file");
}

#[test]
fn a_layout_tree_reads_no_source_mode() {
    let root = temp();
    let source = root.path().join("source");
    write_file(source.join("bin/tool"), b"tool");
    chmod(&source.join("bin"), 0o775);
    chmod(&source.join("bin/tool"), 0o775);
    let layout = layout(&[Reference::artifact("tree")], vec![layout_asset("", &[0], None)]);
    let written = write_execution(
        &layout_tree_recipe("payload", layout),
        &catalogue(vec![directory_artifact("tree", &source)]),
    );
    // Mode zero declares no executable bit, so the modes of the source change nothing.
    assert_mode(&written.output.join("payload/bin"), 0o755);
    assert_mode(&written.output.join("payload/bin/tool"), 0o644);
}

/// The shape of the Kotlin plugin plans: one archive extracted into jar entries.
#[test]
fn layout_entries_take_the_first_destination_skip_directories_and_refuse_a_link() {
    let root = temp();
    let archive = root.path().join("assets.zip");
    write_zip(
        &archive,
        &[
            unix_zip_entry("a/messages/", "", 0o755, 3),
            zip_entry("a/messages/Bundle.properties", "first"),
            zip_entry("b/messages/Bundle.properties", "second"),
            zip_entry("b/messages/Other.properties", "other"),
        ],
    );
    let recipe = layout_jar_recipe(one_archive(archive_tree(1, Vec::new())));
    let written = write_execution(&recipe, &archive_catalogue(&archive));
    let (names, entries) = read_archive(&written.output.join("lib/layout.jar"));
    assert_eq!(names, ["messages/Bundle.properties", "messages/Other.properties", "__index__"]);
    assert_eq!(text(&entries["messages/Bundle.properties"]), "first");
    let linked = root.path().join("linked.tar.gz");
    write_tar_gz(
        &linked,
        &[
            tar_file("a/messages/Bundle.properties", "first", 0o644),
            tar_link("a/messages/Current.properties", "Bundle.properties"),
        ],
    );
    expect_write_failure(&recipe, &archive_catalogue(&linked), "cannot contain the symbolic link");
}

/// The write puts each byte into its output: a layout tree from a decoded `.zip.zst`, a jar of layout entries and a
/// tree copy leave no other entry beside the output.
#[test]
fn the_parent_of_the_output_holds_only_the_outputs_after_a_write() {
    let inputs = temp();
    write_file(inputs.path().join("source/resource.txt"), b"resource");
    let archive = inputs.path().join("assets.zip.zst");
    write_zstd(
        &archive,
        &zip_bytes(&[zip_entry("bin/tool", "tool"), zip_entry("messages/Bundle.properties", "key")]),
    );
    let tree = layout(
        &[Reference::artifact("tree"), Reference::artifact("archive")],
        vec![
            layout_asset("", &[0], None),
            layout_asset("", &[1], Some(archive_tree(0, Vec::new()))),
        ],
    );
    let mut recipe = layout_tree_recipe("payload", tree);
    recipe.assets.push(Asset::remainder("lib/layout.jar"));
    recipe.operations.push(jar(
        "lib/layout.jar",
        vec![planfile::contract::Source::Layout(layout(
            &[Reference::artifact("archive")],
            vec![layout_asset("", &[0], Some(archive_tree(1, Vec::new())))],
        ))],
    ));
    let catalogue = catalogue(vec![
        directory_artifact("tree", inputs.path().join("source")),
        file_artifact("archive", &archive),
    ]);
    let execution = plan(&recipe, &catalogue).unwrap_or_else(|error| panic!("plan: {error:#}"));
    let root = temp();
    execution
        .write(&root.path().join("plugin"), &root.path().join("inventory.json"))
        .unwrap_or_else(|error| panic!("write: {error:#}"));
    let mut names: Vec<String> = fs::read_dir(root.path())
        .unwrap()
        .map(|entry| entry.unwrap().file_name().to_string_lossy().into_owned())
        .collect();
    names.sort();
    assert_eq!(names, ["inventory.json", "plugin"]);
    assert_content(&root.path().join("plugin/payload/bin/tool"), "tool");
    assert_content(&root.path().join("plugin/payload/resource.txt"), "resource");
    let (entries, _) = read_archive(&root.path().join("plugin/lib/layout.jar"));
    assert_eq!(entries, ["tool", "Bundle.properties", "__index__"]);
}

/// The CIDR `filePatterns` rules: an ordered list where `!` excludes, the last match decides, and a list with a positive
/// pattern drops the unmatched entries.
#[test]
fn layout_archive_tree_includes() {
    let files = [
        ("bin/LLDBFrontend", "frontend"),
        ("bin/tool", "tool"),
        ("docs/other.txt", "other"),
        ("docs/quickdoc/index.html", "doc"),
        ("lib/libx.so", "lib"),
        ("mingw-dependencies.json", "config"),
    ];
    type Case<'a> = (&'a str, &'a [&'a str], &'a [&'a str], &'a [&'a str]);
    let tests: [Case<'_>; 5] = [
        (
            "no rule keeps every entry",
            &[],
            &[
                "bin/tool",
                "bin/LLDBFrontend",
                "docs/quickdoc/index.html",
                "docs/other.txt",
                "lib/libx.so",
                "mingw-dependencies.json",
                "bin/current",
            ],
            &[],
        ),
        (
            "a positive rule drops the unmatched entries",
            &["docs/quickdoc/**"],
            &["docs/quickdoc/index.html"],
            &["bin/tool", "docs/other.txt", "lib", "mingw-dependencies.json", "bin/current"],
        ),
        (
            "exclude rules alone keep the rest",
            &["!bin/LLDBFrontend", "!mingw-dependencies.json"],
            &[
                "bin/tool",
                "docs/quickdoc/index.html",
                "docs/other.txt",
                "lib/libx.so",
                "bin/current",
            ],
            &["bin/LLDBFrontend", "mingw-dependencies.json"],
        ),
        (
            "the last matching rule decides",
            &["bin/**", "!bin/LLDBFrontend"],
            &["bin/tool", "bin/current"],
            &["bin/LLDBFrontend", "docs", "lib"],
        ),
        (
            "a later positive rule restores an excluded entry",
            &["!bin/*", "bin/tool"],
            &["bin/tool"],
            &["bin/LLDBFrontend", "bin/current", "docs", "lib"],
        ),
    ];
    for (name, includes, present, absent) in tests {
        let root = temp();
        let archive = root.path().join("assets.tar.gz");
        let mut entries = vec![tar_directory("docs/quickdoc/", 0o755)];
        entries.extend(files.iter().map(|(file, content)| tar_file(file, content, 0o644)));
        entries.push(tar_link("bin/current", "tool"));
        write_tar_gz(&archive, &entries);
        let transform = LayoutTransform {
            includes: strings(includes),
            ..archive_tree(0, Vec::new())
        };
        let catalogue = archive_catalogue(&archive);
        let written = write_execution(&layout_tree_recipe("payload", one_archive(transform.clone())), &catalogue);
        let payload = written.output.join("payload");
        for file in present {
            if *file == "bin/current" {
                assert_link(&payload.join("bin/current"), "tool");
                continue;
            }
            let content = files.iter().find(|(name, _)| name == file).unwrap().1;
            assert_content(&crate::paths::host(&payload, file), content);
        }
        for file in absent {
            require_absent(crate::paths::host(&payload, file));
        }
        // Jar entries accept no link, so the jar reads the archive again without its link.
        let without_link: Vec<TarEntry> = files.iter().map(|(file, content)| tar_file(file, content, 0o644)).collect();
        write_tar_gz(&archive, &without_link);
        let jar_written = write_execution(&layout_jar_recipe(one_archive(transform)), &catalogue);
        let (_, jar_entries) = read_archive(&jar_written.output.join("lib/layout.jar"));
        for (file, _) in files {
            assert_eq!(
                jar_entries.contains_key(file),
                present.contains(&file),
                "{name}: the jar entry {file}"
            );
        }
    }
}

#[test]
fn layout_archive_tree_includes_select_the_mapping_after_the_filter() {
    let root = temp();
    let archive = root.path().join("assets.tar.gz");
    write_tar_gz(
        &archive,
        &[
            tar_file("candidate/bin/tool", "dropped", 0o644),
            tar_file("fallback/bin/tool", "kept", 0o644),
        ],
    );
    let transform = LayoutTransform {
        includes: strings(&["!candidate/**"]),
        ..archive_tree(0, vec![mapping("candidate/**", 1, ""), mapping("fallback/**", 1, "")])
    };
    let written = write_execution(&layout_tree_recipe("payload", one_archive(transform)), &archive_catalogue(&archive));
    assert_content(&written.output.join("payload/bin/tool"), "kept");
}

#[test]
fn archive_entries_that_match_get_the_executable_bits() {
    let root = temp();
    let archive = root.path().join("assets.tar.gz");
    write_tar_gz(
        &archive,
        &[
            tar_file("bin/ninja", "ninja", 0o644),
            tar_file("bin/readme.txt", "text", 0o644),
            tar_file("LLDB.framework/Resources/lldb", "lldb", 0o600),
            tar_link("bin/current", "ninja"),
        ],
    );
    let transform = LayoutTransform {
        executables: strings(&["bin/ninja", "LLDB.framework/Resources/*"]),
        ..archive_tree(0, Vec::new())
    };
    let written = write_execution(&layout_tree_recipe("payload", one_archive(transform)), &archive_catalogue(&archive));
    assert_mode(&written.output.join("payload/bin/ninja"), 0o755);
    assert_mode(&written.output.join("payload/bin/readme.txt"), 0o644);
    assert_mode(&written.output.join("payload/LLDB.framework/Resources/lldb"), 0o755);
    assert_link(&written.output.join("payload/bin/current"), "ninja");
}

#[test]
fn a_mapped_archive_matches_the_pattern_before_the_mapping() {
    let root = temp();
    let archive = root.path().join("helper.tar.gz");
    write_tar_gz(
        &archive,
        &[
            tar_file("mac/aarch64/helper", "helper", 0o644),
            tar_file("linux/x64/helper", "other", 0o644),
        ],
    );
    let transform = LayoutTransform {
        executables: strings(&["mac/aarch64/*"]),
        ..archive_tree(0, vec![mapping("mac/aarch64/**", 2, "bin/mac/aarch64")])
    };
    let written = write_execution(&layout_tree_recipe("payload", one_archive(transform)), &archive_catalogue(&archive));
    assert_mode(&written.output.join("payload/bin/mac/aarch64/helper"), 0o755);
    require_absent(written.output.join("payload/bin/linux"));
}

#[test]
fn a_zip_without_unix_modes_gets_the_default_mode_plus_the_bits() {
    let root = temp();
    let archive = root.path().join("assets.zip");
    write_zip(&archive, &[zip_entry("bin/tool.exe", "tool"), zip_entry("bin/tool.dll", "dll")]);
    let transform = LayoutTransform {
        executables: strings(&["bin/*.exe"]),
        ..archive_tree(0, Vec::new())
    };
    let written = write_execution(&layout_tree_recipe("payload", one_archive(transform)), &archive_catalogue(&archive));
    assert_mode(&written.output.join("payload/bin/tool.exe"), 0o755);
    assert_mode(&written.output.join("payload/bin/tool.dll"), 0o644);
}

#[test]
fn layout_includes_and_executables_validation() {
    let archive = file_artifact("archive", "archive.zip");
    let tests: [(&str, LayoutTransform, &Artifact, &str); 3] = [
        (
            "an invalid include",
            LayoutTransform {
                includes: strings(&["["]),
                ..archive_tree(0, Vec::new())
            },
            &archive,
            "invalid include",
        ),
        (
            "an empty exclude include",
            LayoutTransform {
                includes: strings(&["!"]),
                ..archive_tree(0, Vec::new())
            },
            &archive,
            "invalid include",
        ),
        (
            "an invalid executable pattern",
            LayoutTransform {
                executables: strings(&["{a"]),
                ..archive_tree(0, Vec::new())
            },
            &archive,
            "invalid executable pattern",
        ),
    ];
    for (name, transform, artifact, message) in tests {
        let layout = layout(
            &[Reference::artifact(artifact.id.clone())],
            vec![layout_asset("out", &[0], Some(transform))],
        );
        require_case_error(name, plan(&layout_jar_recipe(layout), &catalogue(vec![artifact.clone()])), message);
    }
}

/// Seven former cases have no port, because the typed recipe cannot state them. Four are "layout on a copy-tree",
/// "layout-tree mode without normalization", "layout-tree without layout" and "layout source with the drop manifest".
/// The other three are "layout on an archive source", "unknown transform" and "an inline-text transform".
#[test]
fn layout_plan_rejects_invalid_payloads() {
    let directory = || catalogue(vec![directory_artifact("tree", "tree")]);
    let file = || catalogue(vec![file_artifact("archive", "archive.zip")]);
    let plain_copy = |input: &str| layout(&[Reference::artifact(input)], vec![layout_asset("copy", &[0], None)]);
    let mut file_asset = layout_tree_recipe("payload", plain_copy("tree"));
    file_asset.assets[0] = Asset::remainder("payload");
    let mut version_one = layout_tree_recipe("payload", plain_copy("tree"));
    version_one.version = VERSION;
    let tests: Vec<(&str, Recipe, Catalogue, &str)> = vec![
        ("layout-tree on a file asset", file_asset, directory(), "stale asset kind"),
        ("layout-tree in version 1", version_one, directory(), "requires version 2"),
        (
            "archive-tree on a directory",
            layout_tree_recipe(
                "payload",
                layout(
                    &[Reference::artifact("tree")],
                    vec![layout_asset("", &[0], Some(archive_tree(0, Vec::new())))],
                ),
            ),
            directory(),
            "archive-tree requires one archive file",
        ),
        (
            "source index out of range",
            layout_tree_recipe(
                "payload",
                layout(&[Reference::artifact("tree")], vec![layout_asset("", &[1], None)]),
            ),
            directory(),
            "invalid source index",
        ),
        (
            "two sources for a plain copy",
            layout_tree_recipe(
                "payload",
                layout(&[Reference::artifact("tree")], vec![layout_asset("", &[0, 0], None)]),
            ),
            directory(),
            "a plain copy requires one source",
        ),
        (
            "invalid mapping pattern",
            layout_tree_recipe(
                "payload",
                layout(
                    &[Reference::artifact("archive")],
                    vec![layout_asset("", &[0], Some(archive_tree(0, vec![mapping("{a", 0, "")])))],
                ),
            ),
            file(),
            "invalid mapping pattern",
        ),
        (
            "root destination for a plain jar entry",
            layout_jar_recipe(layout(&[Reference::artifact("archive")], vec![layout_asset("", &[0], None)])),
            file(),
            "can use its output root",
        ),
        (
            "unsafe destination",
            layout_tree_recipe(
                "payload",
                layout(&[Reference::artifact("tree")], vec![layout_asset("../x", &[0], None)]),
            ),
            directory(),
            "unsafe relative path",
        ),
        (
            "invalid mode",
            layout_tree_recipe(
                "payload",
                layout(
                    &[Reference::artifact("tree")],
                    vec![LayoutAsset {
                        mode: 0o1000,
                        ..layout_asset("", &[0], None)
                    }],
                ),
            ),
            directory(),
            "invalid mode",
        ),
        (
            "no assets",
            layout_tree_recipe("payload", layout(&[Reference::artifact("tree")], Vec::new())),
            directory(),
            "at least one asset",
        ),
        (
            "unresolved input",
            layout_tree_recipe("payload", plain_copy("missing")),
            catalogue(Vec::new()),
            "unresolved layout input",
        ),
    ];
    for (name, recipe, catalogue, message) in tests {
        require_case_error(name, plan(&recipe, &catalogue), message);
    }
}

/// The compact shapes of the plan files: an empty mapping, a root destination in a tree, and a directory input for a
/// plain copy. The root-destination jar entries of an extracted archive and of a copied directory are shapes too.
/// Planning reads no file.
#[test]
fn layout_plan_accepts_the_plan_file_shapes() {
    let inputs = [Reference::artifact("tree"), Reference::artifact("archive")];
    let catalogue = catalogue(vec![
        directory_artifact("tree", "missing-tree"),
        file_artifact("archive", "missing.zip"),
    ]);
    let tree = layout(
        &inputs,
        vec![
            layout_asset("", &[0], None),
            layout_asset("", &[1], Some(archive_tree(1, vec![mapping("", 1, "")]))),
        ],
    );
    plan(&layout_tree_recipe("", tree), &catalogue).unwrap();
    let entries = layout(
        &inputs,
        vec![
            layout_asset("", &[1], Some(archive_tree(0, vec![mapping("META-INF/extensions/**", 0, "")]))),
            layout_asset("", &[0], None),
        ],
    );
    plan(&layout_jar_recipe(entries), &catalogue).unwrap();
}
