//! Tests of a batch write: the asset collisions, the layout order, a failed merge and the module filters.

use super::*;

/// The former test `checkAssetNamespace` created the remainder entries and the independent files in a probe directory.
/// This test compares the case identities, so each collision fails on every file system.
#[test]
fn independent_destinations_collide_with_remainder_tree_entries() {
    type Case<'a> = (&'a str, &'a str, &'a [&'a str], &'a str);
    let cases: [Case<'_>; 4] = [
        (
            "case alias",
            "lib/independent.jar",
            &["Independent.jar"],
            r#"conflicting output destination "lib/independent.jar": the remainder writes "lib/Independent.jar""#,
        ),
        (
            "directory at the file",
            "lib/independent.jar",
            &["independent.jar/inner.txt"],
            r#"conflicting output destination "lib/independent.jar": the remainder writes "lib/independent.jar""#,
        ),
        (
            "file at the parent",
            "lib/modules/independent.jar",
            &["modules"],
            r#"conflicting output directory "lib/modules" of "lib/modules/independent.jar": the remainder writes the file "lib/modules""#,
        ),
        (
            "shared parent directory",
            "lib/modules/independent.jar",
            &["other.jar", "modules/other.jar"],
            "",
        ),
    ];
    for (name, destination, entries, want) in cases {
        let root = temp();
        let tree = root.path().join("tree");
        fs::create_dir_all(&tree).unwrap();
        for entry in entries {
            write_file(tree.join(entry), b"entry");
        }
        let (recipe, catalogue) = copy_tree_plan(
            "tree",
            "lib",
            vec![tree_asset("lib"), Asset::independent(destination, "independent")],
            &tree,
        );
        if want.is_empty() {
            let written = write_execution(&recipe, &catalogue);
            assert_content(&written.output.join("lib/modules/other.jar"), "entry");
            continue;
        }
        expect_case_write_failure(name, &recipe, &catalogue, want);
    }
}

/// The native tree of a reused natives jar reserves its directory. The remainder can write beside
/// the tree, but not in it.
#[test]
fn plugin_native_tree_collides_with_remainder_tree_entries() {
    for (name, entry, want) in [
        (
            "entry in the native tree",
            "native/libx.so",
            r#"conflicting output destination "lib/native""#,
        ),
        ("entry beside the native tree", "other.txt", ""),
    ] {
        let root = temp();
        let tree = root.path().join("tree");
        write_file(tree.join(entry), b"entry");
        let (recipe, catalogue) = copy_tree_plan(
            "natives",
            "lib",
            vec![
                tree_asset("lib"),
                Asset::independent("lib/modules/demo.natives.jar", "demo.natives"),
                Asset {
                    kind: AssetKind::Tree,
                    class_path: Some(false),
                    ..Asset::independent("lib/native", "demo.natives")
                },
            ],
            &tree,
        );
        if want.is_empty() {
            let written = write_execution(&recipe, &catalogue);
            assert_content(&written.output.join("lib/other.txt"), "entry");
            assert!(
                !exists(&written.output.join("lib/native")),
                "{name}: the remainder wrote the native tree"
            );
            continue;
        }
        expect_case_write_failure(name, &recipe, &catalogue, want);
    }
}

/// The Go test wrote a distribution-scope copy beside a plugin copy of the same destination. The distribution scope and
/// its version 3 are retired, so the plan refuses a recipe of version 3.
#[test]
fn version_three_is_refused() {
    let root = temp();
    let input = root.path().join("input");
    write_file(&input, b"distribution");
    let recipe = Recipe {
        version: 3,
        plugin: "scoped".to_owned(),
        assets: vec![Asset {
            class_path: Some(false),
            ..Asset::remainder("lib/native.bin")
        }],
        operations: vec![Operation::Copy {
            destination: "lib/native.bin".to_owned(),
            mode: 0o644,
            input: Reference::artifact("input"),
        }],
    };
    expect_plan_error(
        &recipe,
        &catalogue(vec![file_artifact("input", &input)]),
        "the recipe must use version 1 or 2",
    );
}

