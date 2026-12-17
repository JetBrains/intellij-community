// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::Path;

use testkit::{read_text, require_error, testdata};

use crate::bazel::{BuildFailed, DEFAULT_OUTPUT_GROUP, build_errors, canonical_label, parse_build_events};

/// The events of one build of a distribution and a context plugin pool, in the shape that Bazel writes them. The
/// distribution is a directory output, and the events list each file inside it, over two nested file sets.
const EVENTS: &str = r#"{"id":{"started":{}},"started":{"uuid":"1"}}
{"id":{"namedSet":{"id":"0"}},"namedSetOfFiles":{"files":[{"name":"build/pool.context-plugins.txt","uri":"file:///x","pathPrefix":["bazel-out","local-fastbuild","bin"]}]}}
{"id":{"namedSet":{"id":"1"}},"namedSetOfFiles":{"files":[{"name":"build/pool/amper/lib/amper.jar","pathPrefix":["bazel-out","local-fastbuild","bin"]}]}}
{"id":{"targetCompleted":{"label":"//build:pool","configuration":{"id":"c"}}},"completed":{"success":true,"outputGroup":[{"name":"context_plugin_manifest","fileSets":[{"id":"0"}]},{"name":"default","fileSets":[{"id":"1"}]}]}}
{"id":{"namedSet":{"id":"3"}},"namedSetOfFiles":{"files":[{"name":"build/x.dist/Contents/bin/idea","pathPrefix":["bazel-out","local-fastbuild","bin"]},{"name":"build/x.fingerprint","pathPrefix":["bazel-out","local-fastbuild","bin"]}]}}
{"id":{"namedSet":{"id":"4"}},"namedSetOfFiles":{"files":[{"name":"build/x.dist/Contents/lib/app.jar","pathPrefix":["bazel-out","local-fastbuild","bin"]},{"name":"build/x.distribution","pathPrefix":["bazel-out","local-fastbuild","bin"]}]}}
{"id":{"namedSet":{"id":"2"}},"namedSetOfFiles":{"fileSets":[{"id":"3"},{"id":"4"}]}}
{"id":{"targetCompleted":{"label":"//build:pool","aspect":"//build:aspect.bzl%lint","configuration":{"id":"c"}}},"completed":{"success":true,"outputGroup":[{"name":"default","fileSets":[{"id":"3"}]}]}}
{"id":{"targetCompleted":{"label":"@@//build:x","configuration":{"id":"c"}}},"completed":{"success":true,"outputGroup":[{"name":"default","fileSets":[{"id":"2"}]}],"directoryOutput":[{"name":"build/x.dist","pathPrefix":["bazel-out","local-fastbuild","bin"]}]}}
"#;

#[test]
fn the_build_events_give_the_files_of_each_target_and_group() {
    let outputs = parse_build_events(EVENTS).unwrap();
    assert_eq!(
        outputs.files("//build:pool", "context_plugin_manifest").unwrap(),
        ["bazel-out/local-fastbuild/bin/build/pool.context-plugins.txt"]
    );
    assert_eq!(
        outputs.files("//build:pool", DEFAULT_OUTPUT_GROUP).unwrap(),
        ["bazel-out/local-fastbuild/bin/build/pool/amper/lib/amper.jar"]
    );
    assert_eq!(
        outputs.files("//build:pool", "context_plugin_executables").unwrap(),
        Vec::<String>::new()
    );
}

/// An aspect event names the label of its target. Its outputs stay out of the outputs of the target.
#[test]
fn an_aspect_event_adds_no_files_to_its_target() {
    let outputs = parse_build_events(EVENTS).unwrap();
    assert_eq!(
        outputs.files("//build:pool", DEFAULT_OUTPUT_GROUP).unwrap(),
        ["bazel-out/local-fastbuild/bin/build/pool/amper/lib/amper.jar"]
    );
}

/// The tree of a distribution is one path, so a reader finds `.dist` among a few files. A file whose name only starts
/// with the name of the directory stays a file.
#[test]
fn a_directory_output_is_one_path() {
    let outputs = parse_build_events(EVENTS).unwrap();
    assert_eq!(
        outputs.files("@@//build:x", DEFAULT_OUTPUT_GROUP).unwrap(),
        [
            "bazel-out/local-fastbuild/bin/build/x.dist",
            "bazel-out/local-fastbuild/bin/build/x.distribution",
            "bazel-out/local-fastbuild/bin/build/x.fingerprint",
        ]
    );
}

