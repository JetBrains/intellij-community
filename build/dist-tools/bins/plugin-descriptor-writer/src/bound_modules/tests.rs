// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::PathBuf;

use pluginlayout::{Layout, Loading, Placement};
use testkit::{TempDir, require_error};

use super::*;
use crate::test_support::{lines, mode_request, require_refused_request, run_request};

/// The request of the vagrant plugin: one content module with `packed_deps`, two without.
const REQUEST: [&str; 11] = [
    "--bound-modules",
    "--out=out/vagrant.plugin.xml",
    "--layout=out/vagrant.layout.json",
    "--descriptor-module=intellij.vagrant=bazel-out/vagrant.jar",
    "--content-module=intellij.vagrant.remoteRun=bazel-out/remoteRun.jar",
    "--content-module=intellij.vagrant.legacy=bazel-out/legacy.jar",
    "--content-module=intellij.vagrant.core=bazel-out/core.jar",
    "--content-module-with-packed-deps=intellij.vagrant.remoteRun",
    "--skip-unbound-optional-modules",
    "--build-number-file=build.txt",
    "--compatible-build-range=NEWER_WITH_SAME_BASELINE",
];

fn parsed(request: &[&str]) -> BoundRequest {
    mode_request(request).and_then(parse).unwrap_or_else(|error| panic!("{error:#}"))
}

/// The request without the options that start with `remove`, and with the lines `add`. An empty `remove` keeps every
/// option.
fn changed(remove: &str, add: &[&str]) -> Vec<String> {
    let mut request: Vec<String> = lines(&REQUEST)
        .into_iter()
        .filter(|line| remove.is_empty() || !line.starts_with(remove))
        .collect();
    request.extend(lines(add));
    request
}

fn module(name: &str, jar: &str, has_packed_deps: bool) -> BoundModule {
    BoundModule {
        name: name.to_owned(),
        jar: jar.into(),
        has_packed_deps,
    }
}

#[test]
fn the_whole_request_is_read() {
    assert_eq!(
        parsed(&REQUEST),
        BoundRequest {
            output: "out/vagrant.plugin.xml".into(),
            reserialized_output: None,
            layout: "out/vagrant.layout.json".into(),
            descriptor_module: module("intellij.vagrant", "bazel-out/vagrant.jar", false),
            content_modules: vec![
                module("intellij.vagrant.remoteRun", "bazel-out/remoteRun.jar", true),
                module("intellij.vagrant.legacy", "bazel-out/legacy.jar", false),
                module("intellij.vagrant.core", "bazel-out/core.jar", false),
            ],
            skip_unbound_optional_modules: true,
            build_number_file: PathBuf::from("build.txt"),
            compatible_build_range: CompatibleBuildRange::NewerWithSameBaseline,
        }
    );
}

#[test]
fn a_request_without_content_modules_is_read() {
    let request = parsed(&[
        "--bound-modules",
        "--out=o.xml",
        "--reserialized-output=c.xml",
        "--layout=l.json",
        "--descriptor-module=intellij.cron=cron.jar",
        "--build-number-file=build.txt",
        "--compatible-build-range=EXACT",
    ]);
    assert_eq!(request.content_modules, Vec::new());
    assert_eq!(request.reserialized_output, Some(PathBuf::from("c.xml")));
    assert_eq!(request.compatible_build_range, CompatibleBuildRange::Exact);
    assert!(!request.skip_unbound_optional_modules);
}

#[test]
fn a_request_the_bridge_cannot_state_is_refused() {
    let module_twice = changed("", &["--content-module=intellij.vagrant.core=other.jar"]);
    let descriptor_bound = changed("", &["--content-module=intellij.vagrant=other.jar"]);
    let unknown_packed = changed("", &["--content-module-with-packed-deps=intellij.vagrant.absent"]);
    let packed_twice = changed("", &["--content-module-with-packed-deps=intellij.vagrant.remoteRun"]);
    let no_file = changed("--build-number-file", &[]);
    let no_range = changed("--compatible-build-range", &[]);
    let restricted = changed("--compatible-build-range", &["--compatible-build-range=RESTRICTED_TO_SAME_RELEASE"]);
    let old_stamp = changed("", &["--since-build=263.1"]);
    let no_jar = changed("--descriptor-module", &["--descriptor-module=intellij.vagrant="]);
    let slash = changed("--descriptor-module", &["--descriptor-module=intellij/vagrant=v.jar"]);
    let unknown = changed("", &["--embed-content-modules=true"]);
    let no_layout = changed("--layout", &[]);
    let valued_flag = changed("--skip-unbound-optional-modules", &["--skip-unbound-optional-modules=true"]);
    for (name, request, want) in [
        (
            "a module bound twice",
            &module_twice,
            "the module 'intellij.vagrant.core' is bound twice",
        ),
        (
            "the descriptor module as a content module",
            &descriptor_bound,
            "the module 'intellij.vagrant' is bound twice",
        ),
        (
            "packed deps of an unbound module",
            &unknown_packed,
            "names 'intellij.vagrant.absent', which no --content-module binds",
        ),
        ("packed deps twice", &packed_twice, "names 'intellij.vagrant.remoteRun' twice"),
        ("no build number file", &no_file, "--build-number-file is required"),
        ("no range", &no_range, "--compatible-build-range is required"),
        (
            "a range no rule states",
            &restricted,
            "'RESTRICTED_TO_SAME_RELEASE' is not supported",
        ),
        ("a stamp of the ij_plugin rule", &old_stamp, "unknown option: --since-build"),
        ("a binding without a jar", &no_jar, "is '<module>=<jar>'"),
        ("a module name with a slash", &slash, "is not a module name"),
        ("an option of the plugin mode", &unknown, "unknown option: --embed-content-modules"),
        ("no layout", &no_layout, "--layout is required"),
        ("a valued flag", &valued_flag, "--skip-unbound-optional-modules takes no value"),
    ] {
        let values: Vec<&str> = request.iter().map(String::as_str).collect();
        require_refused_request(name, &values, parse, want);
    }
}