/// The Go test also packed prepared `file` entries and a link. The plan files state neither, so the typed recipe has
/// no such source or operation.
#[test]
fn batch_writes_only_its_assets_in_layout_order() {
    let root = temp();
    let (mut recipe, mut catalogue) = sample_plan(root.path());
    archive_file(
        &root.path().join("module.jar"),
        &[
            ("META-INF/plugin.xml", "original descriptor"),
            ("spring/security/Mvc.class", "shared content module"),
            ("native/lib.so", "unsigned"),
            ("native/extracted.so", "extract me"),
            ("module/After.class", "after native"),
            ("META-INF/listOfEntities.txt", " Module "),
            (".unmodified", "excluded"),
        ],
    );
    archive_file(
        &root.path().join("first.jar"),
        &[
            ("first/Library.class", "first library"),
            ("shared.txt", "first wins"),
            ("META-INF/listOfEntities.txt", " First "),
            ("LICENSE", "excluded"),
        ],
    );
    archive_file(
        &root.path().join("second.jar"),
        &[
            ("second/Library.class", "second library"),
            ("shared.txt", "second loses"),
            ("META-INF/listOfEntities.txt", " Second "),
        ],
    );
    let prepared = root.path().join("prepared");
    for (name, content) in [
        ("plugin.xml", "patched descriptor"),
        ("signed.so", "signed native"),
        ("custom", "custom value"),
    ] {
        write_file(prepared.join(name), content.as_bytes());
    }
    catalogue.artifacts.extend([
        file_artifact("first", root.path().join("first.jar")),
        file_artifact("second", root.path().join("second.jar")),
        directory_artifact("prepared", &prepared),
    ]);
    let module = jar_sources(&mut recipe, 0)[0].clone();
    *jar_sources(&mut recipe, 0) = vec![
        Source::Patch {
            entry: "META-INF/plugin.xml".to_owned(),
            input: member("prepared", "plugin.xml"),
            manifest: Manifest::Keep,
        },
        archive_source(Reference::artifact("first"), Filter::Library, Manifest::Drop),
        archive_source(Reference::artifact("second"), Filter::Library, Manifest::Drop),
        module.clone(),
        module,
    ];
    recipe.assets.extend([
        Asset::remainder("lib/nested/custom.jar"),
        Asset::remainder("lib/first-library.jar"),
        Asset::remainder("bin/native"),
    ]);
    recipe.operations.extend([
        Operation::Copy {
            destination: "bin/native".to_owned(),
            mode: 0o755,
            input: member("prepared", "signed.so"),
        },
        jar(
            "lib/first-library.jar",
            vec![archive_source(Reference::artifact("first"), Filter::Library, Manifest::Keep)],
        ),
        Operation::Jar {
            destination: "lib/nested/custom.jar".to_owned(),
            mode: 0o644,
            sources: vec![Source::Patch {
                entry: "custom/Value.class".to_owned(),
                input: member("prepared", "custom"),
                manifest: Manifest::Keep,
            }],
            merge_entities: false,
        },
    ]);
    let written = write_execution(&recipe, &catalogue);
    assert!(
        !exists(&written.output.join("lib/modules/separate.jar")),
        "the independent asset reached the remainder"
    );
    require_inventory_matches_tree(&written.output, &written.inventory);
    let paths: Vec<&str> = written.inventory.iter().map(|entry| entry.relative_path.as_str()).collect();
    assert_eq!(
        paths,
        ["bin/native", "lib/first-library.jar", "lib/nested/custom.jar", "lib/plugin.jar"]
    );
    assert_eq!(written.inventory[0].mode, 0o755, "lost the mode");
    let (names, entries) = read_archive(&written.output.join("lib/plugin.jar"));
    assert_eq!(
        names,
        [
            "META-INF/plugin.xml",
            "first/Library.class",
            "shared.txt",
            "second/Library.class",
            "spring/security/Mvc.class",
            "native/lib.so",
            "native/extracted.so",
            "module/After.class",
            "META-INF/listOfEntities.txt",
            "__index__",
        ],
        "the source order changed"
    );
    assert_eq!(text(&entries["META-INF/plugin.xml"]), "patched descriptor");
    assert_eq!(text(&entries["native/lib.so"]), "unsigned");
    assert_eq!(text(&entries["shared.txt"]), "first wins");
    assert_eq!(text(&entries["META-INF/listOfEntities.txt"]), "First\nSecond\nModule\nModule");
    let (custom, _) = read_archive(&written.output.join("lib/nested/custom.jar"));
    assert_eq!(custom, ["custom/Value.class", "__index__"], "a plan jar has no directory entries");
    let reference = root.path().join("reference/library.jar");
    fs::create_dir(root.path().join("reference")).unwrap();
    jarpack::MergeSpec {
        output: reference.clone(),
        keep_manifest: true,
        sources: vec![jarpack::Source::library(root.path().join("first.jar"))],
        ..jarpack::MergeSpec::default()
    }
    .pack()
    .unwrap();
    assert_eq!(
        read_bytes(&reference),
        read_bytes(written.output.join("lib/first-library.jar")),
        "the batch writer changed ordinary jar bytes"
    );
}