#[test]
fn a_target_without_events_or_success_fails() {
    let outputs = parse_build_events(EVENTS).unwrap();
    require_error(
        outputs.files("//build:other", DEFAULT_OUTPUT_GROUP),
        "the build events name no completed target //build:other",
    );

    let failed = r#"{"id":{"targetCompleted":{"label":"//build:x"}},"completed":{"success":false}}"#;
    require_error(parse_build_events(failed), "//build:x did not build");

    let unknown_set = r#"{"id":{"targetCompleted":{"label":"//build:x"}},"completed":{"success":true,"outputGroup":[{"name":"default","fileSets":[{"id":"9"}]}]}}"#;
    require_error(parse_build_events(unknown_set), "names the file set 9, which no event defines");
    require_error(parse_build_events("{"), "line 1 is not a build event");
}

#[test]
fn a_label_of_the_main_repository_loses_its_repository_prefix() {
    assert_eq!(canonical_label("@@//build:x"), "//build:x");
    assert_eq!(canonical_label("@//build:x"), "//build:x");
    assert_eq!(canonical_label("//build:x"), "//build:x");
    assert_eq!(canonical_label("@community//build:x"), "@community//build:x");
}

/// `testdata/load-failure.build-events.json` holds the progress, aborted and finished events of a build of
/// `//build:sample_dist` with an undefined name in `build/dist_plan.bzl`, with color on. The repository root of that
/// build is `/work/idea`.
#[test]
fn a_failed_build_gives_its_error_lines_relative_to_the_root() {
    let text = read_text(testdata("load-failure.build-events.json"));
    assert_eq!(
        build_errors(&text, Path::new("/work/idea")),
        [
            "build/dist_plan.bzl:1054:42: name '_PLAN_SampleProduct' is not defined",
            "Skipping '//build:sample_dist_launch': error loading package 'build': at \
             build/dev_run_configuration_test.bzl:38:6: compilation of module 'build/dist_plan.bzl' failed",
            "error loading package 'build': at build/dev_run_configuration_test.bzl:38:6: compilation of module \
             'build/dist_plan.bzl' failed",
        ]
    );
}

#[test]
fn an_error_line_can_cross_two_chunks_and_a_broken_line_is_skipped() {
    let text = concat!(
        r#"{"id":{"progress":{}},"progress":{"stderr":"\u001b[31m\u001b[1mERROR: \u001b[0m/r/a.bzl:1: no"}}"#,
        "\n{broken\n",
        r#"{"id":{"progress":{}},"progress":{"stderr":"pe\r\nERROR: /r/a.bzl:1: nope\nERROR: Build did NOT complete successfully\n"}}"#,
        "\n",
    );
    assert_eq!(build_errors(text, Path::new("/r")), ["a.bzl:1: nope"]);
}

#[test]
fn without_error_lines_the_aborted_and_finished_events_are_the_answer() {
    let text = concat!(
        r#"{"id":{"pattern":{}},"aborted":{"reason":"LOADING_FAILURE","description":"error loading package 'x'"}}"#,
        "\n",
        r#"{"id":{"buildFinished":{}},"finished":{"failureDetail":{"message":"at /r/x.bzl:2: broken"}}}"#,
        "\n",
    );
    assert_eq!(
        build_errors(text, Path::new("/r")),
        ["error loading package 'x'", "at x.bzl:2: broken"]
    );
    assert_eq!(build_errors("", Path::new("/r")), Vec::<String>::new(), "no file gives no lines");
}

#[test]
fn a_build_failure_names_the_command_and_the_error_lines() {
    let failed = BuildFailed {
        command: "bazel build //a".to_owned(),
        exit_code: 1,
        errors: vec!["a.bzl:1: nope".to_owned()],
    };
    assert_eq!(failed.to_string(), "bazel build //a failed with exit code 1\n  a.bzl:1: nope");
}
