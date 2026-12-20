//! Tests of the packed plugin component: the manifest, the class path and the spec shape.

use super::*;

#[test]
fn packed_component_writes_the_manifest_and_the_classpath() {
    let _directory = WorkingDirectory::enter();
    write_packed_fixture(&packed_spec(true));
    let mut args = plugin_component_args();
    args.push("--trace-file=component.spans.json".into());
    let outcome = run_collector(&args);
    outcome.assert_success();
    let manifest = read_json("component.json");
    assert_eq!(
        [&manifest["plugin"], &manifest["os"], &manifest["arch"]],
        [&json!(true), &json!("linux"), &json!("x64")]
    );
    let copied_hash = xxh3::hash_file(Path::new("resources/helper.sh")).unwrap();
    let entries = manifest_entries("component.json");
    assert_eq!(
        entries,
        [
            json!({"relativePath": "plugins/json/bin/helper.sh", "type": "component-file", "hash": copied_hash, "executable": true, "source": "resources/helper.sh"}),
            json!({"relativePath": "plugins/json/lib/json-rpc-1.0.jar", "type": "component-file", "hash": 30, "source": "payload/json-rpc-1.0.jar"}),
            json!({"relativePath": "plugins/json/lib/json.jar", "type": "component-file", "hash": 10, "source": "payload/intellij.json.jar", "mode": 0o600}),
            json!({"relativePath": "plugins/json/lib/modules/intellij.json.split.jar", "type": "component-file", "hash": 20, "source": "payload/intellij.json.split.jar"}),
            json!({"relativePath": "plugins/json/openui/renderer.zip", "type": "component-file", "hash": copied_hash, "source": "resources/renderer.zip"}),
        ]
        .into_iter()
        .map(|entry| (entry["relativePath"].as_str().unwrap().to_owned(), entry))
        .collect()
    );
    // The main jar goes first by the plugin name and the versioned library last. The `lib/modules` jar and the
    // copied files are absent.
    assert_class_path_part(&class_path_fixture("json", &["lib/json.jar", "lib/json-rpc-1.0.jar"]));
    assert!(!exists("payload"), "the collector read or wrote the payload");
    // The jar payloads stay unread. The inventory hashes the two copied files.
    let copied_bytes = (2 * COPIED_FILE_TEXT.len()).to_string();
    for span in read_spans("component.spans.json") {
        let expected = if span_name(&span) == "inventory build component" {
            copied_bytes.as_str()
        } else {
            "0"
        };
        assert_eq!(span_tag(&span, "byteCount"), Some(expected), "{span}");
        if span_name(&span) == "inventory build component" {
            assert_eq!(span_tag(&span, "fileCount"), Some("5"), "{span}");
        }
    }
    assert_eq!(outcome.errors, "", "a run that succeeds writes nothing");
}

#[test]
fn packed_component_writes_jars_only() {
    let _directory = WorkingDirectory::enter();
    write_packed_fixture(&packed_spec(false));
    let mut args = plugin_component_args();
    args.push("--trace-file=component.spans.json".into());
    let outcome = run_collector(&args);
    outcome.assert_success();
    assert_eq!(manifest_entries("component.json").len(), 3, "the manifest lists more than the jars");
    for span in read_spans("component.spans.json") {
        assert_eq!(span_tag(&span, "byteCount"), Some("0"), "payload reads were reported: {span}");
    }
    assert_eq!(outcome.errors, "", "a run that succeeds writes nothing");
}

#[test]
fn packed_component_accepts_the_declared_spec_shape() {
    let _directory = WorkingDirectory::enter();
    write_packed_fixture(&packed_spec(true));
    write_file(
        "component-spec.json",
        r#"{"version": 1, "pluginDirectory": "plugins/json", "descriptor": "metadata/plugin.xml",
 "jars": [{"destination": "lib/json.jar", "source": "payload/intellij.json.jar", "metadata": "metadata/main.json"}]}"#,
    );
    run_collector(&plugin_component_args()).assert_success();
    assert_class_path_part(&class_path_fixture("json", &["lib/json.jar"]));
}

#[test]
fn packed_component_keeps_the_descriptor_bytes() {
    let _directory = WorkingDirectory::enter();
    write_packed_fixture(&packed_spec(true));
    let descriptor = "<idea-plugin>\n  <id>json</id>\n  <description><![CDATA[<b>x</b>]]></description>\n</idea-plugin>";
    write_file("metadata/plugin.xml", descriptor);
    run_collector(&plugin_component_args()).assert_success();
    let mut prefix = vec![0, 2, 0, 4];
    prefix.extend_from_slice(b"json");
    prefix.extend_from_slice(&(descriptor.len() as u32).to_be_bytes());
    prefix.extend_from_slice(descriptor.as_bytes());
    let actual = std::fs::read("component.plugin-classpath-part").unwrap();
    assert!(actual.starts_with(&prefix), "classpath {actual:x?}");
}

