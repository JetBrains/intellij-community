#![allow(clippy::cast_possible_truncation, reason = "a fixture writes small lengths into record fields")]

use std::path::Path;

use serde_json::{Value, json};
use testkit::{WorkingDirectory, write_file};

use crate::test_support::*;

mod layout;
mod packed;
mod trees;

fn plugin_component_args() -> Vec<String> {
    let mut args = base_args("--plugin-component=component-spec.json");
    args.push("--plugin-classpath-part=component.plugin-classpath-part".into());
    args
}

#[track_caller]
fn assert_no_outputs() {
    for file in ["component.json", "component.plugin-classpath-part"] {
        assert!(!exists(file), "a refused component wrote {file}");
    }
}

/// Runs the plugin component mode and fails unless the case `name` fails with an error that holds each of `messages`
/// and writes no output.
#[track_caller]
fn require_refused(name: &str, messages: &[&str]) {
    let outcome = run_collector(&plugin_component_args());
    assert!(
        outcome.code != 0 && messages.iter().all(|message| outcome.errors.contains(message)),
        "{name}: exit {}, error {:?}, expected {messages:?}",
        outcome.code,
        outcome.errors
    );
    assert_no_outputs();
}

#[track_caller]
fn assert_class_path_part(expected: &[u8]) {
    assert_eq!(std::fs::read("component.plugin-classpath-part").unwrap(), expected);
}

/// The packed shape of `_dev_plugin`: three jars, one of them below `lib/modules/`, and two copied files. A pattern of
/// `executables` names the first copied file.
fn packed_spec(with_files: bool) -> Value {
    let mut spec = json!({
        "version": 1,
        "pluginDirectory": "plugins/json",
        "descriptor": "metadata/plugin.xml",
        "jars": [
            {"destination": "lib/json-rpc-1.0.jar", "source": "payload/json-rpc-1.0.jar", "metadata": "metadata/rpc.json"},
            {"destination": "lib/json.jar", "source": "payload/intellij.json.jar", "metadata": "metadata/main.json"},
            {"destination": "lib/modules/intellij.json.split.jar", "source": "payload/intellij.json.split.jar", "metadata": "metadata/split.json"},
        ],
    });
    if with_files {
        spec["files"] = json!([
            {"destination": "bin/helper.sh", "source": "resources/helper.sh"},
            {"destination": "openui/renderer.zip", "source": "resources/renderer.zip"},
        ]);
        spec["executables"] = json!(["bin/*.sh"]);
    }
    spec
}

/// The copied files of the packed fixture share this content, so the inventory hashes it once per source.
const COPIED_FILE_TEXT: &str = "#!/bin/sh\n";

fn write_packed_fixture(spec: &Value) {
    for (metadata, entry) in [
        ("metadata/rpc.json", file_entry("json-rpc-1.0.jar", 30, 15, 0o644)),
        ("metadata/main.json", file_entry("intellij.json.jar", 10, 12, 0o600)),
        ("metadata/split.json", file_entry("intellij.json.split.jar", 20, 13, 0o644)),
    ] {
        write_inventory(metadata, &[entry]);
    }
    write_file("metadata/plugin.xml", "<idea-plugin/>\n");
    write_file("resources/helper.sh", COPIED_FILE_TEXT);
    write_file("resources/renderer.zip", COPIED_FILE_TEXT);
    write_json("component-spec.json", spec);
}

/// The spec of a packed plugin with one copied tree, `tree/web` at `web`.
fn tree_spec() -> Value {
    let mut spec = packed_spec(false);
    spec["files"] = json!([{"destination": "web", "source": "tree/web", "tree": true}]);
    spec
}

/// A tree with a nested file, with the modes that a Bazel action or a umask can leave: read-only files, one of them with
/// the executable bits, and one file and one directory with a mode of their own.
#[cfg(unix)]
fn write_tree_fixture() {
    use std::os::unix::fs::PermissionsExt;

    write_packed_fixture(&tree_spec());
    for (name, text, mode) in [
        ("tree/web/index.html", "<html/>\n", 0o444),
        ("tree/web/assets/app.js", "app\n", 0o600),
        ("tree/web/bin/run.sh", "#!/bin/sh\n", 0o555),
    ] {
        write_file(name, text);
        std::fs::set_permissions(name, std::fs::Permissions::from_mode(mode)).unwrap();
    }
    for (name, mode) in [("tree/web/assets", 0o700), ("tree/web/bin", 0o555), ("tree/web", 0o755)] {
        std::fs::set_permissions(name, std::fs::Permissions::from_mode(mode)).unwrap();
    }
}

/// The layout of the packed fixture: the split module keeps its jar, and a second module merges into the main jar.
const PACKED_LAYOUT: &str = r#"{
  "version": 1,
  "descriptorModule": "intellij.json",
  "contentModules": [
    {"name": "intellij.json.split", "loading": "optional", "placement": {"jar": "lib/modules/intellij.json.split.jar"}},
    {"name": "intellij.json.merged", "loading": "required", "placement": "mainJar"}
  ]
}"#;

/// The packed fixture of an `ij_plugin` target: the content module jars name their module, and the layout places them.
fn layout_spec() -> Value {
    let mut spec = packed_spec(false);
    spec["layout"] = json!("metadata/layout.json");
    spec["jars"][2] =
        json!({"module": "intellij.json.split", "source": "payload/intellij.json.split.jar", "metadata": "metadata/split.json"});
    spec["jars"]
        .as_array_mut()
        .unwrap()
        .push(json!({"module": "intellij.json.merged", "source": "payload/intellij.json.merged.jar", "metadata": "metadata/merged.json"}));
    spec
}

fn write_layout_fixture(spec: &Value) {
    write_packed_fixture(spec);
    write_inventory("metadata/merged.json", &[file_entry("intellij.json.merged.jar", 40, 16, 0o644)]);
    write_file("metadata/layout.json", PACKED_LAYOUT);
}
