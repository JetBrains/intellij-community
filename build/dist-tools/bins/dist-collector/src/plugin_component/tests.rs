#![allow(clippy::cast_possible_truncation, reason = "a fixture writes small lengths into record fields")]

use std::path::Path;

#[cfg(unix)]
use filemeta::Entry;
use serde_json::{Value, json};
use testkit::{WorkingDirectory, write_file};

use crate::test_support::*;

#[cfg(unix)]
fn asset(destination: &str, producer: &str) -> Value {
    json!({"destination": destination, "producer": producer})
}

#[cfg(unix)]
fn independent_asset(destination: &str, artifact: &str) -> Value {
    json!({"destination": destination, "producer": "independent", "artifact": artifact})
}

/// A remainder asset of the kind `kind` that joins no classpath.
#[cfg(unix)]
fn excluded_asset(destination: &str, kind: &str) -> Value {
    json!({"destination": destination, "producer": "remainder", "kind": kind, "classPath": false})
}

/// The entry of a symbolic link with the target `target`, as the packer inventories it.
#[cfg(unix)]
fn inspected_link(relative_path: &str, target: &str) -> Entry {
    let directory = tempfile::tempdir().unwrap();
    let link = directory.path().join("link");
    std::os::unix::fs::symlink(target, &link).unwrap();
    filemeta::inspect(&link, relative_path).unwrap()
}

/// The prepared shape of `dev_plugin_component`: a remainder with a jar, a program and a link, and one reused jar
/// that two assets place.
#[cfg(unix)]
struct Prepared {
    spec: Value,
    assets: Vec<Value>,
    remainder: Vec<Entry>,
}

#[cfg(unix)]
impl Prepared {
    fn new() -> Self {
        let fixture = Self {
            spec: json!({
                "version": 1,
                "pluginDirectory": "plugins/demo",
                "remainder": {"directory": "payload/remainder", "metadata": "metadata/remainder.json"},
                "assets": "metadata/assets.json",
                "descriptor": "metadata/plugin.xml",
                "independent": [{
                    "artifact": "shared",
                    "source": "payload/shared.jar",
                    "metadata": "metadata/shared.json",
                    "relativePath": "shared.jar",
                }],
            }),
            assets: vec![
                independent_asset("lib/member.jar", "shared"),
                asset("lib/demo.jar", "remainder"),
                asset("bin/tool", "remainder"),
                asset("bin/current", "remainder"),
                independent_asset("lib/nested/shared.jar", "shared"),
            ],
            remainder: vec![
                file_entry("lib/demo.jar", 10, 12, 0o644),
                file_entry("bin/tool", 11, 13, 0o750),
                inspected_link("bin/current", "./tool"),
            ],
        };
        write_inventory("metadata/shared.json", &[file_entry("shared.jar", 12, 14, 0o600)]);
        write_file("metadata/plugin.xml", "<idea-plugin/>\n");
        fixture.write();
        fixture
    }

    /// The tree fixture: version 2 with the owned trees `kotlinc` and `lib/resources.jar`.
    fn with_trees() -> Self {
        let mut fixture = Self::new();
        fixture.spec["version"] = json!(2);
        fixture
            .assets
            .extend([excluded_asset("kotlinc", "tree"), excluded_asset("lib/resources.jar", "tree")]);
        fixture.remainder.extend([
            directory_entry("kotlinc", 0o750),
            directory_entry("kotlinc/lib", 0o755),
            file_entry("kotlinc/lib/compiler.jar", 23, 13, 0o751),
            directory_entry("kotlinc/empty", 0o710),
            directory_entry("kotlinc/empty/nested", 0o700),
            directory_entry("lib/resources.jar", 0o710),
            inspected_link("kotlinc/current", "./lib/compiler.jar"),
            inspected_link("kotlinc/empty-link", "empty/nested"),
        ]);
        fixture.write();
        fixture
    }

    fn write(&self) {
        write_json("component-spec.json", &self.spec);
        write_json(self.spec["assets"].as_str().unwrap(), &Value::Array(self.assets.clone()));
        write_raw_inventory(self.spec["remainder"]["metadata"].as_str().unwrap(), &self.remainder);
    }

    fn descriptor(&self) -> String {
        self.spec["descriptor"].as_str().unwrap().to_owned()
    }
}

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

#[cfg(unix)]
#[test]
fn prepared_component_expands_owned_trees_without_payloads() {
    let _directory = WorkingDirectory::enter();
    let fixture = Prepared::with_trees();
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    assert_eq!(entries.len(), fixture.remainder.len() + 2, "the tree inventory was not expanded");
    let link = &entries["plugins/demo/kotlinc/current"];
    assert_eq!(link["type"], "symlink");
    assert_eq!(link["symlinkTarget"], "lib/compiler.jar");
    assert_eq!(link["hash"], filemeta::hash_symlink_target("lib/compiler.jar"));
    assert!(
        !std::fs::read_to_string("component.json").unwrap().contains("symlinkSource"),
        "the tree links keep the payload provenance"
    );
    assert_class_path_part(&class_path_fixture("demo", &["lib/demo.jar", "lib/member.jar"]));
    assert!(!exists("payload"), "the collector read or wrote the payload");
}

#[cfg(unix)]
#[test]
fn prepared_component_expands_the_plugin_root_tree_after_the_claimed_assets() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    fixture.spec["version"] = json!(2);
    fixture.assets.push(excluded_asset("", "tree"));
    fixture.remainder.extend([
        directory_entry("languageService", 0o755),
        file_entry("languageService/eslint.js", 23, 13, 0o644),
    ]);
    fixture.write();
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    assert_eq!(
        entries["plugins/demo/languageService/eslint.js"]["source"],
        "payload/remainder/languageService/eslint.js"
    );
}

#[cfg(unix)]
#[test]
fn prepared_component_assigns_nested_trees_by_specificity() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    fixture.spec["version"] = json!(2);
    fixture
        .assets
        .extend([excluded_asset("resources", "tree"), excluded_asset("resources/nested", "tree")]);
    fixture.remainder.extend([
        directory_entry("resources", 0o755),
        file_entry("resources/outer.txt", 23, 13, 0o644),
        directory_entry("resources/nested", 0o755),
        file_entry("resources/nested/inner.txt", 24, 14, 0o644),
    ]);
    fixture.write();
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    for name in ["plugins/demo/resources/outer.txt", "plugins/demo/resources/nested/inner.txt"] {
        assert!(entries.contains_key(name), "the nested tree entry is missing: {name}");
    }
}

