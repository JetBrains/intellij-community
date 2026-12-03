//! Tests of the placement of a module jar by the layout and of the runtime layout part.

use super::*;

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

/// A change of the layout spec.
type LayoutChange = fn(&mut Value);

/// Runs the collector once for each scenario, a name, a change of the layout spec and a text of the refusal, and
/// requires that it refuses the changed spec with that text.
fn require_layout_refusals(scenarios: &[(&str, LayoutChange, &str)]) {
    for &(name, change, want) in scenarios {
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
    require_layout_refusals(&scenarios);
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
    require_layout_refusals(&scenarios);
}
