//! Tests of the omitted assets, the descriptor assets and a plan without assets.

use super::*;

/// The chain names the modules its product mode refuses. An asset whose every module is refused is omitted: no row, no
/// classpath jar, no operation, and the inputs that only it reads leave the catalogue of the derivation. An asset that
/// merges a refused module with a kept one stays whole, and a jar without a module is never omitted. A refused module
/// whose jar the chain reuses is omitted as well.
#[test]
fn derive_omits_an_asset_whose_every_module_is_refused() {
    let backend = r#"{"input": "demo.backend", "kind": "module", "filter": "module-v1"}"#;
    let only = r#"{"input": "demo.only", "kind": "module", "filter": "module-v1"}"#;
    let main = r#"{"input": "demo.main", "kind": "module", "filter": "module-v1"}"#;
    let library = r#"{"input": "@lib//:demo-lib", "kind": "library", "filter": "library-v1"}"#;
    let assets = format!(
        r#"{{"module": "demo.content"}}, {{"module": "demo.shared"}},
    {{"destination": "lib/backend.jar", "recipe": {{"sources": [{backend}, {only}], "writer": {{"mergeEntities": true}}}}}},
    {{"destination": "lib/demo.jar", "recipe": {{"sources": [{main}, {backend}], "writer": {{"mergeEntities": true}}}}}},
    {{"destination": "lib/demo-lib.jar", "recipe": {{"sources": [{library}], "writer": {{"mergeEntities": true}}}}}},
    {FILTERED_JAR}"#
    );
    let mut inputs = catalogue(vec![
        file_artifact("demo.backend"),
        file_artifact("demo.only"),
        file_artifact("demo.main"),
        file_artifact("@lib//:demo-lib/a.jar"),
        file_artifact("raw"),
    ]);
    inputs.libraries = vec![Library {
        id: "@lib//:demo-lib".to_owned(),
        files: vec![Reference::artifact("@lib//:demo-lib/a.jar")],
    }];
    let text = plan_text(1, &assets, &[ENTRIES_SECTION]);
    let refused = ["demo.backend", "demo.only", "demo.content"];
    let derivation =
        derive_refusing(&text, &inputs, 1, &["demo.content", "demo.shared"], &refused).unwrap_or_else(|error| panic!("{error}"));
    assert_eq!(
        derivation.assets,
        [
            row("lib/modules/demo.shared.jar", Producer::Independent, "demo.shared"),
            row("lib/demo.jar", Producer::Remainder, ""),
            row("lib/demo-lib.jar", Producer::Remainder, ""),
            row("lib/main.jar", Producer::Remainder, ""),
        ]
    );
    assert_eq!(derivation.recipe.assets, derivation.assets);
    assert_eq!(
        derivation
            .recipe
            .operations
            .iter()
            .map(contract::Operation::destination)
            .collect::<Vec<_>>(),
        ["lib/demo.jar", "lib/demo-lib.jar", "lib/main.jar"]
    );
    assert_eq!(
        artifact_ids(&derivation.catalogue),
        ["demo.backend", "demo.main", "@lib//:demo-lib/a.jar", "raw"],
        "the module input that only the omitted jar reads left the catalogue, and the merged input stayed"
    );

    // Without a refusal the same plan derives every asset, so the refused list alone changes the derivation.
    let complete = derive_plan(&text, &inputs, 1, &["demo.content", "demo.shared"]).unwrap_or_else(|error| panic!("{error}"));
    assert_eq!(complete.assets.len(), 6);
    assert_eq!(complete.catalogue.artifacts.len(), 5);

    require_module_list_errors(
        &[
            (
                "a module without an asset",
                &["demo.other"],
                r#"refused module "demo.other" matches no asset of the plan"#,
            ),
            (
                "a module named twice",
                &["demo.backend", "demo.backend"],
                r#"refused module "demo.backend" is named twice"#,
            ),
            ("an empty module", &[""], "a refused module requires a name"),
        ],
        |refused| derive_refusing(&text, &inputs, 1, &["demo.content", "demo.shared"], refused),
    );
}

/// A plan whose main jar patches the produced descriptor, beside a program and a library jar.
const DESCRIPTOR_PLAN: &str = r#"{
  "version": 1, "plugin": "example", "variant": "",
  "assets": [
    {"destination": "lib/example.jar", "recipe": {"sources": [
      {"input": "descriptor:example", "kind": "file", "filter": "none", "entry": "META-INF/plugin.xml", "options": ["patch"]},
      {"input": "example.main", "kind": "module", "filter": "module-v1"}
    ], "writer": {"mergeEntities": true}}},
    {"destination": "lib/util.jar", "recipe": {"sources": [{"input": "util", "kind": "library", "filter": "library-v1"}], "writer": {"mergeEntities": true}}},
    {"destination": "bin/tool", "inputs": ["tool"], "mode": 493, "classPath": false}
  ]
}"#;

#[test]
fn the_descriptor_assets_are_the_assets_with_a_descriptor_input() {
    let plan = must_read_plan(DESCRIPTOR_PLAN);
    assert_eq!(crate::descriptor_assets(&plan), ["lib/example.jar"]);
    let without = must_read_plan(&DESCRIPTOR_PLAN.replace("descriptor:example", "example.resources"));
    assert_eq!(crate::descriptor_assets(&without), Vec::<&str>::new());
}

/// The plan without an asset keeps every other asset, and its catalogue keeps only the inputs that they read. A library
/// that a kept asset reads keeps its member files.
#[test]
fn a_plan_without_assets_keeps_the_inputs_of_the_other_assets() {
    let plan = must_read_plan(DESCRIPTOR_PLAN);
    let catalogue = Catalogue {
        version: 1,
        artifacts: ["example.main", "util-1.jar", "tool"].map(file_artifact).to_vec(),
        libraries: vec![Library {
            id: "util".to_owned(),
            files: vec![Reference::artifact("util-1.jar")],
        }],
    };
    let (kept, kept_catalogue) = crate::without_assets(&plan, &catalogue, &["lib/example.jar".to_owned()]).unwrap();
    assert_eq!(
        kept.assets.iter().map(|asset| asset.destination.as_str()).collect::<Vec<_>>(),
        ["lib/util.jar", "bin/tool"]
    );
    assert_eq!(artifact_ids(&kept_catalogue), ["util-1.jar", "tool"]);
    assert_eq!(kept_catalogue.libraries.len(), 1);
    let error = crate::without_assets(&plan, &catalogue, &["lib/absent.jar".to_owned()]).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        r#"plugin "example": the excluded asset "lib/absent.jar" is no asset of the plan"#
    );
}
