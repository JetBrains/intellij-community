// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::{Path, PathBuf};

use pluginlayout::{Layout, Loading, Placement};
use testkit::{TempDir, read_text, require_absent, require_error};

use super::*;
use crate::test_support::{build_number_file, descriptor_jar, lines, mode_request, path_string, require_refused_request, run_request};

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

/// The plugin of the end-to-end cases. `extra.xml` of the descriptor module states the content, and an include of its
/// own module resolves in it. `core` is embedded, `remoteRun` has packed deps, `legacy` merges into the main jar, and
/// `ultimate` is unbound.
const PLUGIN_XML: &str = r#"<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">
  <id>intellij.vagrant</id>
  <name>Vagrant</name>
  <description>Vagrant &amp; boxes</description>
  <product-descriptor code="PVAGRANT" release-date="__DATE__" release-version="__VERSION__"/>
  <xi:include href="/META-INF/extra.xml"/>
</idea-plugin>"#;

const EXTRA_XML: &str = r#"<idea-plugin>
  <content>
    <module name="intellij.vagrant.core" loading="embedded"/>
    <module name="intellij.vagrant.legacy" loading="required"/>
    <module name="intellij.vagrant.ultimate" loading="on-demand"/>
    <module name="intellij.vagrant.remoteRun"/>
  </content>
</idea-plugin>"#;

struct Fixture {
    dir: TempDir,
}