/// The collector checks the manifest path as an output, so the parser keeps the declared slash form.
#[test]
fn the_parse_keeps_the_declared_manifest_path_of_a_plugin_component() {
    let _directory = WorkingDirectory::enter();
    write_packed_fixture(&packed_spec(true));
    let args = [
        "--component-manifest=out/component.json",
        "--kind=plugins_json",
        "--platform-neutral",
        "--plugin-component=component-spec.json",
        "--plugin-classpath-part=component.plugin-classpath-part",
    ];
    let options = crate::parse_options(args.map(std::ffi::OsString::from)).unwrap();
    assert_eq!(options.manifest, "out/component.json");
}

#[test]
fn packed_component_is_platform_neutral() {
    let _directory = WorkingDirectory::enter();
    write_packed_fixture(&packed_spec(true));
    run_collector(&[
        "--component-manifest=component.json",
        "--kind=plugins_json",
        "--platform-neutral",
        "--plugin-component=component-spec.json",
        "--plugin-classpath-part=component.plugin-classpath-part",
    ])
    .assert_success();
    let manifest = read_json("component.json");
    assert_eq!(
        [&manifest["os"], &manifest["arch"], &manifest["kind"]],
        [&json!(""), &json!(""), &json!("plugins_json")]
    );
}

#[test]
fn packed_component_refuses_stale_inputs() {
    type Change = fn(&mut Value);
    let scenarios: [(&str, Change, &str); 24] = [
        (
            "version",
            |spec| spec["version"] = json!(2),
            "unsupported packed plugin component version",
        ),
        (
            "mixed shape",
            |spec| spec["assets"] = json!("metadata/assets.json"),
            "unknown field `assets`",
        ),
        (
            "mixed remainder",
            |spec| spec["remainder"] = json!({"directory": "payload/remainder", "metadata": "metadata/remainder.json"}),
            "unknown field `remainder`",
        ),
        ("no jars", |spec| spec["jars"] = json!([]), "at least one jar"),
        (
            "files without jars",
            |spec| {
                spec.as_object_mut().unwrap().remove("jars");
            },
            "requires jars",
        ),
        (
            "plugin escape",
            |spec| spec["pluginDirectory"] = json!("plugins/../outside"),
            "pluginDirectory",
        ),
        (
            "escaping destination",
            |spec| spec["jars"][0]["destination"] = json!("../outside.jar"),
            "invalid relative path",
        ),
        (
            "case collision",
            |spec| spec["jars"][0]["destination"] = json!("lib/JSON.jar"),
            "conflicting plugin destinations",
        ),
        (
            "metadata for another jar",
            |spec| spec["jars"][0]["metadata"] = spec["jars"][1]["metadata"].clone(),
            "exactly one regular file",
        ),
        (
            "missing metadata",
            |spec| spec["jars"][0]["metadata"] = json!("metadata/missing.json"),
            "missing.json",
        ),
        (
            "missing descriptor",
            |spec| spec["descriptor"] = json!("metadata/missing.xml"),
            "missing.xml",
        ),
        (
            "descriptor in payload",
            |spec| spec["descriptor"] = json!("payload/intellij.json.jar"),
            "overlaps payload",
        ),
        (
            "empty descriptor",
            |spec| spec["descriptor"] = json!(""),
            "invalid declared artifact path",
        ),
        (
            "absent descriptor",
            |spec| {
                spec.as_object_mut().unwrap().remove("descriptor");
            },
            "invalid declared artifact path",
        ),
        (
            "empty source",
            |spec| spec["jars"][0]["source"] = json!(""),
            "invalid declared artifact path",
        ),
        (
            "file at a jar destination",
            |spec| spec["files"][0]["destination"] = json!("lib/json.jar"),
            "conflicting plugin destinations: lib/json.jar and lib/json.jar",
        ),
        (
            "file case collision",
            |spec| spec["files"][1]["destination"] = json!("bin/Helper.sh"),
            "conflicting plugin destinations",
        ),
        (
            "file below a jar",
            |spec| spec["files"][0]["destination"] = json!("lib/json.jar/helper.sh"),
            "lib/json.jar contains lib/json.jar/helper.sh",
        ),
        (
            "jar below a file",
            |spec| spec["files"][0]["destination"] = json!("lib"),
            "lib contains lib/json-rpc-1.0.jar",
        ),
        (
            "file directory spelled twice",
            |spec| spec["files"][1]["destination"] = json!("Bin/renderer.zip"),
            "conflicting plugin destinations: bin and Bin",
        ),
        (
            "escaping file destination",
            |spec| spec["files"][0]["destination"] = json!("../helper.sh"),
            "invalid relative path",
        ),
        (
            "empty file source",
            |spec| spec["files"][0]["source"] = json!(""),
            "invalid declared artifact path",
        ),
        (
            "missing file source",
            |spec| spec["files"][0]["source"] = json!("resources/missing.sh"),
            "is not a regular file: resources/missing.sh",
        ),
        (
            "directory file source",
            |spec| spec["files"][0]["source"] = json!("resources"),
            "is not a regular file: resources",
        ),
    ];
    for (name, change, message) in scenarios {
        let _directory = WorkingDirectory::enter();
        let mut spec = packed_spec(true);
        write_packed_fixture(&spec);
        change(&mut spec);
        write_json("component-spec.json", &spec);
        require_refused(name, &[message]);
    }
    let _directory = WorkingDirectory::enter();
    let mut spec = packed_spec(true);
    write_packed_fixture(&spec);
    spec["files"][0]["source"] = spec["descriptor"].clone();
    write_json("component-spec.json", &spec);
    run_collector(&plugin_component_args()).assert_error("overlaps payload");
}

