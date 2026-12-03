//! Tests of the derivation of the recipe and the asset rows from a plan file.

use super::*;

/// A content_module_jar target packs the module output first and then the library containers. An asset of that shape
/// is the reused jar. Any other source order, another writer or another mode keeps it in the remainder.
#[test]
fn derive_reuses_a_module_jar_that_merges_libraries() {
    let library = r#"{"input": "@lib//:demo-lib", "kind": "library", "filter": "library-v1"}"#;
    let module = r#"{"input": "demo.rt", "kind": "module", "filter": "module-v1"}"#;
    let assets = format!(
        r#"{{"destination": "lib/modules/demo.rt.jar", "recipe": {{"sources": [{module}, {library}], "writer": {{"mergeEntities": true}}}}}},
    {{"destination": "lib/rt-first.jar", "recipe": {{"sources": [{library}, {module}], "writer": {{"mergeEntities": true}}}}}},
    {{"destination": "lib/rt-kept.jar", "recipe": {{"sources": [{module}, {library}], "writer": {{"manifest": "keep", "mergeEntities": true}}}}}}"#
    );
    let derivation = must_derive(&plan_text(1, &assets, &[]), &reused_library_catalogue(), 1, &["demo.rt"]);
    assert_eq!(
        derivation.assets,
        [
            row("lib/modules/demo.rt.jar", Producer::Independent, "demo.rt"),
            row("lib/rt-first.jar", Producer::Remainder, ""),
            row("lib/rt-kept.jar", Producer::Remainder, ""),
        ]
    );
}

/// The module `demo.rt` and the one-jar library container `@lib//:demo-lib`.
fn reused_library_catalogue() -> Catalogue {
    let mut inputs = catalogue(vec![file_artifact("demo.rt"), file_artifact("@lib//:demo-lib/a.jar")]);
    inputs.libraries = vec![Library {
        id: "@lib//:demo-lib".to_owned(),
        files: vec![Reference::artifact("@lib//:demo-lib/a.jar")],
    }];
    inputs
}