#[cfg(unix)]
#[test]
fn prepared_component_accepts_an_empty_owned_tree() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    fixture.spec["version"] = json!(2);
    fixture.assets.push(excluded_asset("optional", "tree"));
    fixture.write();
    run_collector(&plugin_component_args()).assert_success();
}

#[cfg(unix)]
#[test]
fn prepared_component_refuses_an_independent_file_inside_a_tree_with_identical_metadata() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::with_trees();
    fixture.assets[0]["destination"] = json!("kotlinc/lib/compiler.jar");
    write_inventory("metadata/shared.json", &[file_entry("shared.jar", 23, 13, 0o751)]);
    fixture.write();
    run_collector(&plugin_component_args()).assert_error("conflicting plugin destinations");
}

#[cfg(unix)]
#[test]
fn prepared_component_allows_remainder_files_below_a_tree() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::with_trees();
    fixture.assets.push(asset("kotlinc/generated.jar", "remainder"));
    fixture.remainder.push(file_entry("kotlinc/generated.jar", 25, 15, 0o644));
    fixture.write();
    run_collector(&plugin_component_args()).assert_success();
    assert!(manifest_entries("component.json").contains_key("plugins/demo/kotlinc/generated.jar"));
}

#[cfg(unix)]
#[test]
fn prepared_component_refuses_a_stale_tree_inventory() {
    type Change = fn(&mut Prepared);
    let scenarios: [(&str, Change); 13] = [
        ("version 1", |fixture| fixture.spec["version"] = json!(1)),
        ("classpath", |fixture| {
            fixture.assets[5].as_object_mut().unwrap().remove("classPath");
        }),
        ("independent tree without its native tree", |fixture| {
            fixture.assets[5]["producer"] = json!("independent");
            fixture.assets[5]["artifact"] = json!("shared");
        }),
        ("nested asset", |fixture| fixture.assets.push(asset("kotlinc/empty", "remainder"))),
        ("independent overlap", |fixture| {
            fixture.assets[0]["destination"] = json!("kotlinc/lib/compiler.jar");
        }),
        ("root alias", |fixture| fixture.assets[5]["destination"] = json!("KOTLINC")),
        ("missing root", |fixture| {
            fixture.remainder.retain(|entry| entry.relative_path != "kotlinc");
        }),
        ("missing directory", |fixture| {
            fixture.remainder.retain(|entry| entry.relative_path != "kotlinc/lib");
        }),
        ("missing target", |fixture| {
            fixture.remainder.retain(|entry| entry.relative_path != "kotlinc/lib/compiler.jar");
        }),
        ("unclaimed prefix", |fixture| {
            fixture.remainder.push(file_entry("kotlinc-other/file", 0, 0, 0o644));
        }),
        ("independent inventory", |fixture| {
            fixture.remainder.push(file_entry("lib/member.jar", 0, 0, 0o644));
        }),
        ("duplicate inventory", |fixture| {
            let duplicate = fixture.remainder[3].clone();
            fixture.remainder.push(duplicate);
        }),
        ("the retired distribution scope", |fixture| {
            fixture.assets.push(json!({
                "destination": "lib/jna", "producer": "independent", "artifact": "shared", "kind": "tree",
                "classPath": false, "scope": "distribution",
            }));
        }),
    ];
    for (name, change) in scenarios {
        let _directory = WorkingDirectory::enter();
        let mut fixture = Prepared::with_trees();
        change(&mut fixture);
        fixture.write();
        let outcome = run_collector(&plugin_component_args());
        assert_ne!(outcome.code, 0, "{name}: accepted a stale tree ownership");
        assert_no_outputs();
    }
}

/// The packer writes only file and tree assets, and every asset is below the plugin directory. So the collector refuses
/// a directory asset and an asset row that states the retired scope.
#[cfg(unix)]
#[test]
fn prepared_component_refuses_the_asset_shapes_that_no_plan_file_has() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    fixture.remainder.push(directory_entry("empty", 0o710));
    fixture
        .assets
        .push(json!({"destination": "empty", "producer": "remainder", "kind": "directory"}));
    fixture.write();
    run_collector(&plugin_component_args()).assert_error("unknown asset kind");
    assert_no_outputs();

    let mut fixture = Prepared::new();
    fixture.assets.push(json!({
        "destination": "lib/native/tool", "producer": "remainder", "classPath": false, "scope": "distribution",
    }));
    fixture.remainder.push(file_entry("lib/native/tool", 31, 17, 0o755));
    fixture.write();
    run_collector(&plugin_component_args()).assert_error("unknown field `scope`");
    assert_no_outputs();

    let mut fixture = Prepared::new();
    fixture.assets[0]["normalizeTreeModes"] = json!(true);
    fixture.write();
    run_collector(&plugin_component_args()).assert_error("unknown field");
    assert_no_outputs();
}

#[cfg(unix)]
#[test]
fn prepared_component_class_path_uses_the_original_participation() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    fixture
        .remainder
        .extend([file_entry("lib/foo.jar", 21, 0, 0o644), file_entry("lib/custom.jar", 22, 0, 0o644)]);
    fixture.assets.extend([
        json!({"destination": "lib/foo.jar", "producer": "remainder", "classPath": false}),
        asset("lib/custom.jar", "remainder"),
    ]);
    fixture.write();
    // A jar directly under `lib/` joins the record unless its row states `classPath: false`. A nested jar never does.
    run_collector(&plugin_component_args()).assert_success();
    assert_class_path_part(&class_path_fixture("demo", &["lib/demo.jar", "lib/member.jar", "lib/custom.jar"]));
}

/// The file metadata supports ASCII names only, so a plugin directory with another character is refused. The Go
/// collector accepted it.
#[cfg(unix)]
#[test]
fn prepared_component_refuses_a_name_that_is_not_ascii() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    fixture.spec["pluginDirectory"] = json!("plugins/d\u{e9}mo");
    fixture.write();
    run_collector(&plugin_component_args()).assert_error("pluginDirectory must name plugins/<directory>");
    let mut fixture = Prepared::new();
    fixture.assets[0]["destination"] = json!("lib/\u{1f600}.jar");
    fixture.write();
    run_collector(&plugin_component_args()).assert_error("unsupported character");
    assert_no_outputs();
}