#[test]
fn a_failed_merge_returns_an_error_and_writes_no_inventory() {
    for name in [
        "missing input",
        "late patch",
        "conflicting patches",
        "unsafe archive name",
        "unsafe patch entry",
    ] {
        let root = temp();
        let (mut recipe, mut catalogue) = sample_plan(root.path());
        archive_file(&root.path().join("module.jar"), &[("entry.txt", "original")]);
        let patch = Source::Patch {
            entry: "entry.txt".to_owned(),
            input: Reference::artifact("module"),
            manifest: Manifest::Keep,
        };
        match name {
            "missing input" => catalogue.artifacts[0].root = root.path().join("missing.jar").display().to_string(),
            "late patch" => jar_sources(&mut recipe, 0).push(patch),
            "conflicting patches" => *jar_sources(&mut recipe, 0) = vec![patch.clone(), patch],
            "unsafe archive name" => archive_file(&root.path().join("module.jar"), &[("../outside", "bad")]),
            _ => {
                *jar_sources(&mut recipe, 0) = vec![Source::Patch {
                    entry: "../outside".to_owned(),
                    input: Reference::artifact("module"),
                    manifest: Manifest::Drop,
                }];
            }
        }
        let output = root.path().join("output");
        let inventory = root.path().join("inventory.json");
        let result = plan(&recipe, &catalogue).and_then(|execution| execution.write(&output, &inventory));
        assert!(result.is_err(), "{name}: accepted an invalid merge");
        assert!(!exists(&root.path().join("outside")), "{name}: wrote outside the output");
        assert!(!exists(&inventory), "{name}: wrote the inventory");
        assert_no_foreign_entries(root.path());
    }
}

/// One module jar in a deliberate central-directory order. The Kotlin packager reads a module jar in this order, and so
/// does jarpack.
const MODULE_FILTER_FIXTURE: [(&str, &str); 7] = [
    ("first/Service.class", "kept"),
    ("META-INF/listOfEntities.txt", " Module "),
    ("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n"),
    (".unmodified", "excluded by the module filter"),
    ("nested/deep/Deep.class", "kept"),
    ("module-info.class", "excluded by the module filter"),
    ("last/Kept.class", "kept: the order is the central directory"),
];

/// The module filter of an archive source is the common module excludes alone. The entries keep the central-directory
/// order of the module jar, and the entities entry moves to the end when the writer merges entities. The writer manifest
/// policy applies to a library manifest only, so the manifest of a module source survives `drop`.
#[test]
fn a_module_source_keeps_its_manifest_and_the_central_directory_order() {
    type Case<'a> = (&'a str, Manifest, bool, &'a [&'a str]);
    let tests: [Case<'_>; 3] = [
        (
            "keep",
            Manifest::Keep,
            true,
            &[
                "first/Service.class",
                "META-INF/MANIFEST.MF",
                "nested/deep/Deep.class",
                "last/Kept.class",
                "META-INF/listOfEntities.txt",
                "__index__",
            ],
        ),
        (
            "drop applies to a library manifest only",
            Manifest::Drop,
            true,
            &[
                "first/Service.class",
                "META-INF/MANIFEST.MF",
                "nested/deep/Deep.class",
                "last/Kept.class",
                "META-INF/listOfEntities.txt",
                "__index__",
            ],
        ),
        (
            "entities stay in place",
            Manifest::Keep,
            false,
            &[
                "first/Service.class",
                "META-INF/listOfEntities.txt",
                "META-INF/MANIFEST.MF",
                "nested/deep/Deep.class",
                "last/Kept.class",
                "__index__",
            ],
        ),
    ];
    for (name, manifest, entities, want) in tests {
        let root = temp();
        let (mut recipe, catalogue) = sample_plan(root.path());
        archive_file(&root.path().join("module.jar"), &MODULE_FILTER_FIXTURE);
        if let Operation::Jar {
            merge_entities, sources, ..
        } = &mut recipe.operations[0]
        {
            *merge_entities = entities;
            *sources = vec![Source::Archive {
                input: Reference::artifact("module"),
                filter: Filter::Module,
                manifest,
            }];
        }
        let written = write_execution(&recipe, &catalogue);
        let (names, entries) = read_archive(&written.output.join("lib/plugin.jar"));
        assert_eq!(names, want, "{name}: the selected entries");
        assert_eq!(
            text(&entries["last/Kept.class"]),
            "kept: the order is the central directory",
            "{name}"
        );
    }
}