/// The chain names the reused modules. An asset whose recipe and mode are the plain module jar of one is independent,
/// under the module name. A jar at another destination with the same recipe is independent too. A jar at another mode,
/// or with another writer, is remainder.
#[test]
fn derive_matches_ownership_by_recipe_and_mode() {
    let assets = format!(
        r#"{{"module": "demo.content"}}, {{"destination": "lib/rt.jar", "recipe": {RT_RECIPE}}},
    {{"destination": "lib/rt-exec.jar", "recipe": {RT_RECIPE}, "mode": 493}},
    {{"destination": "lib/rt-kept.jar", "recipe": {{"sources": [{{"input": "demo.rt", "kind": "module", "filter": "module-v1"}}], "writer": {{"manifest": "keep", "mergeEntities": true}}}}}}"#
    );
    let derivation = must_derive(
        &plan_text(1, &assets, &[]),
        &catalogue(vec![file_artifact("demo.rt")]),
        1,
        &["demo.content", "demo.rt"],
    );
    let want = [
        row("lib/modules/demo.content.jar", Producer::Independent, "demo.content"),
        row("lib/rt.jar", Producer::Independent, "demo.rt"),
        row("lib/rt-exec.jar", Producer::Remainder, ""),
        row("lib/rt-kept.jar", Producer::Remainder, ""),
    ];
    assert_eq!(derivation.assets, want);
    assert_eq!(derivation.recipe.assets, want);
    let operations = &derivation.recipe.operations;
    assert_eq!(
        operations.iter().map(contract::Operation::destination).collect::<Vec<_>>(),
        ["lib/rt-exec.jar", "lib/rt-kept.jar"]
    );
    assert!(
        matches!(operations[0], contract::Operation::Jar { mode: EXECUTABLE_MODE, .. }),
        "{operations:?}"
    );

    let module_at_another_mode = format!(r#"{{"destination": "lib/rt.jar", "recipe": {RT_RECIPE}, "mode": 493}}"#);
    let no_rt_jar = r#"independent module "demo.rt" matches no module jar asset"#;
    let inputs = catalogue(vec![file_artifact("demo.rt")]);
    require_case_error(
        "a module at another mode",
        derive_plan(&plan_text(1, &module_at_another_mode, &[]), &inputs, 1, &["demo.rt"]),
        no_rt_jar,
    );
    let text = plan_text(1, r#"{"module": "demo.content"}"#, &[]);
    require_module_list_errors(
        &[
            ("a module without an asset", &["demo.rt"], no_rt_jar),
            (
                "a module named twice",
                &["demo.content", "demo.content"],
                r#"independent module "demo.content" is named twice"#,
            ),
            ("an empty module", &[""], "an independent module requires a name"),
        ],
        |modules| derive_plan(&text, &inputs, 1, modules),
    );
}

#[test]
fn derive_requires_the_execution_version_of_the_assets() {
    let excluded_tree = r#"{"destination": "lib/tree", "inputs": ["tree"], "kind": "tree", "classPath": false}"#;
    for (name, text, inputs, version, independent) in [
        (
            "files",
            plan_text(1, r#"{"destination": "bin/tool", "inputs": ["tool"]}"#, &[]),
            catalogue(vec![file_artifact("tool")]),
            1,
            &[][..],
        ),
        (
            "a tree",
            plan_text(2, excluded_tree, &[]),
            catalogue(vec![directory_artifact("tree")]),
            2,
            &[][..],
        ),
        (
            "a native tree",
            plan_text(2, NATIVES, &[]),
            catalogue(Vec::new()),
            2,
            &["demo.natives"][..],
        ),
    ] {
        assert_eq!(must_derive(&text, &inputs, version, independent).recipe.version, version, "{name}");
        for wrong in [1, 2, 3].into_iter().filter(|wrong| *wrong != version) {
            expect_error(derive_plan(&text, &inputs, wrong, independent), "stale execution version");
        }
    }
    expect_error(
        derive_plan(
            &plan_text(2, r#"{"destination": "bin/tool", "inputs": ["tool"]}"#, &[]),
            &catalogue(vec![file_artifact("tool")]),
            2,
            &[],
        ),
        "stale execution version",
    );
    // Version 3 is retired. A plan file of version 3 and a chain that declares it are stale.
    expect_error(
        derive_plan(&plan_text(3, NATIVES, &[]), &catalogue(Vec::new()), 3, &["demo.natives"]),
        "stale execution version: file=3 declared=3 required=2",
    );

    let derivation = must_derive(&plan_text(2, NATIVES, &[]), &catalogue(Vec::new()), 2, &["demo.natives"]);
    assert_eq!(
        derivation.assets,
        [
            row("lib/modules/demo.natives.jar", Producer::Independent, "demo.natives"),
            tree_row("lib/native", Producer::Independent, "demo.natives"),
        ]
    );
    assert!(derivation.recipe.operations.is_empty(), "the remainder writes no native file");

    // The tree names a reused jar without a native library, so it is not a native tree.
    let not_native = format!(
        r#"{{"destination": "lib/rt.jar", "recipe": {RT_RECIPE}}},
  {{"destination": "lib/native", "inputs": ["native-tree:demo.rt"], "kind": "tree", "classPath": false}}"#
    );
    expect_error(
        derive_plan(&plan_text(2, &not_native, &[]), &catalogue(Vec::new()), 2, &["demo.rt"]),
        r#"lib/native: the native tree of "demo.rt" requires its reused natives jar"#,
    );
}

fn jar_manifests(derivation: &Derivation, destination: &str) -> Vec<Manifest> {
    let Some(contract::Operation::Jar { sources, .. }) = derivation
        .recipe
        .operations
        .iter()
        .find(|operation| operation.destination() == destination)
    else {
        panic!("no jar operation at {destination}");
    };
    sources
        .iter()
        .map(|source| match source {
            Source::Archive { manifest, .. } | Source::Patch { manifest, .. } => *manifest,
            Source::Layout(_) => Manifest::Keep,
        })
        .collect()
}

#[test]
fn derive_counts_meaningful_sources_for_the_manifest() {
    let mut inputs = catalogue(vec![
        file_artifact("demo.main"),
        file_artifact("intellij.libraries.foo"),
        file_artifact("@lib//:two/a.jar"),
        file_artifact("@lib//:two/b.jar"),
        file_artifact("descriptor"),
    ]);
    inputs.libraries = vec![Library {
        id: "@lib//:two".to_owned(),
        files: vec![Reference::artifact("@lib//:two/a.jar"), Reference::artifact("@lib//:two/b.jar")],
    }];
    let main = r#"{"input": "demo.main", "kind": "module", "filter": "module-v1"}"#;
    let two = r#"{"input": "@lib//:two", "kind": "library", "filter": "library-v1"}"#;
    let foo = r#"{"input": "intellij.libraries.foo", "kind": "module", "filter": "module-v1"}"#;
    let patch = r#"{"input": "descriptor", "kind": "file", "filter": "none", "entry": "META-INF/plugin.xml", "options": ["patch"]}"#;
    let assets = format!(
        r#"{{"destination": "lib/one.jar", "recipe": {{"sources": [{main}]}}}},
    {{"destination": "lib/library.jar", "recipe": {{"sources": [{two}]}}}},
    {{"destination": "lib/lib-module.jar", "recipe": {{"sources": [{foo}, {main}]}}}},
    {{"destination": "lib/patched.jar", "recipe": {{"sources": [{main}, {patch}]}}}},
    {{"destination": "lib/kept.jar", "recipe": {{"sources": [{main}, {two}], "writer": {{"manifest": "keep"}}}}}}"#
    );
    let derivation = must_derive(&plan_text(1, &assets, &[]), &inputs, 1, &[]);
    for (destination, want) in [
        ("lib/one.jar", &[Manifest::Keep][..]),
        ("lib/library.jar", &[Manifest::Drop, Manifest::Drop][..]),
        ("lib/lib-module.jar", &[Manifest::Keep, Manifest::Keep][..]),
        ("lib/patched.jar", &[Manifest::Drop, Manifest::Drop][..]),
        ("lib/kept.jar", &[Manifest::Keep, Manifest::Keep, Manifest::Keep][..]),
    ] {
        assert_eq!(jar_manifests(&derivation, destination), want, "{destination}");
    }
    assert_eq!(
        derivation.recipe.operations[1],
        jar(
            "lib/library.jar",
            vec![
                archive("@lib//:two/a.jar", Filter::Library, Manifest::Drop),
                archive("@lib//:two/b.jar", Filter::Library, Manifest::Drop),
            ]
        ),
        "a library source merges its member files"
    );
    assert!(
        derivation.catalogue.libraries.is_empty(),
        "the remainder catalogue drops the libraries"
    );
    assert_eq!(
        derivation.catalogue.artifacts, inputs.artifacts,
        "the remainder catalogue keeps the artifacts"
    );
}

/// A catalogue of one library per name with the given member files. The member IDs follow the Starlark catalogue
/// rule: `<library id>/<jar basename>`.
fn library_catalogue(libraries: &[(&str, &[&str])]) -> Catalogue {
    let mut inputs = catalogue(Vec::new());
    let mut sorted = libraries.to_vec();
    sorted.sort_by_key(|(id, _)| *id);
    for (id, members) in sorted {
        let mut library = Library {
            id: id.to_owned(),
            files: Vec::new(),
        };
        for member in members {
            let member_id = format!("{id}/{member}");
            inputs.artifacts.push(file_artifact(&member_id));
            library.files.push(Reference::artifact(member_id));
        }
        inputs.libraries.push(library);
    }
    inputs
}

/// The plan names the library, and the derivation reads the member files from the catalogue. A layout input stands
/// for every member, and the asset sources follow the expanded positions.
#[test]
fn derive_resolves_a_library_input_to_its_members() {
    let entries = r#""operations": [{"id": "entries", "kind": "layout-assets", "inputs": [{"artifact": "@lib//:one"}, {"artifact": "raw"}], "output": "entries:output", "manifest": "keep",
      "layoutAssets": {"format": "entries", "assets": [{"destination": "", "sources": [1], "transform": {"kind": "archive-tree"}},
        {"destination": "", "sources": [0], "transform": {"kind": "archive-tree"}}]}}]"#;
    let jar_asset = r#"{"destination": "lib/x.jar", "recipe": {"sources": [{"input": "entries:output", "kind": "prepared", "filter": "prepared"}], "writer": {"manifest": "keep"}}}"#;
    for (name, members, inputs, sources) in [
        (
            "one member",
            &["one-1.0.jar"][..],
            &["@lib//:one/one-1.0.jar", "raw"][..],
            [vec![1], vec![0]],
        ),
        (
            "two members",
            &["one-1.0.jar", "one-api-1.0.jar"][..],
            &["@lib//:one/one-1.0.jar", "@lib//:one/one-api-1.0.jar", "raw"][..],
            [vec![2], vec![0, 1]],
        ),
    ] {
        let mut catalogue = library_catalogue(&[("@lib//:one", members)]);
        catalogue.artifacts.push(file_artifact("raw"));
        let derivation = must_derive(&plan_text(1, jar_asset, &[entries]), &catalogue, 1, &[]);
        let want = vec![jar(
            "lib/x.jar",
            vec![layout_source(
                inputs,
                sources
                    .map(|sources| transform_asset(sources, transform(LayoutTransformKind::ArchiveTree)))
                    .to_vec(),
            )],
        )];
        assert_eq!(derivation.recipe.operations, want, "{name}");
    }
}

#[test]
fn derive_compiles_every_operation_kind() {
    let inputs = catalogue(vec![
        file_artifact("raw"),
        file_artifact("descriptor"),
        file_artifact("native"),
        directory_artifact("dsls"),
        file_artifact("archive"),
        directory_artifact("properties"),
    ]);
    let tree = r#"{"id": "tree", "kind": "layout-assets", "inputs": [{"artifact": "archive"}], "output": "tree:output", "manifest": "keep",
    "layoutAssets": {"format": "tree", "root": "payload", "assets": [{"destination": "", "sources": [0], "transform": {"kind": "archive-tree", "stripComponents": 1}}]}}"#;
    let entries = r#"{"id": "entries", "kind": "layout-assets", "inputs": [{"artifact": "properties"}], "output": "entries:output", "manifest": "keep",
    "layoutAssets": {"format": "entries", "assets": [{"destination": "", "sources": [0]}]}}"#;
    let operations = format!(r#""operations": [{ENTRIES_OPERATION}, {tree}, {entries}]"#);
    let derivation = must_derive(
        &plan_text(
            2,
            r#"{"destination": "lib/main.jar", "recipe": {"sources": [{"input": "filtered", "kind": "prepared", "filter": "prepared"},
        {"input": "descriptor", "kind": "file", "filter": "none", "entry": "META-INF/plugin.xml", "options": ["patch"]}], "writer": {"manifest": "drop"}}},
      {"destination": "lib/l10n.jar", "recipe": {"sources": [{"input": "entries:output", "kind": "prepared", "filter": "prepared"}], "writer": {"manifest": "keep"}}},
      {"destination": "payload", "inputs": ["tree:output"], "kind": "tree", "classPath": false},
      {"destination": "lib/standardDsls", "inputs": ["dsls"], "kind": "tree", "classPath": false},
      {"destination": "bin/tool", "inputs": ["native"], "mode": 493}"#,
            &[&operations],
        ),
        &inputs,
        2,
        &[],
    );
    let plain_copy = LayoutAsset {
        destination: String::new(),
        sources: vec![0],
        transform: None,
        mode: 0,
    };
    let want = vec![
        jar(
            "lib/main.jar",
            vec![
                layout_source(&["raw"], vec![raw_entry()]),
                Source::Patch {
                    entry: "META-INF/plugin.xml".to_owned(),
                    input: Reference::artifact("descriptor"),
                    manifest: Manifest::Drop,
                },
            ],
        ),
        jar("lib/l10n.jar", vec![layout_source(&["properties"], vec![plain_copy])]),
        contract::Operation::LayoutTree {
            destination: "payload".to_owned(),
            layout: LayoutAssets {
                inputs: vec![Reference::artifact("archive")],
                assets: vec![transform_asset(
                    vec![0],
                    LayoutTransform {
                        strip_components: 1,
                        ..transform(LayoutTransformKind::ArchiveTree)
                    },
                )],
            },
        },
        contract::Operation::CopyTree {
            destination: "lib/standardDsls".to_owned(),
            input: Reference::artifact("dsls"),
        },
        contract::Operation::Copy {
            destination: "bin/tool".to_owned(),
            mode: EXECUTABLE_MODE,
            input: Reference::artifact("native"),
        },
    ];
    assert_eq!(derivation.recipe.operations, want);

    let rows = vec![
        row("lib/main.jar", Producer::Remainder, ""),
        row("lib/l10n.jar", Producer::Remainder, ""),
        tree_row("payload", Producer::Remainder, ""),
        tree_row("lib/standardDsls", Producer::Remainder, ""),
        row("bin/tool", Producer::Remainder, ""),
    ];
    assert_eq!(derivation.assets, rows);
    // The asset rows are the `assets.json` of the packer, in the compact JSON form.
    assert_eq!(
        serde_json::to_string(&derivation.assets).unwrap(),
        concat!(
            r#"[{"destination":"lib/main.jar","producer":"remainder"},{"destination":"lib/l10n.jar","producer":"remainder"},"#,
            r#"{"destination":"payload","producer":"remainder","kind":"tree","classPath":false},"#,
            r#"{"destination":"lib/standardDsls","producer":"remainder","kind":"tree","classPath":false},"#,
            r#"{"destination":"bin/tool","producer":"remainder"}]"#,
        )
    );
}

