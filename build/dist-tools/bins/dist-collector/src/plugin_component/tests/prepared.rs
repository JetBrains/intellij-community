//! Tests of the prepared plugin component: the owned trees, the assets, the inventories and the metadata.

use super::*;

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
    assert_eq!(link["symlinkTarget"], "./lib/compiler.jar");
    assert_eq!(link["hash"], filemeta::hash_symlink_target("./lib/compiler.jar"));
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
    let scenarios: [(&str, Change); 12] = [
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
    assert_eq!(link["symlinkTarget"], "./tool");
    assert_eq!(link["hash"], filemeta::hash_symlink_target("./tool"));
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

/// A reused natives jar places its tree for the platform of the component below the plugin directory.
#[cfg(unix)]
#[test]
fn prepared_component_places_the_native_tree_of_a_reused_jar() {
    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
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
        (
            "the former tree version",
            |fixture| fixture.spec["version"] = json!(2),
            "unsupported plugin component version: 2",
        ),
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

/// Direct `files` of a prepared spec bypass the remainder packer, hash their sources directly, take the executable bit
/// only from `executables` (ignoring disk permissions), and fail on collisions with remainder or independent paths.
#[cfg(unix)]
#[test]
fn prepared_component_collects_direct_files_and_applies_executables() {
    use std::os::unix::fs::PermissionsExt;

    let _directory = WorkingDirectory::enter();
    let mut fixture = Prepared::new();
    write_file("resources/agent", "#!/bin/sh\necho hi\n");
    write_file("resources/digests.txt", "abc  agent\n");
    // Deliberately invert disk permissions: non-executable on disk for `agent`, executable on disk for `digests.txt`.
    std::fs::set_permissions("resources/agent", std::fs::Permissions::from_mode(0o644)).unwrap();
    std::fs::set_permissions("resources/digests.txt", std::fs::Permissions::from_mode(0o755)).unwrap();
    fixture.spec["files"] = json!([
        {"destination": "native/agent", "source": "resources/agent"},
        {"destination": "native/digests.txt", "source": "resources/digests.txt"},
    ]);
    fixture.spec["executables"] = json!(["native/agent"]);
    fixture.write();
    run_collector(&plugin_component_args()).assert_success();
    let entries = manifest_entries("component.json");
    assert_eq!(entries["plugins/demo/native/agent"]["source"], "resources/agent");
    assert_eq!(entries["plugins/demo/native/agent"]["executable"], json!(true));
    assert_eq!(entries["plugins/demo/native/agent"].get("mode"), None);
    assert_eq!(entries["plugins/demo/native/digests.txt"]["source"], "resources/digests.txt");
    assert_eq!(entries["plugins/demo/native/digests.txt"].get("executable"), None);
    assert_eq!(entries["plugins/demo/native/digests.txt"].get("mode"), None);

    for output in ["component.json", "component.plugin-classpath-part"] {
        std::fs::remove_file(output).unwrap();
    }

    // Colliding with a remainder file fails.
    fixture.spec["files"] = json!([{"destination": "lib/demo.jar", "source": "resources/digests.txt"}]);
    fixture.spec["executables"] = json!([]);
    fixture.write();
    require_refused("collision with remainder", &["conflicting plugin destinations"]);

    // Colliding with an independent file fails.
    fixture.spec["files"] = json!([{"destination": "lib/member.jar", "source": "resources/digests.txt"}]);
    fixture.write();
    require_refused("collision with independent", &["conflicting plugin destinations"]);

    // Overlapping the remainder directory fails.
    fixture.spec["files"] = json!([{"destination": "native/x", "source": "payload/remainder/x"}]);
    fixture.write();
    require_refused("source overlaps remainder", &["overlaps the remainder"]);
}
