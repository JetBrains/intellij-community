use std::fs;

use testkit::write_file;

use crate::spec::read_spec;
use crate::test_support::Fixture;

fn spec_json(fixture: &Fixture) -> serde_json::Value {
    let spec = &fixture.spec;
    serde_json::json!({
        "version": 2,
        "target": spec.target,
        "workspace": spec.workspace,
        "root": spec.root,
        "fingerprint": spec.fingerprint,
        "homePrefix": spec.home_prefix,
        "layout": spec.layout,
        "files": spec.files,
        "trees": spec.trees,
        "launcher": spec.launcher,
        "vmOptions": spec.vm_options,
        "vmOptionsVariable": spec.vm_options_variable,
        "runtimeModuleRepository": spec.runtime_module_repository,
        "launch": {
            "programArguments": spec.launch.program_arguments,
            "workingDirectory": spec.launch.working_directory,
            "env": spec.launch.env,
            "unsetEnv": spec.launch.unset_env,
        },
    })
}

fn write_spec(fixture: &Fixture, value: &serde_json::Value) -> std::path::PathBuf {
    let file = fixture.directory.path().join("idea.home.json");
    let _ = fs::remove_file(&file);
    write_file(&file, value.to_string());
    file
}

#[test]
fn a_spec_reads_back() {
    let fixture = Fixture::new("Contents");
    let file = write_spec(&fixture, &spec_json(&fixture));
    assert_eq!(read_spec(&file).unwrap(), fixture.spec);
}

#[test]
fn a_spec_of_another_version_fails() {
    let fixture = Fixture::new("");
    let mut value = spec_json(&fixture);
    value["version"] = 1.into();
    let error = format!("{:#}", read_spec(&write_spec(&fixture, &value)).unwrap_err());
    assert!(error.ends_with("the version is 1, not 2. Build the target again"), "{error}");
}

#[test]
fn a_relative_source_and_a_bad_variable_fail() {
    let fixture = Fixture::new("");
    let mut value = spec_json(&fixture);
    value["files"]["lib/app.jar"] = "lib/app.jar".into();
    let error = format!("{:#}", read_spec(&write_spec(&fixture, &value)).unwrap_err());
    assert!(
        error.ends_with("the source of lib/app.jar is not an absolute path: lib/app.jar"),
        "{error}"
    );

    let mut value = spec_json(&fixture);
    value["vmOptionsVariable"] = "idea vm".into();
    let error = format!("{:#}", read_spec(&write_spec(&fixture, &value)).unwrap_err());
    assert!(
        error.ends_with(r#"`vmOptionsVariable` is not a variable name: "idea vm""#),
        "{error}"
    );
}

#[test]
fn a_file_below_a_tree_has_its_source_in_the_tree() {
    let fixture = Fixture::new("");
    assert_eq!(
        fixture.spec.source("jbr/bin/java", None).unwrap(),
        fixture.spec.trees["jbr"].join("bin/java")
    );
    assert_eq!(fixture.spec.source("lib/app.jar", None).unwrap(), fixture.spec.files["lib/app.jar"]);
    let error = format!("{:#}", fixture.spec.source("plugins/a/lib/a.jar", Some("_main/a.jar")).unwrap_err());
    assert_eq!(error, "the home spec names no source for plugins/a/lib/a.jar");
}

/// A content module jar of an `ij_plugin` component has its source by its runfile, because the analysis does not know
/// its destination. A file of `files` and a file of a tree win.
#[test]
fn a_file_without_a_destination_has_its_source_by_its_runfile() {
    let mut fixture = Fixture::new("");
    let jar = fixture.directory.path().join("bazel-out/a/intellij.a.jar");
    fixture.spec.sources.insert("_main/a/intellij.a.jar".to_owned(), jar.clone());
    assert_eq!(
        fixture
            .spec
            .source("plugins/a/lib/modules/intellij.a.jar", Some("_main/a/intellij.a.jar"))
            .unwrap(),
        jar
    );
    fixture.spec.sources.insert("_main/lib/app.jar".to_owned(), jar.clone());
    assert_eq!(
        fixture.spec.source("lib/app.jar", Some("_main/lib/app.jar")).unwrap(),
        fixture.spec.files["lib/app.jar"]
    );
    fixture.spec.sources.insert("_main/jbr/bin/java".to_owned(), jar);
    assert_eq!(
        fixture.spec.source("jbr/bin/java", Some("_main/jbr/bin/java")).unwrap(),
        fixture.spec.trees["jbr"].join("bin/java")
    );

    let mut value = spec_json(&fixture);
    value["sources"] = serde_json::json!({"_main/a.jar": "relative/a.jar"});
    let error = format!("{:#}", read_spec(&write_spec(&fixture, &value)).unwrap_err());
    assert!(
        error.ends_with("the source of the runfile _main/a.jar is not an absolute path: relative/a.jar"),
        "{error}"
    );
}

#[test]
fn a_launch_with_an_unknown_key_or_a_bad_variable_fails() {
    let fixture = Fixture::new("");
    let mut value = spec_json(&fixture);
    value["launch"]["args"] = serde_json::json!([]);
    let error = format!("{:#}", read_spec(&write_spec(&fixture, &value)).unwrap_err());
    assert!(error.contains("unknown field `args`"), "{error}");

    let mut value = spec_json(&fixture);
    value["launch"]["unsetEnv"] = serde_json::json!(["A=B"]);
    let error = format!("{:#}", read_spec(&write_spec(&fixture, &value)).unwrap_err());
    assert!(
        error.ends_with(r#"`launch` names a variable that is not a variable name: "A=B""#),
        "{error}"
    );

    let mut value = spec_json(&fixture);
    value["launch"]["workingDirectory"] = "runfiles".into();
    let error = format!("{:#}", read_spec(&write_spec(&fixture, &value)).unwrap_err());
    assert!(
        error.ends_with("`launch.workingDirectory` is not an absolute path: runfiles"),
        "{error}"
    );
}
