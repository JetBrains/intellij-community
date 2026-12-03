//! The tests of the plan file reader and the derivation. The plan corpus test of the ultimate root reads and plans every
//! checked-in plan file.

use testkit::{plan_text, require_case_error};

use crate::contract::{
    self, Artifact, ArtifactKind, AssetKind, Catalogue, Filter, LayoutAsset, LayoutAssets, LayoutTransform, LayoutTransformKind, Library,
    Manifest, Producer, Reference, Source,
};
use crate::{
    DEFAULT_MODE, Derivation, EXECUTABLE_MODE, JarWriter, ManifestPolicy, OperationKind, PlanFile, derive, module_jar_asset, read,
};

mod assets;
mod derivation;
mod reader;

fn read_plan(text: &str) -> anyhow::Result<PlanFile> {
    let directory = tempfile::tempdir().unwrap();
    let file = directory.path().join("plan.json");
    std::fs::write(&file, text).unwrap();
    read(&file)
}

fn must_read_plan(text: &str) -> PlanFile {
    read_plan(text).unwrap_or_else(|error| panic!("{error}"))
}

/// The IDs of the catalogue artifacts, in their order.
fn artifact_ids(catalogue: &Catalogue) -> Vec<&str> {
    catalogue.artifacts.iter().map(|artifact| artifact.id.as_str()).collect()
}

fn file_artifact(id: &str) -> Artifact {
    Artifact {
        id: id.to_owned(),
        kind: ArtifactKind::File,
        root: format!("inputs/{}", id.replace('/', "_")),
    }
}

fn directory_artifact(id: &str) -> Artifact {
    Artifact {
        id: id.to_owned(),
        kind: ArtifactKind::Directory,
        root: format!("inputs/{id}"),
    }
}

fn catalogue(artifacts: Vec<Artifact>) -> Catalogue {
    Catalogue {
        version: contract::VERSION,
        artifacts,
        libraries: Vec::new(),
    }
}

fn strings(values: &[&str]) -> Vec<String> {
    values.iter().map(|value| (*value).to_owned()).collect()
}

/// A layout-assets entries operation over the raw input. Its output is the one prepared source of [`FILTERED_JAR`].
const ENTRIES_OPERATION: &str = r#"{"id": "filter", "kind": "layout-assets", "inputs": [{"artifact": "raw"}], "output": "filtered", "manifest": "keep", "layoutAssets": {"format": "entries", "assets": [{"destination": "raw.txt", "sources": [0]}]}}"#;

const ENTRIES_SECTION: &str = r#""operations": [{"id": "filter", "kind": "layout-assets", "inputs": [{"artifact": "raw"}], "output": "filtered", "manifest": "keep", "layoutAssets": {"format": "entries", "assets": [{"destination": "raw.txt", "sources": [0]}]}}]"#;

const FILTERED_JAR: &str = r#"{"destination": "lib/main.jar", "recipe": {"sources": [{"input": "filtered", "kind": "prepared", "filter": "prepared"}], "writer": {"manifest": "drop"}}}"#;

const RT_RECIPE: &str =
    r#"{"sources": [{"input": "demo.rt", "kind": "module", "filter": "module-v1"}], "writer": {"mergeEntities": true}}"#;

/// A reused natives jar and its native tree next to the jar.
const NATIVES: &str = r#"{"destination": "lib/modules/demo.natives.jar", "recipe": {"sources": [{"input": "demo.natives", "kind": "module", "filter": "module-v1"}], "writer": {"mergeEntities": true, "nativeLib": "native"}}},
  {"destination": "lib/native", "inputs": ["native-tree:demo.natives"], "kind": "tree", "classPath": false}"#;

fn derive_plan(text: &str, inputs: &Catalogue, version: u32, independent_modules: &[&str]) -> anyhow::Result<Derivation> {
    derive_refusing(text, inputs, version, independent_modules, &[])
}

fn derive_refusing(
    text: &str,
    inputs: &Catalogue,
    version: u32,
    independent_modules: &[&str],
    refused_modules: &[&str],
) -> anyhow::Result<Derivation> {
    derive(
        &must_read_plan(text),
        inputs,
        version,
        &strings(independent_modules),
        &strings(refused_modules),
    )
}

fn must_derive(text: &str, inputs: &Catalogue, version: u32, independent_modules: &[&str]) -> Derivation {
    derive_plan(text, inputs, version, independent_modules).unwrap_or_else(|error| panic!("{error}"))
}

fn expect_error(result: anyhow::Result<Derivation>, message: &str) {
    match result {
        Ok(_) => panic!("expected {message:?}, got a derivation"),
        Err(error) => assert!(format!("{error:#}").contains(message), "expected {message:?}, got {error:#}"),
    }
}

fn row(destination: &str, producer: Producer, artifact: &str) -> contract::Asset {
    contract::Asset {
        destination: destination.to_owned(),
        producer,
        artifact: artifact.to_owned(),
        ..contract::Asset::default()
    }
}

fn tree_row(destination: &str, producer: Producer, artifact: &str) -> contract::Asset {
    contract::Asset {
        kind: AssetKind::Tree,
        class_path: Some(false),
        ..row(destination, producer, artifact)
    }
}

fn jar(destination: &str, sources: Vec<Source>) -> contract::Operation {
    contract::Operation::Jar {
        destination: destination.to_owned(),
        mode: DEFAULT_MODE,
        sources,
        merge_entities: false,
    }
}

fn archive(input: &str, filter: Filter, manifest: Manifest) -> Source {
    Source::Archive {
        input: Reference::artifact(input),
        filter,
        manifest,
    }
}

fn layout_source(inputs: &[&str], assets: Vec<LayoutAsset>) -> Source {
    Source::Layout(LayoutAssets {
        inputs: inputs.iter().map(|input| Reference::artifact(*input)).collect(),
        assets,
    })
}

/// The one layout asset of [`ENTRIES_OPERATION`]: the plain copy of the raw input at `raw.txt`.
fn raw_entry() -> LayoutAsset {
    LayoutAsset {
        destination: "raw.txt".to_owned(),
        sources: vec![0],
        transform: None,
        mode: 0,
    }
}

fn transform_asset(sources: Vec<usize>, transform: LayoutTransform) -> LayoutAsset {
    LayoutAsset {
        destination: String::new(),
        sources,
        transform: Some(transform),
        mode: 0,
    }
}

fn transform(kind: LayoutTransformKind) -> LayoutTransform {
    LayoutTransform {
        kind,
        strip_components: 0,
        mappings: Vec::new(),
        includes: Vec::new(),
        executables: Vec::new(),
    }
}

/// Fails unless `derive` refuses the module list of each case with the message of the case.
#[track_caller]
fn require_module_list_errors(cases: &[(&str, &[&str], &str)], derive: impl Fn(&[&str]) -> anyhow::Result<Derivation>) {
    for (name, modules, message) in cases {
        require_case_error(name, derive(modules), message);
    }
}