#[test]
fn derive_states_the_class_path_flag_in_the_rows() {
    let inputs = catalogue(vec![file_artifact("demo.main"), file_artifact("run")]);
    let derivation = must_derive(
        &plan_text(
            1,
            r#"{"destination": "lib/util.jar", "recipe": {"sources": [{"input": "demo.main", "kind": "module", "filter": "module-v1"}]}},
      {"destination": "lib/demo.jar", "recipe": {"sources": [{"input": "demo.main", "kind": "module", "filter": "module-v1"}]}},
      {"destination": "lib/modules/demo.main.jar", "recipe": {"sources": [{"input": "demo.main", "kind": "module", "filter": "module-v1"}]}},
      {"destination": "lib/hidden.jar", "recipe": {"sources": [{"input": "demo.main", "kind": "module", "filter": "module-v1"}]}, "classPath": false},
      {"destination": "lib/data.txt", "inputs": ["run"]},
      {"module": "demo.content"}"#,
            &[],
        ),
        &inputs,
        1,
        &["demo.content"],
    );
    // The collector writes the record from the rows: a jar directly under `lib/` without `classPath: false`.
    let hidden = derivation.assets.iter().find(|row| row.destination == "lib/hidden.jar").unwrap();
    assert_eq!(hidden.class_path, Some(false));
}