#[cfg(unix)]
#[test]
fn prepared_component_uses_only_metadata() {
    let _directory = WorkingDirectory::enter();
    let fixture = Prepared::new();
    std::fs::create_dir_all("payload").unwrap();
    for source in ["payload/remainder", "payload/shared.jar"] {
        testkit::file_symlink(source.rsplit('/').next().unwrap(), source);
    }
    let mut args = plugin_component_args();
    args.push("--trace-file=component.spans.json".into());
    run_collector(&args).assert_success();
    let manifest = read_json("component.json");
    assert_eq!(manifest["plugin"], json!(true));
    let entries = manifest_entries("component.json");
    assert_eq!(entries.len(), fixture.assets.len());
    for (destination, source, mode, hash) in [
        ("lib/member.jar", "payload/shared.jar", 0o600, 12),
        ("lib/demo.jar", "payload/remainder/lib/demo.jar", 0o644, 10),
        ("bin/tool", "payload/remainder/bin/tool", 0o750, 11),
        ("lib/nested/shared.jar", "payload/shared.jar", 0o600, 12),
    ] {
        let entry = &entries[&format!("plugins/demo/{destination}")];
        assert_eq!(entry["type"], "component-file", "{entry}");
        assert_eq!(entry["source"], source, "{entry}");
        assert_eq!(entry["hash"], hash, "{entry}");
        let expected_mode = if mode == 0o644 { Value::Null } else { json!(mode) };
        assert_eq!(entry.get("mode").cloned().unwrap_or(Value::Null), expected_mode, "{entry}");
        assert_eq!(entry.get("executable").is_some(), mode & 0o111 != 0, "{entry}");
    }
    let link = &entries["plugins/demo/bin/current"];
    assert_eq!(link["type"], "symlink");
    assert_eq!(link["symlinkTarget"], "tool");
    assert_eq!(link["hash"], filemeta::hash_symlink_target("tool"));
    for field in ["source", "mode", "executable"] {
        assert!(link.get(field).is_none(), "{link}");
    }
    assert_class_path_part(&class_path_fixture("demo", &["lib/demo.jar", "lib/member.jar"]));
    let spans = read_spans("component.spans.json");
    assert_eq!(
        spans.iter().map(span_name).collect::<Vec<_>>(),
        [
            "collect plugin component metadata",
            "merge plugin component metadata",
            "inventory build component",
        ]
    );
    for span in &spans {
        assert_eq!(span_tag(span, "byteCount"), Some("0"), "payload reads were reported: {span}");
    }
}

/// A reused natives jar of version 2 places its tree for the platform of the component below the plugin directory.
#[cfg(unix)]
#[test]
fn prepared_component_places_the_native_tree_of_a_reused_jar() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    fixture.spec["version"] = json!(2);
    fixture.spec["independent"][0]["nativeTree"] = json!({"source": "payload/jna/native", "metadata": "metadata/jna-native.json"});
    fixture.assets.push(json!({
        "destination": "lib/jna", "producer": "independent", "artifact": "shared", "kind": "tree", "classPath": false,
    }));
    write_inventory(
        "metadata/jna-native.json",
        &[
            directory_entry("native", 0o755),
            directory_entry("native/aarch64", 0o755),
            file_entry("native/aarch64/libjnidispatch.jnilib", 41, 20, 0o644),
        ],
    );
    fixture.write();
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    let native = &entries["plugins/demo/lib/jna/aarch64/libjnidispatch.jnilib"];
    assert_eq!(native["source"], "payload/jna/native/aarch64/libjnidispatch.jnilib");
    assert_eq!(native["hash"], 41);
    assert_eq!(entries["plugins/demo/lib/jna"]["type"], "directory");
    assert_eq!(entries["plugins/demo/lib/jna/aarch64"]["type"], "directory");
    assert!(!entries.contains_key("lib/jna"), "the native tree is at the distribution root");

    // The retired version 3 is unsupported, and version 1 has no tree.
    let mut retired = Prepared {
        spec: fixture.spec.clone(),
        assets: fixture.assets.clone(),
        remainder: fixture.remainder.clone(),
    };
    retired.spec["version"] = json!(3);
    retired.write();
    run_collector(&plugin_component_args()).assert_error("unsupported plugin component version: 3");
    retired.spec["version"] = json!(1);
    retired.write();
    run_collector(&plugin_component_args()).assert_error(r#"tree "lib/jna" requires version 2,"#);

    // A tree that no asset places is stale, and so is a tree that is not named `native`.
    let mut unused = fixture.spec["independent"][0].clone();
    unused["artifact"] = json!("other");
    unused["source"] = json!("payload/other.jar");
    unused["metadata"] = json!("metadata/other.json");
    unused["relativePath"] = json!("other.jar");
    unused["nativeTree"] = json!({"source": "payload/other/native", "metadata": "metadata/jna-native.json"});
    write_inventory("metadata/other.json", &[file_entry("other.jar", 51, 10, 0o644)]);
    let mut stale = Prepared {
        spec: fixture.spec.clone(),
        assets: fixture.assets.clone(),
        remainder: fixture.remainder.clone(),
    };
    stale.spec["independent"].as_array_mut().unwrap().push(unused);
    stale.assets.push(independent_asset("lib/other.jar", "other"));
    stale.write();
    run_collector(&plugin_component_args()).assert_error("1 unused native trees");
    fixture.spec["independent"][0]["nativeTree"]["source"] = json!("payload/jna/other");
    fixture.write();
    run_collector(&plugin_component_args()).assert_error("is not named native");
}