impl Fixture {
    fn new() -> Self {
        let fixture = Self { dir: TempDir::new() };
        let dir = fixture.dir.path();
        descriptor_jar(
            dir,
            "vagrant.jar",
            &[
                ("META-INF/plugin.xml", PLUGIN_XML),
                ("META-INF/extra.xml", EXTRA_XML),
                ("a.txt", "a"),
            ],
        );
        descriptor_jar(
            dir,
            "core.jar",
            &[(
                "intellij.vagrant.core.xml",
                r#"<idea-plugin package="com.vagrant.core"><extensions defaultExtensionNs="com.intellij"/></idea-plugin>"#,
            )],
        );
        descriptor_jar(
            dir,
            "legacy.jar",
            &[("intellij.vagrant.legacy.xml", r#"<idea-plugin package="com.vagrant.legacy"/>"#)],
        );
        descriptor_jar(
            dir,
            "remoteRun.jar",
            &[(
                "intellij.vagrant.remoteRun.xml",
                r#"<idea-plugin package="com.vagrant.remote"><dependencies/></idea-plugin>"#,
            )],
        );
        build_number_file(dir, "263.100.5");
        fixture
    }

    fn path(&self, name: &str) -> String {
        path_string(&self.dir.path().join(name))
    }

    fn request(&self) -> Vec<String> {
        let path = |name: &str| self.path(name);
        vec![
            "--bound-modules".to_owned(),
            format!("--out={}", path("out/vagrant.plugin.xml")),
            format!("--reserialized-output={}", path("out/vagrant.classpath.xml")),
            format!("--layout={}", path("out/vagrant.layout.json")),
            format!("--descriptor-module=intellij.vagrant={}", path("vagrant.jar")),
            format!("--content-module=intellij.vagrant.remoteRun={}", path("remoteRun.jar")),
            format!("--content-module=intellij.vagrant.legacy={}", path("legacy.jar")),
            format!("--content-module=intellij.vagrant.core={}", path("core.jar")),
            "--content-module-with-packed-deps=intellij.vagrant.remoteRun".to_owned(),
            "--skip-unbound-optional-modules".to_owned(),
            format!("--build-number-file={}", path("build.txt")),
            "--compatible-build-range=NEWER_WITH_SAME_BASELINE".to_owned(),
        ]
    }

    /// The request of the plugin mode that `dist_plugin_descriptor` states for the same plugin.
    fn plugin_mode_request(&self, output: &str) -> Vec<String> {
        let path = |name: &str| self.path(name);
        vec![
            format!("--out={output}"),
            "--main-module=intellij.vagrant".to_owned(),
            format!("--source-in-jar=META-INF/plugin.xml={}", path("vagrant.jar")),
            format!("--build-number-file={}", path("build.txt")),
            "--compatible-build-range=NEWER_WITH_SAME_BASELINE".to_owned(),
            "--refused-content-module=intellij.vagrant.ultimate".to_owned(),
            "--separate-jar=intellij.vagrant.core".to_owned(),
            "--separate-jar=intellij.vagrant.remoteRun".to_owned(),
            format!("--plugin-descriptor-in-jar=META-INF/extra.xml={}", path("vagrant.jar")),
            format!("--plugin-descriptor-in-jar=intellij.vagrant.core.xml={}", path("core.jar")),
            format!("--plugin-descriptor-in-jar=intellij.vagrant.legacy.xml={}", path("legacy.jar")),
            format!(
                "--plugin-descriptor-in-jar=intellij.vagrant.remoteRun.xml={}",
                path("remoteRun.jar")
            ),
        ]
    }

    fn run(&self, request: &[String]) -> u8 {
        run_request(self.dir.path(), request)
    }
}

/// The descriptor has the bytes of the plugin mode for the same plugin, and the layout places each module.
#[test]
fn the_descriptor_has_the_bytes_of_the_plugin_mode() {
    let fixture = Fixture::new();
    assert_eq!(fixture.run(&fixture.request()), 0);
    let expected = fixture.path("plugin-mode.xml");
    assert_eq!(fixture.run(&fixture.plugin_mode_request(&expected)), 0);
    let descriptor = read_text(fixture.path("out/vagrant.plugin.xml"));
    assert_eq!(descriptor, read_text(&expected));
    assert!(descriptor.contains("<version>263.100.5</version>"), "{descriptor}");
    assert!(descriptor.contains(r#"since-build="263.100" until-build="263.*""#), "{descriptor}");
    assert!(!descriptor.contains("product-descriptor"), "{descriptor}");
    assert!(!descriptor.contains("intellij.vagrant.ultimate"), "{descriptor}");
    assert!(
        descriptor.contains(r#"package="com.vagrant.remote" separate-jar="true""#),
        "{descriptor}"
    );
    assert!(!descriptor.contains(r#"package="com.vagrant.legacy" separate-jar"#), "{descriptor}");
    assert_eq!(
        read_text(fixture.path("out/vagrant.classpath.xml")),
        crate::reserialize(&descriptor).expect("reserializes")
    );

    let layout = Layout::read(&fixture.dir.path().join("out/vagrant.layout.json")).expect("the layout");
    let placements: Vec<(&str, Loading, &Placement, bool)> = layout
        .content_modules
        .iter()
        .map(|module| (module.name.as_str(), module.loading, &module.placement, module.separate_jar))
        .collect();
    assert_eq!(
        placements,
        [
            (
                "intellij.vagrant.core",
                Loading::Embedded,
                &Placement::Jar("lib/intellij.vagrant.core.jar".to_owned()),
                true
            ),
            ("intellij.vagrant.legacy", Loading::Required, &Placement::MainJar, false),
            (
                "intellij.vagrant.remoteRun",
                Loading::Optional,
                &Placement::Jar("lib/modules/intellij.vagrant.remoteRun.jar".to_owned()),
                true
            ),
        ]
    );
    assert_eq!(layout.skipped_modules, ["intellij.vagrant.ultimate"]);
}

/// A load path that two bound jars hold fails when a lookup asks for it, and changes nothing when none does.
#[test]
fn a_load_path_of_two_bound_jars_is_ambiguous() {
    let fixture = Fixture::new();
    let dir = fixture.dir.path();
    descriptor_jar(
        dir,
        "legacy.jar",
        &[
            ("intellij.vagrant.legacy.xml", r#"<idea-plugin package="com.vagrant.legacy"/>"#),
            ("META-INF/unused.xml", "<idea-plugin/>"),
        ],
    );
    descriptor_jar(
        dir,
        "core.jar",
        &[
            ("intellij.vagrant.core.xml", "<idea-plugin/>"),
            ("META-INF/unused.xml", "<idea-plugin/>"),
        ],
    );
    assert_eq!(fixture.run(&fixture.request()), 0);

    descriptor_jar(
        dir,
        "core.jar",
        &[
            ("intellij.vagrant.core.xml", "<idea-plugin/>"),
            ("META-INF/extra.xml", "<idea-plugin/>"),
        ],
    );
    let output = fixture.path("out/vagrant.plugin.xml");
    std::fs::remove_file(&output).expect("the first run wrote it");
    let request = fixture.request();
    let values: Vec<&str> = request.iter().map(String::as_str).collect();
    let error = mode_request(&values).and_then(run).expect_err("an ambiguous include");
    assert!(
        format!("{error:#}").contains("'META-INF/extra.xml' is in more than one bound jar"),
        "{error:#}"
    );
    require_absent(&output);
}

#[test]
fn a_failed_run_writes_no_output() {
    for (name, change, want) in [
        (
            "no plugin.xml",
            (|dir: &Path| {
                descriptor_jar(dir, "vagrant.jar", &[("META-INF/extra.xml", EXTRA_XML)]);
            }) as fn(&Path),
            "META-INF/plugin.xml is not in",
        ),
        (
            "an unbound required module",
            |dir| {
                descriptor_jar(
                    dir,
                    "vagrant.jar",
                    &[
                        ("META-INF/plugin.xml", PLUGIN_XML),
                        ("META-INF/extra.xml", &EXTRA_XML.replace("on-demand", "required")),
                    ],
                );
            },
            "the descriptor names the required content module 'intellij.vagrant.ultimate'",
        ),
        (
            "no module descriptor",
            |dir| {
                descriptor_jar(dir, "legacy.jar", &[("other.xml", "<idea-plugin/>")]);
            },
            "intellij.vagrant.legacy.xml of the content module intellij.vagrant.legacy is in no bound jar",
        ),
        (
            "an unknown loading",
            |dir| {
                descriptor_jar(
                    dir,
                    "vagrant.jar",
                    &[
                        ("META-INF/plugin.xml", PLUGIN_XML),
                        ("META-INF/extra.xml", &EXTRA_XML.replace("on-demand", "lazy")),
                    ],
                );
            },
            "the loading rule 'lazy' is unknown",
        ),
    ] {
        let fixture = Fixture::new();
        change(fixture.dir.path());
        let request = fixture.request();
        let values: Vec<&str> = request.iter().map(String::as_str).collect();
        let error = mode_request(&values).and_then(run).expect_err(name);
        assert!(format!("{error:#}").contains(want), "{name}: {error:#}");
        assert_eq!(fixture.run(&request), 1, "{name}");
        for output in ["out/vagrant.plugin.xml", "out/vagrant.classpath.xml", "out/vagrant.layout.json"] {
            require_absent(fixture.path(output));
        }
    }
}