#[test]
fn derive_refuses_what_the_packer_does_not_execute() {
    let filter_inputs = || catalogue(vec![file_artifact("raw")]);
    let layout_jar = r#"{"destination": "lib/x.jar", "recipe": {"sources": [{"input": "layout:output", "kind": "prepared", "filter": "prepared"}], "writer": {"manifest": "drop"}}}"#;
    let native_tree = r#"{"destination": "lib/native", "inputs": ["native-tree:demo.natives"], "kind": "tree", "classPath": false"#;
    let scenarios = [
        (
            "a prepared source without a producer",
            plan_text(1, FILTERED_JAR, &[]),
            filter_inputs(),
            "has no producer in the plan file",
        ),
        (
            "a copy of a Go-executed output",
            plan_text(1, r#"{"destination": "lib/x.jar", "inputs": ["filtered"]}"#, &[ENTRIES_SECTION]),
            filter_inputs(),
            "requires a prepared jar source",
        ),
        (
            "an operation no asset needs",
            plan_text(1, r#"{"destination": "bin/tool", "inputs": ["raw"]}"#, &[ENTRIES_SECTION]),
            filter_inputs(),
            "unexpected operation",
        ),
        (
            "stale preparation inputs",
            plan_text(1, FILTERED_JAR, &[ENTRIES_SECTION]),
            catalogue(vec![file_artifact("raw"), file_artifact("extra")]),
            "stale preparation inputs",
        ),
        (
            "a missing catalogue input",
            plan_text(1, FILTERED_JAR, &[ENTRIES_SECTION]),
            catalogue(Vec::new()),
            "stale preparation inputs",
        ),
        (
            "a tree with another root",
            plan_text(
                2,
                r#"{"destination": "other", "inputs": ["layout:output"], "kind": "tree", "classPath": false}"#,
                &[
                    r#""operations": [{"id": "layout", "kind": "layout-assets", "inputs": [{"artifact": "source"}], "output": "layout:output", "manifest": "keep",
            "layoutAssets": {"format": "tree", "root": "payload", "assets": [{"destination": "", "sources": [0], "transform": {"kind": "archive-tree"}}]}}]"#,
                ],
            ),
            catalogue(vec![file_artifact("source")]),
            "requires one tree asset",
        ),
        (
            "a tree of a file input",
            plan_text(
                2,
                r#"{"destination": "tree", "inputs": ["source"], "kind": "tree", "classPath": false}"#,
                &[],
            ),
            catalogue(vec![file_artifact("source")]),
            "requires a directory artifact",
        ),
        (
            "a prepared source under the default manifest",
            plan_text(
                1,
                r#"{"destination": "lib/main.jar", "recipe": {"sources": [{"input": "filtered", "kind": "prepared", "filter": "prepared"}]}}"#,
                &[ENTRIES_SECTION],
            ),
            filter_inputs(),
            "explicit manifest policy",
        ),
        (
            "a tree at another mode",
            plan_text(
                2,
                r#"{"destination": "tree", "inputs": ["source"], "kind": "tree", "classPath": false, "mode": 493}"#,
                &[],
            ),
            catalogue(vec![directory_artifact("source")]),
            "no mode override",
        ),
        // The table of the former tool had none of the refusals below.
        (
            "a layout input the operation lacks",
            plan_text(
                1,
                layout_jar,
                &[
                    r#""operations": [{"id": "layout", "kind": "layout-assets", "inputs": [{"artifact": "source"}], "output": "layout:output", "manifest": "keep",
            "layoutAssets": {"format": "entries", "assets": [{"destination": "", "sources": [1], "transform": {"kind": "archive-tree"}}]}}]"#,
                ],
            ),
            catalogue(vec![file_artifact("source")]),
            r#"layout asset "" names the input 1, which the operation lacks"#,
        ),
        (
            "a native library outside a reused jar",
            plan_text(
                1,
                r#"{"destination": "lib/x.jar", "recipe": {"sources": [{"input": "raw", "kind": "module", "filter": "module-v1"}], "writer": {"mergeEntities": true, "nativeLib": "libx.so"}}}"#,
                &[],
            ),
            filter_inputs(),
            "a jar with a native library must be a reused content_module_jar",
        ),
        (
            "an operation chain",
            plan_text(
                1,
                FILTERED_JAR,
                &[
                    r#""operations": [{"id": "filter", "kind": "layout-assets", "inputs": [{"artifact": "filtered"}], "output": "filtered", "manifest": "keep", "layoutAssets": {"format": "entries", "assets": [{"destination": "raw.txt", "sources": [0]}]}}]"#,
                ],
            ),
            filter_inputs(),
            r#"operation "filter" reads the output "filtered" of an operation; the packer executes no operation chain"#,
        ),
        (
            "a repeated operation",
            plan_text(
                1,
                FILTERED_JAR,
                &[&format!(r#""operations": [{ENTRIES_OPERATION}, {ENTRIES_OPERATION}]"#)],
            ),
            filter_inputs(),
            r#"invalid or repeated operation "filter""#,
        ),
        (
            "a conflicting operation output",
            plan_text(
                1,
                FILTERED_JAR,
                &[&format!(
                    r#""operations": [{ENTRIES_OPERATION}, {}]"#,
                    ENTRIES_OPERATION.replacen(r#""id": "filter""#, r#""id": "other""#, 1)
                )],
            ),
            filter_inputs(),
            r#"conflicting operation output "filtered""#,
        ),
        (
            "a native tree without its jar",
            plan_text(2, &format!("{native_tree}}}"), &[]),
            catalogue(Vec::new()),
            "requires its reused natives jar",
        ),
    ];
    for (name, text, inputs, message) in scenarios {
        let version = must_read_plan(&text).version;
        require_case_error(name, derive_plan(&text, &inputs, version, &[]), message);
    }
}