#[cfg(unix)]
#[test]
fn prepared_component_refuses_a_stale_ownership() {
    type Change = fn(&mut Prepared);
    let scenarios: [(&str, Change, &str); 19] = [
        ("version", |fixture| fixture.spec["version"] = json!(3), "version"),
        (
            "plugin escape",
            |fixture| fixture.spec["pluginDirectory"] = json!("plugins/../outside"),
            "pluginDirectory",
        ),
        (
            "unknown producer",
            |fixture| fixture.assets[0]["producer"] = json!("kotlin"),
            "unknown asset producer",
        ),
        (
            "unsupported version",
            |fixture| fixture.spec["version"] = json!(4),
            "unsupported plugin component version: 4",
        ),
        (
            "missing independent",
            |fixture| fixture.assets[0]["artifact"] = json!("missing"),
            "missing independent artifact",
        ),
        (
            "unused independent",
            |fixture| fixture.assets = fixture.assets[1..4].to_vec(),
            "unused independent",
        ),
        (
            "unclaimed remainder",
            |fixture| {
                fixture.assets.remove(1);
            },
            "unclaimed remainder",
        ),
        (
            "missing remainder",
            |fixture| fixture.assets[1]["destination"] = json!("lib/missing.jar"),
            "stale remainder ownership",
        ),
        (
            "unsafe reuse",
            |fixture| fixture.assets[1]["artifact"] = json!("shared"),
            "stale remainder ownership",
        ),
        (
            "duplicate destination",
            |fixture| {
                let duplicate = fixture.assets[0].clone();
                fixture.assets.push(duplicate);
            },
            "destination collision",
        ),
        (
            "case collision",
            |fixture| fixture.assets[4]["destination"] = json!("lib/MEMBER.jar"),
            "destination collision",
        ),
        (
            "text that is not ASCII",
            |fixture| fixture.assets[4]["destination"] = json!("lib/\u{3c2}.jar"),
            "unsupported character",
        ),
        (
            "directory spelling",
            |fixture| fixture.assets[4]["destination"] = json!("LIB/another.jar"),
            "conflicting directory spellings",
        ),
        (
            "parent collision",
            |fixture| fixture.assets[4]["destination"] = json!("lib/demo.jar/child"),
            "conflicting destinations",
        ),
        (
            "escaping destination",
            |fixture| fixture.assets[0]["destination"] = json!("../outside"),
            "relative path",
        ),
        (
            "metadata in payload",
            |fixture| fixture.spec["descriptor"] = json!("payload/remainder/plugin.xml"),
            "overlaps payload",
        ),
        (
            "escaping source root",
            |fixture| fixture.spec["remainder"]["directory"] = json!("../outside"),
            "invalid declared artifact path",
        ),
        (
            "source root backslash",
            |fixture| fixture.spec["remainder"]["directory"] = json!(r"payload\remainder"),
            "invalid declared artifact path",
        ),
        (
            "independent in remainder",
            |fixture| fixture.spec["independent"][0]["source"] = json!("payload/remainder/shared.jar"),
            "overlaps the remainder",
        ),
    ];
    for (name, change, message) in scenarios {
        let _directory = WorkingDirectory::enter();
        let mut fixture = Prepared::new();
        change(&mut fixture);
        fixture.write();
        require_refused(name, &[message]);
    }
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    let duplicate = fixture.spec["independent"][0].clone();
    fixture.spec["independent"].as_array_mut().unwrap().push(duplicate);
    fixture.write();
    run_collector(&plugin_component_args()).assert_error("duplicate independent artifact");
}

#[cfg(unix)]
#[test]
fn prepared_component_refuses_conflicting_metadata() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    write_inventory("metadata/conflict.json", &[file_entry("shared.jar", 99, 14, 0o600)]);
    let mut conflict = fixture.spec["independent"][0].clone();
    conflict["artifact"] = json!("conflict");
    conflict["metadata"] = json!("metadata/conflict.json");
    fixture.spec["independent"].as_array_mut().unwrap().push(conflict);
    fixture.assets[4]["artifact"] = json!("conflict");
    fixture.write();
    run_collector(&plugin_component_args()).assert_error("conflicting metadata");
}