/// Pins that `jarpack::module_output_name_filter` is `commonModuleExcludes` without its two `icon-robots.txt` patterns.
/// The module filter of every archive source is this one statement, so the two statements must agree on every name. A
/// Bazel module jar holds no `icon-robots.txt`, because the converter leaves it out of the resource glob. Only the JPS
/// branch of the Kotlin packer needs those two patterns.
#[test]
fn module_output_name_filter_agrees_with_common_module_excludes() {
    let common: Vec<javaglob::JavaGlob> = [".unmodified", ".hash", "classpath.index", "module-info.class"]
        .iter()
        .map(|pattern| javaglob::JavaGlob::compile(pattern).unwrap())
        .collect();
    for name in [
        ".unmodified",
        "a/.unmodified",
        ".hash",
        "a/.hash",
        "classpath.index",
        "a/classpath.index",
        "module-info.class",
        "META-INF/versions/9/module-info.class",
        "META-INF/MANIFEST.MF",
        "META-INF/listOfEntities.txt",
        "com/example/Service.class",
        "standardDsls/a.gdsl",
        "js/index.js",
    ] {
        let excluded = common.iter().any(|matcher| matcher.matches(name));
        assert_eq!(jarpack::module_output_name_filter(name), !excluded, "{name:?}");
    }
}

/// The plan/write half of the former `TestKotlinDefaultFieldEncoding`: a jar recipe without sources plans and writes
/// one empty jar. The decode half is in the `planfile` crate.
#[test]
fn default_field_recipe_plans_and_writes() {
    let recipe = Recipe {
        version: VERSION,
        plugin: "example".to_owned(),
        assets: vec![Asset::remainder("lib/plugin.jar")],
        operations: vec![jar("lib/plugin.jar", Vec::new())],
    };
    let written = write_execution(&recipe, &catalogue(Vec::new()));
    assert_eq!(written.inventory.len(), 1);
}

/// Bazel creates the parent of each declared output and each declared tree before the action runs. The packer writes
/// into these empty directories, removes none of them, and gives the inventory of a write without them. It refuses a
/// file that a former run left there.
#[test]
fn write_accepts_the_directories_that_bazel_created_and_removes_a_stale_file() {
    let root = temp();
    let source = root.path().join("source");
    write_file(source.join("bin/tool"), b"executable");
    let (recipe, catalogue) = tree_plan(&source);
    let execution = plan(&recipe, &catalogue).unwrap();

    let fresh = (root.path().join("fresh"), root.path().join("fresh.json"));
    execution.write(&fresh.0, &fresh.1).unwrap();
    let output = root.path().join("plugin");
    fs::create_dir_all(output.join("kotlinc/bin")).unwrap();
    fs::create_dir_all(output.join("lib/modules")).unwrap();
    let inventory = root.path().join("metadata.json");
    execution.write(&output, &inventory).unwrap();
    assert!(exists(&output.join("kotlinc/bin/tool")));
    assert!(
        exists(&output.join("lib/modules")),
        "the write removed a directory that Bazel created"
    );
    assert_eq!(
        read_bytes(&inventory),
        read_bytes(&fresh.1),
        "the directories of Bazel changed the inventory"
    );
    assert_mode(&output.join("kotlinc/bin"), 0o755);

    // Without a sandbox, Bazel leaves the outputs of a former declaration. Bazel makes an output read-only.
    let stale = root.path().join("stale");
    write_file(stale.join("lib/modules/old.jar"), b"stale");
    chmod(&stale.join("lib/modules/old.jar"), 0o444);
    write_file(stale.join("kotlinc/bin/tool"), b"stale tool");
    let target = root.path().join("link-target");
    write_file(target.join("kept.txt"), b"kept");
    symlink(&target, &stale.join("lib/linked"));
    let stale_inventory = root.path().join("stale-metadata.json");
    execution.write(&stale, &stale_inventory).unwrap();
    require_absent(stale.join("lib/modules/old.jar"));
    require_absent(stale.join("lib/linked"));
    assert!(exists(&stale.join("lib/modules")), "the write removed a directory");
    assert_eq!(read_bytes(target.join("kept.txt")), b"kept", "the write followed a link");
    assert_eq!(read_bytes(stale.join("kotlinc/bin/tool")), b"executable");
    assert_eq!(
        read_bytes(&stale_inventory),
        read_bytes(&fresh.1),
        "the stale files changed the inventory"
    );
}

/// A directory that Bazel created has one spelling, and an entry with another spelling of its name fails before the
/// first write.
#[test]
fn write_refuses_another_spelling_of_a_directory_that_bazel_created() {
    let root = temp();
    let source = root.path().join("source");
    write_file(source.join("bin/tool"), b"executable");
    let (recipe, catalogue) = tree_plan(&source);
    let output = root.path().join("plugin");
    fs::create_dir_all(output.join("Kotlinc")).unwrap();
    let inventory = root.path().join("metadata.json");
    let error = plan(&recipe, &catalogue).unwrap().write(&output, &inventory).unwrap_err();
    assert_eq!(format!("{error:#}"), r#"conflicting output destinations "Kotlinc" and "kotlinc""#);
    assert_eq!(
        materialization_record(&output),
        ["Kotlinc\tdirectory\t0755\t-"],
        "the refusal wrote files"
    );
    assert!(!exists(&inventory), "the refusal wrote the inventory");
}