/// A spec refuses unknown keys and `refusedModules` without a layout.
#[test]
fn a_spec_takes_only_the_keys_of_its_shape() {
    let _directory = WorkingDirectory::enter();
    let mut spec = packed_spec(false);
    spec["independent"] = json!([]);
    write_json("component-spec.json", &spec);
    run_collector(&plugin_component_args()).assert_error("unknown field `independent`");
    let mut spec = packed_spec(false);
    spec["refusedModules"] = json!([]);
    write_json("component-spec.json", &spec);
    run_collector(&plugin_component_args()).assert_error("names refused modules only with a layout");
    write_json(
        "component-spec.json",
        &json!({"version": 1, "pluginDirectory": "plugins/demo", "extra": 1}),
    );
    run_collector(&plugin_component_args()).assert_error("unknown field");
}

#[test]
fn copied_lib_jars_with_class_path_populate_the_plugin_classpath_record() {
    let _directory = WorkingDirectory::enter();
    write_file("metadata/plugin.xml", "<idea-plugin><id>external</id></idea-plugin>\n");
    write_file("payload/external.jar", "jar-bytes");
    write_file("payload/extra.txt", "extra");
    write_json(
        "component-spec.json",
        &json!({
            "version": 1,
            "pluginDirectory": "plugins/external",
            "descriptor": "metadata/plugin.xml",
            "jars": [],
            "files": [
                {"destination": "lib/external.jar", "source": "payload/external.jar", "classPath": true},
                {"destination": "lib/extra.txt", "source": "payload/extra.txt", "classPath": false},
            ],
        }),
    );
    run_collector(&plugin_component_args()).assert_success();
    let classpath = std::fs::read("component.plugin-classpath-part").unwrap();
    let expected =
        component::plugin_classpath::record("external", b"<idea-plugin><id>external</id></idea-plugin>\n", &["lib/external.jar"]).unwrap();
    assert_eq!(classpath, expected);
}

#[test]
fn copied_tree_refuses_class_path() {
    let _directory = WorkingDirectory::enter();
    write_file("metadata/plugin.xml", "<idea-plugin><id>external</id></idea-plugin>\n");
    write_file("payload/tree/a.jar", "jar-bytes");
    write_json(
        "component-spec.json",
        &json!({
            "version": 1,
            "pluginDirectory": "plugins/external",
            "descriptor": "metadata/plugin.xml",
            "jars": [],
            "files": [
                {"destination": "lib/tree.jar", "source": "payload/tree", "tree": true, "classPath": true},
            ],
        }),
    );
    run_collector(&plugin_component_args()).assert_error("must not set classPath");
}