#[cfg(unix)]
#[test]
fn prepared_component_protects_the_inputs_and_the_payload_from_the_outputs() {
    for (name, value) in [
        ("--trace-file", "metadata/shared.json"),
        ("--trace-file", "payload/remainder/trace.json"),
        ("--trace-file", "payload/shared.jar"),
        ("--trace-file", "payload"),
        ("--trace-file", "component.plugin-classpath-part"),
        ("--plugin-classpath-part", "metadata/plugin.xml"),
        ("--plugin-classpath-part", "metadata/./plugin.xml"),
        ("--component-manifest", "metadata/remainder.json"),
    ] {
        let _directory = WorkingDirectory::enter();
        let fixture = Prepared::new();
        let inputs = [
            fixture.spec["remainder"]["metadata"].as_str().unwrap().to_owned(),
            "metadata/shared.json".to_owned(),
            fixture.descriptor(),
        ];
        let before: Vec<Vec<u8>> = inputs.iter().map(|input| std::fs::read(input).unwrap()).collect();
        let mut args = plugin_component_args();
        let option = format!("{name}={value}");
        match args.iter_mut().find(|arg| arg.starts_with(&format!("{name}="))) {
            Some(arg) => *arg = option,
            None => args.push(option),
        }
        let outcome = run_collector(&args);
        assert_ne!(outcome.code, 0, "{name}={value}: accepted an output that overlaps an input");
        for (input, expected) in inputs.iter().zip(&before) {
            assert_eq!(
                &std::fs::read(input).unwrap(),
                expected,
                "{name}={value}: the input {input} changed"
            );
        }
    }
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
            "names only its descriptor, jars and files",
        ),
        (
            "mixed remainder",
            |spec| spec["remainder"] = json!({"directory": "payload/remainder", "metadata": "metadata/remainder.json"}),
            "names only its descriptor, jars and files",
        ),
        ("no jars", |spec| spec["jars"] = json!([]), "at least one jar"),
        (
            "files without jars",
            |spec| {
                spec.as_object_mut().unwrap().remove("jars");
            },
            "names no copied files",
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

/// `refusedModules` names the content modules that the product mode of the component refuses. The packer omitted every
/// asset of those modules, so the spec's reused jar of such a module places nothing and its rows are absent.
#[cfg(unix)]
#[test]
fn prepared_component_drops_the_reused_jars_of_refused_modules() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    fixture.spec["refusedModules"] = json!(["shared"]);
    fixture.assets.retain(|asset| asset["producer"] != "independent");
    fixture.write();
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    assert_eq!(entries.len(), 3);
    assert!(
        !entries.contains_key("plugins/demo/lib/member.jar"),
        "the reused jar of a refused module was placed"
    );
    assert_class_path_part(&class_path_fixture("demo", &["lib/demo.jar"]));

    for file in ["component.json", "component.plugin-classpath-part"] {
        std::fs::remove_file(file).unwrap();
    }

    // A refused module whose rows the packer still states is a stale ownership, as an unused reused jar is.
    let mut stale = Prepared::new();
    stale.spec["refusedModules"] = json!(["shared"]);
    stale.write();
    run_collector(&plugin_component_args()).assert_error("missing independent artifact shared");
    for (modules, message) in [
        (json!(["shared", "shared"]), r#"refused module "shared" is named twice"#),
        (json!([" "]), "a refused module requires a name"),
    ] {
        let mut fixture = Prepared::new();
        fixture.spec["refusedModules"] = modules;
        fixture.write();
        run_collector(&plugin_component_args()).assert_error(message);
    }
    assert_no_outputs();
}

/// A prepared spec with a key of the packed shape, or the other way round, matches no rule and is refused.
#[test]
fn a_spec_takes_only_the_keys_of_its_shape() {
    let _directory = WorkingDirectory::enter();
    write_json(
        "component-spec.json",
        &json!({"version": 1, "pluginDirectory": "plugins/demo", "descriptor": "metadata/plugin.xml",
                "remainder": {"directory": "payload/remainder", "metadata": "metadata/remainder.json"},
                "assets": "metadata/assets.json", "files": [], "independent": []}),
    );
    run_collector(&plugin_component_args()).assert_error("names no copied files");
    let mut spec = packed_spec(false);
    spec["independent"] = json!([]);
    write_json("component-spec.json", &spec);
    run_collector(&plugin_component_args()).assert_error("names only its descriptor, jars and files");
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

#[cfg(unix)]
#[test]
fn packed_component_walks_a_copied_tree_and_reads_no_mode() {
    let _directory = WorkingDirectory::enter();
    write_tree_fixture();
    run_collector(&plugin_component_args()).assert_success();
    let hash = |name: &str| xxh3::hash_file(Path::new(name)).unwrap();
    let entries = manifest_entries("component.json");
    let copied: Vec<&Value> = entries
        .iter()
        .filter(|(path, _)| path.starts_with("plugins/json/web"))
        .map(|(_, entry)| entry)
        .collect();
    // A copied tree declares no executable file, so the modes on disk change nothing: each directory has 0755, and each
    // file has the conventional mode 0644.
    assert_eq!(
        copied,
        [
            &json!({"relativePath": "plugins/json/web", "type": "directory", "mode": 0o755}),
            &json!({"relativePath": "plugins/json/web/assets", "type": "directory", "mode": 0o755}),
            &json!({"relativePath": "plugins/json/web/assets/app.js", "type": "component-file", "hash": hash("tree/web/assets/app.js"), "source": "tree/web/assets/app.js"}),
            &json!({"relativePath": "plugins/json/web/bin", "type": "directory", "mode": 0o755}),
            &json!({"relativePath": "plugins/json/web/bin/run.sh", "type": "component-file", "hash": hash("tree/web/bin/run.sh"), "source": "tree/web/bin/run.sh"}),
            &json!({"relativePath": "plugins/json/web/index.html", "type": "component-file", "hash": hash("tree/web/index.html"), "source": "tree/web/index.html"}),
        ]
    );
    // A copied file is not on the classpath.
    assert_class_path_part(&class_path_fixture("json", &["lib/json.jar", "lib/json-rpc-1.0.jar"]));
}

#[test]
fn packed_component_places_only_the_root_of_an_empty_tree() {
    let _directory = WorkingDirectory::enter();
    write_packed_fixture(&tree_spec());
    std::fs::create_dir_all("tree/web").unwrap();
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    let copied: Vec<&String> = entries.keys().filter(|path| path.starts_with("plugins/json/web")).collect();
    assert_eq!(copied, ["plugins/json/web"]);
    assert_eq!(entries["plugins/json/web"]["type"], json!("directory"));
}

/// A Bazel sandbox stages each file of an input tree as an absolute link to the same path in the output tree. The
/// collector follows such a link, and the manifest names the staged path.
#[cfg(unix)]
#[test]
fn packed_component_follows_a_staging_link_of_a_copied_tree() {
    let _directory = WorkingDirectory::enter();
    write_packed_fixture(&tree_spec());
    write_file("output/tree/web/index.html", "<html/>\n");
    std::fs::create_dir_all("tree/web").unwrap();
    let target = std::env::current_dir().unwrap().join("output/tree/web/index.html");
    std::os::unix::fs::symlink(&target, "tree/web/index.html").unwrap();
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    assert_eq!(
        entries["plugins/json/web/index.html"],
        json!({"relativePath": "plugins/json/web/index.html", "type": "component-file", "hash": xxh3::hash_file(&target).unwrap(), "source": "tree/web/index.html"})
    );
}

#[cfg(unix)]
#[test]
fn packed_component_refuses_a_link_in_a_copied_tree() {
    let output = |name: &str| std::env::current_dir().unwrap().join(name);
    type Link = fn(&dyn Fn(&str) -> std::path::PathBuf) -> std::path::PathBuf;
    let scenarios: [(&str, Link, &str); 3] = [
        ("relative link", |_| "index.html".into(), "holds the link link.html to index.html"),
        (
            "link to another path",
            |output| output("output/elsewhere.html"),
            "holds the link link.html to ",
        ),
        (
            "link to a directory",
            |output| output("output/tree/web/link.html"),
            "holds the link link.html to ",
        ),
    ];
    for (name, link, message) in scenarios {
        let _directory = WorkingDirectory::enter();
        write_tree_fixture();
        write_file("output/elsewhere.html", "<html/>\n");
        std::fs::create_dir_all("output/tree/web/link.html").unwrap();
        std::os::unix::fs::symlink(link(&output), "tree/web/link.html").unwrap();
        require_refused(name, &["copied tree plugins/json/web", message]);
    }
}

#[test]
fn packed_component_refuses_an_invalid_tree_copy() {
    type Change = fn(&mut Value);
    let scenarios: [(&str, Change, &str); 3] = [
        (
            "tree with a mode",
            |spec| spec["files"][0]["executable"] = json!(false),
            "unknown field `executable`",
        ),
        (
            "tree of a file",
            |spec| spec["files"][0]["source"] = json!("resources/helper.sh"),
            "copied tree web is not a directory: resources/helper.sh",
        ),
        (
            "missing tree",
            |spec| spec["files"][0]["source"] = json!("tree/missing"),
            "copied tree web is not a directory: tree/missing",
        ),
    ];
    for (name, change, message) in scenarios {
        let _directory = WorkingDirectory::enter();
        let mut spec = tree_spec();
        write_packed_fixture(&spec);
        std::fs::create_dir_all("tree/web").unwrap();
        change(&mut spec);
        write_json("component-spec.json", &spec);
        require_refused(name, &[message]);
    }
}

/// A pattern of `executables` marks the files that it matches in every copy kind: a tree, a jar and a single file. The
/// mode on disk changes nothing.
#[cfg(unix)]
#[test]
fn packed_component_marks_the_files_that_an_executable_pattern_matches() {
    let _directory = WorkingDirectory::enter();
    write_tree_fixture();
    let mut spec = tree_spec();
    spec["executables"] = json!(["web/bin/*", "web/{index.html,missing}", "lib/json.jar"]);
    write_json("component-spec.json", &spec);
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    let executable: Vec<&str> = entries
        .iter()
        .filter(|(_, entry)| entry.get("executable") == Some(&json!(true)))
        .map(|(path, _)| path.as_str())
        .collect();
    assert_eq!(
        executable,
        [
            "plugins/json/lib/json.jar",
            "plugins/json/web/bin/run.sh",
            "plugins/json/web/index.html"
        ]
    );
    // The jar has the metadata mode 0600. A marked file takes the conventional mode of an executable file.
    assert_eq!(entries["plugins/json/lib/json.jar"].get("mode"), None);
    assert_eq!(entries["plugins/json/web/bin"]["type"], json!("directory"));
}

#[cfg(unix)]
#[test]
fn packed_component_refuses_an_executable_pattern_that_matches_no_file() {
    type Change = fn(&mut Value);
    let scenarios: [(&str, Change, &str); 5] = [
        (
            "no file",
            |spec| spec["executables"] = json!(["web/bin/*", "web/tool"]),
            "the executable pattern \"web/tool\" of plugins/json matches no file of the component",
        ),
        (
            "a directory only",
            |spec| spec["executables"] = json!(["web/assets"]),
            "the executable pattern \"web/assets\" of plugins/json matches no file of the component",
        ),
        (
            "outside the subset",
            |spec| spec["executables"] = json!(["web/bin/?"]),
            "invalid executable pattern \"web/bin/?\"",
        ),
        (
            "repeated",
            |spec| spec["executables"] = json!(["web/bin/*", "web/bin/*"]),
            "the executable pattern \"web/bin/*\" is stated twice",
        ),
        (
            "empty",
            |spec| spec["executables"] = json!([""]),
            "an executable pattern requires a value",
        ),
    ];
    for (name, change, message) in scenarios {
        let _directory = WorkingDirectory::enter();
        write_tree_fixture();
        let mut spec = tree_spec();
        change(&mut spec);
        write_json("component-spec.json", &spec);
        require_refused(name, &[message]);
    }
}

/// A pattern of `executables` marks a file of the remainder and a file of a remainder tree. The metadata mode of a
/// marked file does not stay in the manifest.
#[cfg(unix)]
#[test]
fn prepared_component_marks_the_files_that_an_executable_pattern_matches() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::with_trees();
    fixture.spec["executables"] = json!(["kotlinc/lib/*.jar", "lib/demo.jar", "bin/current"]);
    fixture.write();
    require_refused(
        "a link only",
        &["the executable pattern \"bin/current\" of plugins/demo matches no file of the component"],
    );
    fixture.spec["executables"] = json!(["kotlinc/lib/*.jar", "lib/demo.jar"]);
    fixture.write();
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    for path in ["plugins/demo/kotlinc/lib/compiler.jar", "plugins/demo/lib/demo.jar"] {
        assert_eq!(entries[path]["executable"], json!(true), "{path}");
        assert_eq!(entries[path].get("mode"), None, "{path}");
    }
    assert_eq!(entries["plugins/demo/lib/member.jar"].get("executable"), None);
}

/// The manifest of a packed plugin with a copied tree does not depend on the umask or on the modes in the tree. A child
/// run collects under each umask, once with a tree of mode 0555, as Bazel leaves an output, and once with files of mode
/// 0644.
#[cfg(unix)]
#[test]
fn the_manifest_does_not_depend_on_the_umask_or_the_tree_modes() {
    let Some(setup) = testkit::rerun_under_shell_with_equal_output(
        "plugin_component::tests::the_manifest_does_not_depend_on_the_umask_or_the_tree_modes",
        &["umask 022", "umask 077"],
    ) else {
        return;
    };
    let mut outputs = Vec::new();
    for input_mode in [0o555, 0o644] {
        let _directory = WorkingDirectory::enter();
        write_packed_fixture(&tree_spec());
        write_file("tree/web/index.html", "<html/>\n");
        write_file("tree/web/bin/run.sh", "#!/bin/sh\n");
        for name in ["tree/web/index.html", "tree/web/bin/run.sh"] {
            testkit::set_mode(name, input_mode);
        }
        // A directory keeps its search bits, so the walk can enter it.
        for name in ["tree/web/bin", "tree/web"] {
            testkit::set_mode(name, input_mode | 0o111);
        }
        run_collector(&plugin_component_args()).assert_success();
        outputs.push(std::fs::read("component.json").unwrap());
        // The test directory must stay removable.
        for name in ["tree/web/bin", "tree/web"] {
            testkit::set_mode(name, 0o755);
        }
    }
    assert!(outputs[0] == outputs[1], "the tree modes changed the manifest under `{setup}`");
    testkit::report_child_output(&outputs[0]);
}

/// A split remainder: the neutral part holds the program and the link, the descriptor part holds the main jar. The neutral
/// part also packed a refused jar, which its `omitted` names, and the component places it not. Each file comes from the
/// directory of its part.
#[cfg(unix)]
#[test]
fn prepared_component_reads_the_two_parts_of_a_split_remainder() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    fixture.spec["remainder"] =
        json!({"directory": "payload/neutral", "metadata": "metadata/neutral.json", "omitted": ["lib/refused.jar"]});
    fixture.spec["descriptorRemainder"] = json!({"directory": "payload/descriptor", "metadata": "metadata/descriptor.json"});
    fixture.write();
    let neutral = vec![
        file_entry("bin/tool", 11, 13, 0o750),
        inspected_link("bin/current", "./tool"),
        file_entry("lib/refused.jar", 31, 9, 0o644),
    ];
    write_raw_inventory("metadata/neutral.json", &neutral);
    write_raw_inventory("metadata/descriptor.json", &[file_entry("lib/demo.jar", 10, 12, 0o644)]);
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    assert_eq!(entries.len(), fixture.assets.len());
    assert_eq!(entries["plugins/demo/lib/demo.jar"]["source"], "payload/descriptor/lib/demo.jar");
    assert_eq!(entries["plugins/demo/bin/tool"]["source"], "payload/neutral/bin/tool");
    assert!(!entries.contains_key("plugins/demo/lib/refused.jar"), "the omitted jar was placed");
    for output in ["component.json", "component.plugin-classpath-part"] {
        std::fs::remove_file(output).unwrap();
    }

    for (name, neutral_omitted, descriptor_entries, message) in [
        (
            "an omitted file that the part lacks",
            json!(["lib/absent.jar"]),
            vec![file_entry("lib/demo.jar", 10, 12, 0o644)],
            "the omitted asset lib/absent.jar is no file of the remainder",
        ),
        (
            "a file that both parts state",
            json!(["lib/refused.jar"]),
            vec![file_entry("lib/demo.jar", 10, 12, 0o644), file_entry("bin/tool", 11, 13, 0o750)],
            "two remainder parts state bin/tool",
        ),
    ] {
        fixture.spec["remainder"]["omitted"] = neutral_omitted;
        fixture.write();
        write_raw_inventory("metadata/neutral.json", &neutral);
        write_raw_inventory("metadata/descriptor.json", &descriptor_entries);
        require_refused(name, &[message]);
    }
    fixture.spec["remainder"]["omitted"] = json!([]);
    fixture.spec["descriptorRemainder"]["omitted"] = json!(["lib/demo.jar"]);
    fixture.write();
    require_refused(
        "an omitted file of the descriptor part",
        &["the descriptor part of a remainder omits no asset"],
    );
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

#[test]
fn packed_component_places_a_module_jar_by_the_layout() {
    let _directory = WorkingDirectory::enter();
    write_layout_fixture(&layout_spec());
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    let paths: Vec<&String> = entries.keys().collect();
    // The merged module is in the main jar, so its own jar is not placed.
    assert_eq!(
        paths,
        [
            "plugins/json/lib/json-rpc-1.0.jar",
            "plugins/json/lib/json.jar",
            "plugins/json/lib/modules/intellij.json.split.jar"
        ]
    );
    assert_eq!(
        entries["plugins/json/lib/modules/intellij.json.split.jar"]["source"],
        json!("payload/intellij.json.split.jar")
    );
}

#[test]
fn packed_component_refuses_a_module_jar_that_the_layout_cannot_place() {
    type Change = fn(&mut Value);
    let scenarios: [(&str, Change, &str); 5] = [
        (
            "no layout",
            |spec| {
                spec.as_object_mut().unwrap().remove("layout");
            },
            "names the module intellij.json.split, and the spec names no layout",
        ),
        (
            "unknown module",
            |spec| spec["jars"][2]["module"] = json!("intellij.json.absent"),
            "the layout has no such content module",
        ),
        (
            "destination and module",
            |spec| spec["jars"][2]["destination"] = json!("lib/modules/intellij.json.split.jar"),
            "must state exactly one of destination and module",
        ),
        (
            "neither destination nor module",
            |spec| {
                spec["jars"][0].as_object_mut().unwrap().remove("destination");
            },
            "must state exactly one of destination and module",
        ),
        (
            "a layout that no jar reads",
            |spec| {
                spec["jars"][2] = json!({"destination": "lib/modules/intellij.json.split.jar", "source": "payload/intellij.json.split.jar", "metadata": "metadata/split.json"});
                spec["jars"].as_array_mut().unwrap().pop();
            },
            "the spec names a layout, and no jar names a module",
        ),
    ];
    for (name, change, want) in scenarios {
        let _directory = WorkingDirectory::enter();
        let mut spec = layout_spec();
        change(&mut spec);
        write_layout_fixture(&spec);
        let outcome = run_collector(&plugin_component_args());
        assert_ne!(outcome.code, 0, "{name}: accepted");
        assert!(outcome.errors.contains(want), "{name}: {}", outcome.errors);
    }
}

#[test]
fn packed_component_refuses_a_layout_that_is_no_input() {
    let _directory = WorkingDirectory::enter();
    let mut spec = layout_spec();
    spec["layout"] = json!("payload/intellij.json.jar");
    write_layout_fixture(&spec);
    write_file("payload/intellij.json.jar", PACKED_LAYOUT);
    run_collector(&plugin_component_args()).assert_error("overlaps payload");
}

#[test]
fn packed_component_gives_a_copy_its_stated_mode() {
    let _directory = WorkingDirectory::enter();
    let mut spec = packed_spec(true);
    spec.as_object_mut().unwrap().remove("executables");
    spec["files"][0]["mode"] = json!("0755");
    spec["files"][1]["mode"] = json!("0644");
    write_packed_fixture(&spec);
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    assert_eq!(entries["plugins/json/bin/helper.sh"]["executable"], json!(true));
    assert_eq!(entries["plugins/json/openui/renderer.zip"].get("executable"), None);

    spec["files"][0]["mode"] = json!("0700");
    write_packed_fixture(&spec);
    run_collector(&plugin_component_args()).assert_error("unknown variant `0700`");
}

#[cfg(unix)]
#[test]
fn packed_component_gives_each_file_of_a_tree_the_mode_of_the_tree() {
    let _directory = WorkingDirectory::enter();
    write_tree_fixture();
    let mut spec = tree_spec();
    spec["files"][0]["mode"] = json!("0755");
    write_json("component-spec.json", &spec);
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    for (path, entry) in entries.iter().filter(|(path, _)| path.starts_with("plugins/json/web")) {
        let want = (entry["type"] == json!("component-file")).then_some(&json!(true));
        assert_eq!(entry.get("executable"), want, "{path}");
    }
}

#[cfg(unix)]
#[test]
fn prepared_component_refuses_a_layout() {
    let _directory = WorkingDirectory::enter();
    let fixture = Prepared::new();
    let mut spec = fixture.spec;
    spec["layout"] = json!("metadata/layout.json");
    write_json("component-spec.json", &spec);
    run_collector(&plugin_component_args()).assert_error("names no copied files and no layout");
}

/// The layout fixture with the members of each jar, as the bridge of an `ij_plugin` target states them.
fn member_spec() -> Value {
    let mut spec = layout_spec();
    let library = json!({"library": "@lib//:json-rpc", "jars": ["external/lib/json-rpc-1.0.jar"]});
    spec["jars"][0]["members"] = json!([library]);
    spec["jars"][1]["members"] = json!([{"module": "intellij.json"}]);
    spec["jars"][2]["members"] =
        json!([{"module": "intellij.json.split"}, {"library": "@lib//:split", "jars": ["external/lib/split.jar"]}]);
    spec["jars"][3]["members"] = json!([{"module": "intellij.json.merged"}]);
    spec
}

fn runtime_layout_args() -> Vec<String> {
    let mut args = plugin_component_args();
    args.retain(|arg| !arg.starts_with("--kind="));
    args.push("--kind=intellij.json".into());
    args.push("--runtime-layout-part=component.runtime-layout.json".into());
    args
}

/// The main jar takes the merged content module after its own members, and a content module jar is reused. The merged
/// module has no jar of its own in the part.
#[test]
fn packed_component_writes_the_runtime_layout_part() {
    let _directory = WorkingDirectory::enter();
    write_layout_fixture(&member_spec());
    run_collector(&runtime_layout_args()).assert_success();
    assert_eq!(
        read_json("component.runtime-layout.json"),
        json!({
            "descriptorModule": "intellij.json",
            "directory": "plugins/json",
            "order": "plugin",
            "descriptor": "metadata/plugin.xml",
            "jars": [
                {"destination": "lib/json-rpc-1.0.jar", "members": [{"library": "@lib//:json-rpc", "jars": ["external/lib/json-rpc-1.0.jar"]}]},
                {"destination": "lib/json.jar", "members": [{"module": "intellij.json"}, {"module": "intellij.json.merged"}]},
                {
                    "destination": "lib/modules/intellij.json.split.jar",
                    "members": [{"module": "intellij.json.split"}, {"library": "@lib//:split", "jars": ["external/lib/split.jar"]}],
                    "reused": true
                },
            ],
        })
    );
}

#[test]
fn packed_component_refuses_a_runtime_layout_part_it_cannot_write() {
    type Change = fn(&mut Value, &mut Vec<String>);
    let scenarios: [(&str, Change, &str); 6] = [
        (
            "members without a part",
            |_, args| args.retain(|arg| !arg.starts_with("--runtime-layout-part=")),
            "state their members exactly when the run writes --runtime-layout-part",
        ),
        (
            "a part without members",
            |spec, _| {
                for jar in spec["jars"].as_array_mut().unwrap() {
                    jar.as_object_mut().unwrap().remove("members");
                }
            },
            "state their members exactly when the run writes --runtime-layout-part",
        ),
        (
            "a jar without members",
            |spec, _| {
                spec["jars"][0].as_object_mut().unwrap().remove("members");
            },
            "the jar lib/json-rpc-1.0.jar states no members",
        ),
        (
            "a member with a module and a library",
            |spec, _| spec["jars"][1]["members"][0]["library"] = json!("@lib//:x"),
            "must name one module or one library",
        ),
        (
            "a module with library jars",
            |spec, _| spec["jars"][1]["members"][0]["jars"] = json!(["x.jar"]),
            "the module intellij.json of the jar payload/intellij.json.jar states library jars",
        ),
        (
            "no main jar for the merged module",
            |spec, _| spec["jars"][1]["destination"] = json!("lib/other.jar"),
            "the layout merges content modules into lib/json.jar, and the spec places no such jar",
        ),
    ];
    for (name, change, want) in scenarios {
        let _directory = WorkingDirectory::enter();
        let mut spec = member_spec();
        let mut args = runtime_layout_args();
        change(&mut spec, &mut args);
        write_layout_fixture(&spec);
        let outcome = run_collector(&args);
        assert_ne!(outcome.code, 0, "{name}: accepted");
        assert!(outcome.errors.contains(want), "{name}: {}", outcome.errors);
        assert!(!exists("component.runtime-layout.json"), "{name}: wrote the part");
    }
}

#[test]
fn packed_component_refuses_a_runtime_layout_part_that_is_an_input() {
    let _directory = WorkingDirectory::enter();
    write_layout_fixture(&member_spec());
    let mut args = runtime_layout_args();
    args.retain(|arg| !arg.starts_with("--runtime-layout-part="));
    args.push("--runtime-layout-part=metadata/layout.json".into());
    run_collector(&args).assert_error("conflicts with metadata path metadata/layout.json");
}

/// The mode refuses the optional split module and the required merged one. The jar of the split module is not placed,
/// and the part names it nowhere. The required module stays in the main jar.
#[test]
fn packed_component_drops_the_jar_of_a_refused_optional_module() {
    let _directory = WorkingDirectory::enter();
    let mut spec = member_spec();
    spec["refusedModules"] = json!(["intellij.json.split", "intellij.json.merged"]);
    write_layout_fixture(&spec);
    run_collector(&runtime_layout_args()).assert_success();
    let entries = manifest_entries("component.json");
    let paths: Vec<&String> = entries.keys().collect();
    assert_eq!(paths, ["plugins/json/lib/json-rpc-1.0.jar", "plugins/json/lib/json.jar"]);
    let part = read_json("component.runtime-layout.json");
    assert_eq!(
        part["jars"],
        json!([
            {"destination": "lib/json-rpc-1.0.jar", "members": [{"library": "@lib//:json-rpc", "jars": ["external/lib/json-rpc-1.0.jar"]}]},
            {"destination": "lib/json.jar", "members": [{"module": "intellij.json"}, {"module": "intellij.json.merged"}]},
        ])
    );
}

/// A refused optional module that the main jar merges stays in the bytes of the main jar, and so in the part.
#[test]
fn packed_component_keeps_a_refused_merged_module_in_the_part() {
    let _directory = WorkingDirectory::enter();
    let mut spec = member_spec();
    spec["refusedModules"] = json!(["intellij.json.merged"]);
    write_layout_fixture(&spec);
    write_file("metadata/layout.json", PACKED_LAYOUT.replace("\"required\"", "\"on-demand\""));
    run_collector(&runtime_layout_args()).assert_success();
    let part = read_json("component.runtime-layout.json");
    assert_eq!(
        part["jars"][1],
        json!({"destination": "lib/json.jar", "members": [{"module": "intellij.json"}, {"module": "intellij.json.merged"}]})
    );
    assert_eq!(part["jars"].as_array().unwrap().len(), 3);
}

#[test]
fn packed_component_refuses_a_refusal_it_cannot_apply() {
    type Change = fn(&mut Value);
    let scenarios: [(&str, Change, &str); 3] = [
        (
            "no layout",
            |spec| {
                spec.as_object_mut().unwrap().remove("layout");
                spec["jars"][2] = json!({"destination": "lib/modules/intellij.json.split.jar", "source": "payload/intellij.json.split.jar", "metadata": "metadata/split.json"});
                spec["jars"].as_array_mut().unwrap().pop();
                spec["refusedModules"] = json!(["intellij.json.split"]);
            },
            "names refused modules only with a layout",
        ),
        (
            "a stale module",
            |spec| spec["refusedModules"] = json!(["intellij.json.split", "intellij.json.gone"]),
            "the spec refuses the modules [intellij.json.gone], and the layout has no such module",
        ),
        (
            "a module twice",
            |spec| spec["refusedModules"] = json!(["intellij.json.split", "intellij.json.split"]),
            "is named twice",
        ),
    ];
    for (name, change, want) in scenarios {
        let _directory = WorkingDirectory::enter();
        let mut spec = layout_spec();
        change(&mut spec);
        write_layout_fixture(&spec);
        let outcome = run_collector(&plugin_component_args());
        assert_ne!(outcome.code, 0, "{name}: accepted");
        assert!(outcome.errors.contains(want), "{name}: {}", outcome.errors);
    }
}
