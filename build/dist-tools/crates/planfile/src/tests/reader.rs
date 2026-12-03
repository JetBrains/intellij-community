//! Tests of the plan file reader: the compact forms, the refused forms and the error names.

use super::*;

#[test]
fn read_expands_the_compact_forms() {
    let file = must_read_plan(&plan_text(
        2,
        r#"{"module": "demo.content"},
    {"destination": "lib/demo.jar", "recipe": {"sources": [{"input": "demo.main", "kind": "module", "filter": "module-v1"}], "writer": {"mergeEntities": true}}},
    {"destination": "bin/tool", "inputs": ["native"], "mode": 493, "classPath": false},
    {"destination": "lib/native", "inputs": ["native-tree:demo.natives"], "kind": "tree", "classPath": false}"#,
        &[&format!(r#""operations": [{ENTRIES_OPERATION}]"#)],
    ));
    let content = module_jar_asset("demo.content");
    assert_eq!(file.assets[0], content);
    let writer = &content.recipe.as_ref().unwrap().writer;
    assert_eq!(content.destination, "lib/modules/demo.content.jar");
    assert_eq!(content.inputs, ["demo.content"]);
    assert_eq!(
        (content.mode, content.kind, content.class_path),
        (DEFAULT_MODE, AssetKind::File, true)
    );
    assert_eq!(
        (writer.manifest, writer.merge_entities),
        (ManifestPolicy::SingleMeaningfulSource, true)
    );

    let demo = &file.assets[1];
    assert_eq!(demo.inputs, ["demo.main"], "the inputs of a recipe asset repeat its sources");
    assert_eq!((demo.mode, demo.kind, demo.class_path), (DEFAULT_MODE, AssetKind::File, true));

    let tool = &file.assets[2];
    assert_eq!(tool.inputs, ["native"]);
    assert_eq!((tool.mode, tool.class_path), (EXECUTABLE_MODE, false));
    assert!(tool.recipe.is_none());

    let native = &file.assets[3];
    assert_eq!((native.kind, native.class_path), (AssetKind::Tree, false));

    let operation = &file.operations[0];
    assert_eq!(operation.kind, OperationKind::LayoutAssets);
    assert_eq!(operation.inputs, [Reference::artifact("raw")]);
    assert_eq!(operation.layout_assets.root, "", "an entries operation has no tree root");
    assert_eq!(operation.layout_assets.assets[0].destination, "raw.txt");
}

/// The table of refused forms, with a message for each refusal. The decoder refuses every shape that no checked-in plan
/// file uses.
#[test]
fn read_refuses_malformed_forms() {
    let one_module = r#"{"module": "m"}"#;
    let asset = |text: &str| plan_text(1, text, &[]);
    let source = |text: &str| {
        plan_text(
            1,
            &format!(r#"{{"destination": "lib/x.jar", "recipe": {{"sources": [{text}]}}}}"#),
            &[],
        )
    };
    let writer = |text: &str| {
        plan_text(
            1,
            &format!(
                r#"{{"destination": "lib/x.jar", "recipe": {{"sources": [{{"input": "m", "kind": "module", "filter": "module-v1"}}], "writer": {text}}}}}"#
            ),
            &[],
        )
    };
    let operation = |text: &str| plan_text(1, one_module, &[&format!(r#""operations": [{text}]"#)]);
    for (name, text, message) in [
        (
            "a module asset with another field",
            asset(r#"{"module": "m", "destination": "lib/x.jar"}"#),
            r#"the module jar asset "m" states more than its module"#,
        ),
        (
            "a module asset that states a default",
            asset(r#"{"module": "m", "mode": 420, "classPath": true}"#),
            "states more than its module",
        ),
        (
            "an asset without destination",
            asset(r#"{"inputs": ["x"]}"#),
            "requires a destination or a module",
        ),
        (
            "an asset without inputs and recipe",
            asset(r#"{"destination": "bin/tool"}"#),
            "without inputs requires a recipe",
        ),
        (
            "inputs next to a recipe",
            asset(
                r#"{"destination": "lib/x.jar", "inputs": ["m"], "recipe": {"sources": [{"input": "m", "kind": "module", "filter": "module-v1"}]}}"#,
            ),
            "states inputs and a recipe",
        ),
        (
            "an unknown asset field",
            asset(r#"{"destination": "bin/tool", "inputs": ["x"], "producer": "remainder"}"#),
            "unknown field `producer`",
        ),
        (
            "a link",
            asset(r#"{"destination": "bin/current", "inputs": [], "symlinkTarget": "./tool"}"#),
            "unknown field `symlinkTarget`",
        ),
        (
            "a tree with normalized modes",
            asset(r#"{"destination": "t", "inputs": ["t"], "kind": "tree", "classPath": false, "normalizeTreeModes": true}"#),
            "unknown field `normalizeTreeModes`",
        ),
        (
            "a directory asset",
            asset(r#"{"destination": "lib/empty", "inputs": [], "kind": "directory"}"#),
            r#"has the kind "directory"; the packer writes only file and tree assets"#,
        ),
        (
            "the retired distribution scope",
            asset(r#"{"destination": "bin/tool", "inputs": ["x"], "scope": "distribution"}"#),
            "unknown field `scope`",
        ),
        (
            "the plugin scope",
            asset(r#"{"destination": "bin/tool", "inputs": ["x"], "scope": "plugin"}"#),
            "unknown field `scope`",
        ),
        (
            "another mode",
            asset(r#"{"destination": "bin/tool", "inputs": ["x"], "mode": 384}"#),
            "has the mode 600; the packer writes only the modes 644 and 755",
        ),
        (
            "a reusable artifact",
            plan_text(1, one_module, &[r#""reusableArtifacts": [{"label": "l", "module": "m"}]"#]),
            "unknown field `reusableArtifacts`",
        ),
        (
            "preparation roots",
            plan_text(1, one_module, &[r#""preparationRoots": ["x"]"#]),
            "unknown field `preparationRoots`",
        ),
        (
            "a recipe without sources",
            asset(r#"{"destination": "lib/x.jar", "recipe": {"sources": []}}"#),
            "requires ordered sources",
        ),
        (
            "a library source with an expansion",
            source(r#"{"input": "l", "kind": "library", "filter": "library-v1", "expansion": ["l/a.jar"]}"#),
            "unknown field `expansion`",
        ),
        (
            "a prepared manifest",
            source(r#"{"input": "p", "kind": "prepared", "filter": "prepared", "preparedManifest": {"sourceManifestPolicies": ["keep"]}}"#),
            "unknown field `preparedManifest`",
        ),
        (
            "a zip source",
            source(r#"{"input": "z", "kind": "zip", "filter": "none"}"#),
            r#"has the kind "zip""#,
        ),
        (
            "a module source with another filter",
            source(r#"{"input": "m", "kind": "module", "filter": "none"}"#),
            r#"has the filter "none"; the packer reads it only with module-v1"#,
        ),
        (
            "a lib-module option",
            source(r#"{"input": "m", "kind": "module", "filter": "module-v1", "options": ["lib-module"]}"#),
            r#"the options ["lib-module"]; only a file source has an entry"#,
        ),
        (
            "a manifest option",
            source(r#"{"input": "m", "kind": "module", "filter": "module-v1", "options": ["manifest=drop"]}"#),
            r#"the options ["manifest=drop"]"#,
        ),
        (
            "a file source without patch",
            source(r#"{"input": "d", "kind": "file", "filter": "none", "entry": "META-INF/plugin.xml"}"#),
            "it requires the option patch",
        ),
        (
            "a file source without entry",
            source(r#"{"input": "d", "kind": "file", "filter": "none", "options": ["patch"]}"#),
            r#"has the entry "" and the options ["patch"]"#,
        ),
        (
            "a boot class path rewrite",
            writer(r#"{"rewriteBootClassPath": true}"#),
            "unknown field `rewriteBootClassPath`",
        ),
        ("an output name", writer(r#"{"outputName": "x.jar"}"#), "unknown field `outputName`"),
        (
            "a coverage agent manifest",
            writer(r#"{"manifest": "coverage-agent"}"#),
            "unknown variant `coverage-agent`",
        ),
        ("an empty native library", writer(r#"{"nativeLib": ""}"#), "empty native library"),
        (
            "directory entries",
            writer(r#"{"directoryEntries": true}"#),
            "unknown field `directoryEntries`",
        ),
        (
            "false directory entries",
            writer(r#"{"directoryEntries": false}"#),
            "unknown field `directoryEntries`",
        ),
        (
            "a Kotlin operation kind",
            operation(r#"{"id": "n", "kind": "native-archive", "output": "o", "manifest": "keep"}"#),
            r#"has the kind "native-archive"; the packer executes only layout-assets"#,
        ),
        (
            "an operation without a kind",
            operation(r#"{"id": "n", "inputs": [{"artifact": "a"}], "output": "o", "manifest": "keep"}"#),
            "missing field `kind`",
        ),
        (
            "a Kotlin operation field",
            operation(
                r#"{"id": "n", "kind": "native-presigned", "inputs": [{"artifact": "a"}], "output": "o", "manifest": "keep", "filter": "library"}"#,
            ),
            "unknown field `filter`",
        ),
        (
            "a callback operation",
            operation(r#"{"id": "n", "kind": "library-layout-patches", "output": "o", "manifest": "keep", "libraryLayout": {"any": 1}}"#),
            "unknown field `libraryLayout`",
        ),
        (
            "a Kotlin field with the value null",
            operation(
                r#"{"id": "n", "kind": "layout-assets", "inputs": [{"artifact": "a"}], "output": "o", "manifest": "keep", "entry": null}"#,
            ),
            "unknown field `entry`",
        ),
        (
            "an operation that drops the manifest",
            operation(
                r#"{"id": "n", "kind": "layout-assets", "inputs": [{"artifact": "a"}], "output": "o", "manifest": "drop",
          "layoutAssets": {"format": "tree", "assets": []}}"#,
            ),
            r#"has the manifest "drop"; the packer keeps the manifest of a prepared output"#,
        ),
        (
            "a layout-assets without layout assets",
            operation(r#"{"id": "n", "kind": "layout-assets", "inputs": [{"artifact": "a"}], "output": "o", "manifest": "keep"}"#),
            r#"layout-assets operation "n" requires layoutAssets"#,
        ),
        (
            "a layout file",
            operation(
                r#"{"id": "n", "kind": "layout-assets", "output": "o", "manifest": "keep",
          "layoutAssets": {"format": "file", "root": "x.txt", "assets": []}}"#,
            ),
            "unknown variant `file`, expected `tree` or `entries`",
        ),
        (
            "an inline-text transform",
            operation(
                r#"{"id": "n", "kind": "layout-assets", "output": "o", "manifest": "keep",
          "layoutAssets": {"format": "entries", "assets": [{"destination": "x.txt", "transform": {"kind": "inline-text", "text": "1"}}]}}"#,
            ),
            "unknown variant `inline-text`",
        ),
        (
            "a root of entries",
            operation(
                r#"{"id": "n", "kind": "layout-assets", "output": "o", "manifest": "keep",
          "layoutAssets": {"format": "entries", "root": "x", "assets": []}}"#,
            ),
            "must not declare a tree root for its entries",
        ),
        (
            "preparations",
            plan_text(1, one_module, &[r#""preparations": []"#]),
            "unknown field `preparations`",
        ),
        (
            "a layout signature",
            r#"{"version": 1, "plugin": "demo", "variant": "", "layoutSignature": "s", "assets": []}"#.to_owned(),
            "unknown field `layoutSignature`",
        ),
        (
            "no version",
            r#"{"plugin": "demo", "variant": "", "assets": []}"#.to_owned(),
            "missing field `version`",
        ),
        (
            "a duplicate key",
            r#"{"version": 1, "version": 1, "plugin": "demo", "variant": "", "assets": []}"#.to_owned(),
            "duplicate field `version`",
        ),
        (
            "a nested duplicate key",
            asset(r#"{"destination": "bin/tool", "inputs": ["x"], "mode": 493, "mode": 420}"#),
            "duplicate field `mode`",
        ),
        (
            "a second document",
            format!("{} {{}}", plan_text(1, one_module, &[])),
            "trailing characters",
        ),
        (
            "null for a list",
            plan_text(1, one_module, &[r#""operations": null"#]),
            "invalid type: null, expected a sequence",
        ),
    ] {
        require_case_error(name, read_plan(&text), message);
    }
}

#[test]
fn read_names_the_file_and_the_operation() {
    let error = read_plan(&plan_text(
        1,
        r#"{"module": "m"}"#,
        &[r#""operations": [{"id": "n", "kind": "native-presigned", "inputs": [{"artifact": "a"}], "output": "o", "manifest": "keep"}]"#],
    ))
    .unwrap_err();
    assert!(
        format!("{error:#}").contains("plan.json: operation 0: "),
        "the refusal names the file and the operation: {error}"
    );
}

/// A `null` for an `Option` field is an absent key.
#[test]
fn read_treats_null_as_absent_for_an_optional_field() {
    let file = must_read_plan(&plan_text(
        1,
        r#"{"module": null, "destination": "bin/tool", "inputs": null,
      "recipe": {"sources": [{"input": "x", "kind": "module", "filter": "module-v1", "entry": null}], "writer": null},
      "mode": null, "kind": null, "classPath": null},
    {"destination": "lib/y.jar", "recipe": {"sources": [{"input": "y", "kind": "module", "filter": "module-v1"}],
      "writer": {"manifest": null, "mergeEntities": null, "nativeLib": null}}}"#,
        &[
            r#""operations": [{"id": "n", "kind": "layout-assets", "inputs": [{"artifact": "a"}], "output": "o", "manifest": "keep",
          "layoutAssets": {"format": "tree", "root": null, "assets": [{"destination": "", "sources": [0], "transform": null}]}}]"#,
        ],
    ));
    let tool = &file.assets[0];
    assert_eq!(tool.inputs, ["x"]);
    assert_eq!((tool.mode, tool.kind, tool.class_path), (DEFAULT_MODE, AssetKind::File, true));
    assert_eq!(tool.recipe.as_ref().unwrap().writer, JarWriter::default());
    assert_eq!(file.assets[1].recipe.as_ref().unwrap().writer, JarWriter::default());
    let layout = &file.operations[0].layout_assets;
    assert_eq!(layout.root, "", "a null root is an absent root");
    assert!(layout.assets[0].transform.is_none(), "a null transform is an absent transform");
}
