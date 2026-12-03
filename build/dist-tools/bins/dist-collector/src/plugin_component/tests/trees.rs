//! Tests of a copied tree of a packed component and of the modes of its files.

use super::*;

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

/// The manifest of a packed plugin with a copied tree does not depend on the umask or on the modes in the tree. A child
/// run collects under each umask, once with a tree of mode 0555, as Bazel leaves an output, and once with files of mode
/// 0644.
#[cfg(unix)]
#[test]
fn the_manifest_does_not_depend_on_the_umask_or_the_tree_modes() {
    let Some(setup) = testkit::rerun_under_shell_with_equal_output(
        "plugin_component::tests::trees::the_manifest_does_not_depend_on_the_umask_or_the_tree_modes",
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