#[test]
fn metadata_trees_collect_entries_and_respect_root_and_skip_if_empty() {
    let _directory = WorkingDirectory::enter();
    write_packed_fixture(&packed_spec(false));
    write_inventory(
        "metadata/archive-tree.json",
        &[
            directory_entry("tree", 0o755),
            directory_entry("tree/bin", 0o755),
            file_entry("tree/bin/tool", 41, 8, 0o755),
            symlink_entry("tree/bin/tool-link", "tool"),
        ],
    );
    write_inventory("metadata/empty-native.json", &[directory_entry("native", 0o755)]);
    write_inventory("metadata/empty-kept.json", &[directory_entry("tree", 0o755)]);
    write_inventory(
        "metadata/native.json",
        &[directory_entry("native", 0o755), file_entry("native/libjna.so", 52, 16, 0o644)],
    );
    let mut spec = packed_spec(false);
    spec["metadataTrees"] = json!([
        {
            "destination": "unpacked",
            "source": "trees/archive/tree",
            "metadata": "metadata/archive-tree.json",
            "root": "tree",
            "skipIfEmpty": false,
        },
        {
            "destination": "kept-empty",
            "source": "trees/empty-kept/tree",
            "metadata": "metadata/empty-kept.json",
            "root": "tree",
            "skipIfEmpty": false,
        },
        {
            "destination": "lib/empty-native",
            "source": "trees/empty-native/native",
            "metadata": "metadata/empty-native.json",
            "root": "native",
            "skipIfEmpty": true,
        },
        {
            "destination": "lib/native",
            "source": "trees/native/native",
            "metadata": "metadata/native.json",
            "root": "native",
            "skipIfEmpty": true,
        },
    ]);
    spec["emptyDirs"] = json!(["optional-dir"]);
    write_json("component-spec.json", &spec);

    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    assert_eq!(
        entries.get("plugins/json/unpacked/bin"),
        Some(&json!({"relativePath": "plugins/json/unpacked/bin", "type": "directory", "mode": 0o755})),
    );
    assert_eq!(
        entries.get("plugins/json/unpacked/bin/tool"),
        Some(&json!({
            "relativePath": "plugins/json/unpacked/bin/tool",
            "type": "component-file",
            "hash": 41,
            "executable": true,
            "source": "trees/archive/tree/bin/tool",
        })),
    );
    assert_eq!(
        entries.get("plugins/json/unpacked/bin/tool-link"),
        Some(&json!({
            "relativePath": "plugins/json/unpacked/bin/tool-link",
            "type": "symlink",
            "hash": filemeta::hash_symlink_target("tool"),
            "symlinkTarget": "tool",
        })),
    );
    assert_eq!(
        entries.get("plugins/json/kept-empty"),
        Some(&json!({"relativePath": "plugins/json/kept-empty", "type": "directory", "mode": 0o755})),
    );
    assert_eq!(
        entries.get("plugins/json/lib/native/libjna.so"),
        Some(&json!({
            "relativePath": "plugins/json/lib/native/libjna.so",
            "type": "component-file",
            "hash": 52,
            "source": "trees/native/native/libjna.so",
        })),
    );
    assert!(!entries.contains_key("plugins/json/lib/empty-native"));
    assert_eq!(
        entries.get("plugins/json/optional-dir"),
        Some(&json!({"relativePath": "plugins/json/optional-dir", "type": "directory", "mode": 0o755})),
    );
}

#[test]
fn metadata_tree_refuses_missing_root_directory_entry() {
    let _directory = WorkingDirectory::enter();
    write_packed_fixture(&packed_spec(false));
    write_inventory("metadata/no-root.json", &[file_entry("tree/a.txt", 1, 1, 0o644)]);
    let mut spec = packed_spec(false);
    spec["metadataTrees"] = json!([
        {
            "destination": "unpacked",
            "source": "trees/no-root/tree",
            "metadata": "metadata/no-root.json",
            "root": "tree",
            "skipIfEmpty": false,
        },
    ]);
    write_json("component-spec.json", &spec);
    run_collector(&plugin_component_args()).assert_error("requires root directory metadata");
}

#[test]
fn metadata_tree_refuses_a_collision_with_another_destination() {
    let _directory = WorkingDirectory::enter();
    write_packed_fixture(&packed_spec(false));
    let root = directory_entry("tree", 0o755);
    for (name, file) in [("same", "json.jar"), ("casing", "JSON.jar"), ("below", "json.jar/a.txt")] {
        let mut inventory = vec![root.clone()];
        if let Some((parent, _)) = file.split_once('/') {
            inventory.push(directory_entry(&format!("tree/{parent}"), 0o755));
        }
        inventory.push(file_entry(&format!("tree/{file}"), 1, 1, 0o644));
        write_inventory("metadata/tree.json", &inventory);
        let mut spec = packed_spec(false);
        spec["metadataTrees"] = json!([{
            "destination": "lib",
            "source": "trees/tree",
            "metadata": "metadata/tree.json",
            "root": "tree",
            "skipIfEmpty": false,
        }]);
        write_json("component-spec.json", &spec);
        require_refused(name, &["conflicting plugin destinations"]);
    }
}