#[test]
fn the_stamps_are_those_of_the_plugin_mode() {
    let mut request = parsed(&REQUEST);
    let stamps = |version: &str, since: &str, until: &str| Stamps {
        version: version.to_owned(),
        since_build: since.to_owned(),
        until_build: until.to_owned(),
    };
    assert_eq!(
        resolve_stamps(&request, "263.SNAPSHOT").expect("resolves"),
        stamps("263.99999999.0", "263.SNAPSHOT", "263.SNAPSHOT")
    );
    assert_eq!(
        resolve_stamps(&request, "263.1234.5").expect("resolves"),
        stamps("263.1234.5", "263.1234", "263.*")
    );
    request.compatible_build_range = CompatibleBuildRange::Exact;
    assert_eq!(
        resolve_stamps(&request, "263.1234.5").expect("resolves"),
        stamps("263.1234.5", "263.1234.5", "263.1234.5")
    );
    require_error(resolve_stamps(&request, "abc"), "is expected to match the Semantic Versioning");
}

fn element(name: &str, loading: Loading) -> ContentElement {
    ContentElement {
        name: name.to_owned(),
        loading,
    }
}

#[test]
fn the_layout_follows_the_conventions_of_ij_plugin() {
    let request = parsed(&REQUEST);
    let content = [
        element("intellij.vagrant.core", Loading::Embedded),
        element("intellij.vagrant.legacy", Loading::Required),
        element("intellij.vagrant.ultimate", Loading::OnDemand),
        element("intellij.vagrant.remoteRun", Loading::Optional),
    ];
    // Every bound module states `package`. The embedded one and the one with packed deps keep their own jar.
    let layout = plan_layout(&request, &content, |_| Ok(true)).expect("the layout");
    assert_eq!(layout.descriptor_module, "intellij.vagrant");
    assert_eq!(layout.skipped_modules, ["intellij.vagrant.ultimate"]);
    let placements: Vec<(&str, &Placement, bool)> = layout
        .content_modules
        .iter()
        .map(|module| (module.name.as_str(), &module.placement, module.separate_jar))
        .collect();
    assert_eq!(
        placements,
        [
            (
                "intellij.vagrant.core",
                &Placement::Jar("lib/intellij.vagrant.core.jar".to_owned()),
                true
            ),
            ("intellij.vagrant.legacy", &Placement::MainJar, false),
            (
                "intellij.vagrant.remoteRun",
                &Placement::Jar("lib/modules/intellij.vagrant.remoteRun.jar".to_owned()),
                true
            ),
        ]
    );

    // Without `package`, no module merges and none takes `separate-jar`.
    let layout = plan_layout(&request, &content, |_| Ok(false)).expect("the layout");
    assert!(layout.main_jar_modules().next().is_none());
    assert!(layout.content_modules.iter().all(|module| !module.separate_jar));
    Layout::from_slice(layout.to_text().expect("text").as_bytes()).expect("the layout reads back");
}

#[test]
fn the_binding_is_strict_in_both_directions() {
    let request = parsed(&REQUEST);
    let mut strict = parsed(&REQUEST);
    strict.skip_unbound_optional_modules = false;
    let all = [
        element("intellij.vagrant.core", Loading::Embedded),
        element("intellij.vagrant.legacy", Loading::Required),
        element("intellij.vagrant.remoteRun", Loading::Optional),
    ];
    let with = |extra: ContentElement| {
        let mut content = all.to_vec();
        content.push(extra);
        content
    };
    for (name, request, content, want) in [
        (
            "an unbound required module",
            &request,
            with(element("intellij.vagrant.x", Loading::Required)),
            "the descriptor names the required content module 'intellij.vagrant.x', and the plugin binds no target to it",
        ),
        (
            "an unbound embedded module",
            &request,
            with(element("intellij.vagrant.x", Loading::Embedded)),
            "the embedded content module 'intellij.vagrant.x'",
        ),
        (
            "an unbound optional module without the skip",
            &strict,
            with(element("intellij.vagrant.x", Loading::Optional)),
            "the optional content module 'intellij.vagrant.x'",
        ),
        (
            "a bound module that the descriptor does not name",
            &request,
            all[..2].to_vec(),
            "the plugin binds the content modules [intellij.vagrant.remoteRun], and its descriptor names no such module",
        ),
        (
            "a module named twice",
            &request,
            with(element("intellij.vagrant.core", Loading::Embedded)),
            "names the content module 'intellij.vagrant.core' twice",
        ),
    ] {
        let error = plan_layout(request, &content, |_| Ok(false)).expect_err(name);
        assert!(format!("{error:#}").contains(want), "{name}: {error:#}");
    }
}

#[test]
fn the_mode_does_not_write_yet() {
    let dir = TempDir::new();
    assert_eq!(run_request(dir.path(), &lines(&REQUEST)), 1);
}
