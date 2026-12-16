// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::{BTreeMap, BTreeSet};
use std::path::PathBuf;

use tempfile::TempDir;
use testkit::Run;

use crate::assemble::{AssembledPart, Layout, PluginLayout, assemble};
use crate::descriptor::ContentModule;
use crate::facts::RuntimeFacts;
use crate::libraries::{Libraries, PlacedLibrary, apparent_label, fold_owners, library_id};
use crate::part::{LAYOUT_ORDER, Member, PLUGIN_ORDER, Part, PartJar};
use crate::run;

/// `p.main` depends on the library `a` and on `b`, which only it names. `p.other` depends on `shared`, whose jar the
/// libraries `shared1` and `shared2` hold too.
const TEST_FACTS: &str = r#"{
  "modules": {
    "p.main": {"dependencies": [{"library": "@@lib+//:a"}, {"library": "@@lib+//:p-main-b"}, {"module": "p.other"}]},
    "p.other": {"dependencies": [{"library": "@@lib+//:p-other-shared"}, {"library": "@@lib+//:a"}]},
    "intellij.idea.customization": {"dependencies": [{"module": "b", "contentModule": true}, {"library": "@@lib+//:alpha"}]},
    "intellij.platform.util": {"dependencies": [{"library": "@@lib+//:alpha"}]},
    "p.content": {}
  },
  "libraries": {
    "@@lib+//:a": ["a1.jar", "a2.jar"],
    "@@lib+//:alpha": ["alpha.jar"],
    "@@lib+//:p-main-b": ["b-1.0.jar"],
    "@@lib+//:p-other-shared": ["shared.jar"],
    "@@lib+//:shared1": ["shared.jar"],
    "@@lib+//:shared2": ["shared.jar"]
  }
}"#;

const TEST_PLAN: &str = r#"{
  "plugin": "p.main",
  "variant": "",
  "assets": [
    {"module": "p.content"},
    {"destination": "lib/modules/p.natives.jar", "recipe": {"sources": [
      {"input": "p.natives", "kind": "module", "filter": "module-v1"},
      {"input": "@lib//:natives", "kind": "library", "filter": "library-v1"}
    ], "writer": {"mergeEntities": true, "nativeLib": "natives"}}},
    {"destination": "lib/p.jar", "recipe": {"sources": [
      {"input": "descriptor:p.main", "kind": "file", "filter": "none", "entry": "META-INF/plugin.xml", "options": ["patch"]},
      {"input": "p.main", "kind": "module", "filter": "module-v1"},
      {"input": "p.other", "kind": "module", "filter": "module-v1"},
      {"input": "@lib//:a", "kind": "library", "filter": "library-v1"}
    ], "writer": {"manifest": "drop", "mergeEntities": true}}},
    {"destination": "lib/a2.jar", "recipe": {"sources": [
      {"input": "@lib//:a/a2.jar", "kind": "archive", "filter": "library-v1"}
    ], "writer": {"mergeEntities": true}}},
    {"destination": "lib/resources.jar", "recipe": {"sources": [
      {"input": "layout-assets:0:output", "kind": "prepared", "filter": "prepared"}
    ], "writer": {"manifest": "drop", "mergeEntities": true}}},
    {"destination": "js", "inputs": ["module-resource:0:source"], "kind": "tree", "classPath": false}
  ],
  "operations": [
    {"id": "layout-assets:0", "kind": "layout-assets", "inputs": [{"artifact": "p.main"}], "output": "layout-assets:0:output", "manifest": "keep",
      "layoutAssets": {"format": "entries", "assets": [{"destination": "", "sources": [0], "transform": {"kind": "archive-tree"}}]}}
  ]
}"#;

const TEST_CATALOGUE: &str = r#"{
  "version": 1,
  "artifacts": [
    {"id": "p.main", "kind": "file", "root": "bazel-out/bin/p/main.jar"},
    {"id": "@lib//:a/a1.jar", "kind": "file", "root": "external/lib+/a1.jar"},
    {"id": "@lib//:a/a2.jar", "kind": "file", "root": "external/lib+/a2.jar"}
  ],
  "libraries": [
    {"id": "@lib//:a", "files": [{"artifact": "@lib//:a/a1.jar"}, {"artifact": "@lib//:a/a2.jar"}]}
  ]
}"#;

/// A temporary directory that holds the input files of one test.
struct Files(TempDir);

impl Files {
    fn new() -> Self {
        Self(tempfile::tempdir().unwrap())
    }

    fn write(&self, name: &str, content: &str) -> String {
        let file = self.path(name);
        std::fs::write(&file, content).unwrap();
        file.display().to_string()
    }

    fn path(&self, name: &str) -> PathBuf {
        self.0.path().join(name)
    }
}

fn test_facts() -> RuntimeFacts {
    serde_json::from_str(TEST_FACTS).unwrap()
}

fn modules(names: &[&str]) -> Vec<Member> {
    names
        .iter()
        .map(|name| Member {
            module: (*name).to_owned(),
            ..Member::default()
        })
        .collect()
}

fn library(label: &str, jars: &[&str]) -> Member {
    Member {
        library: label.to_owned(),
        jars: jars.iter().map(|jar| (*jar).to_owned()).collect(),
        ..Member::default()
    }
}

fn jar(destination: &str, members: Vec<Member>) -> PartJar {
    PartJar {
        destination: destination.to_owned(),
        members,
        reused: false,
    }
}

fn reused_jar(destination: &str, members: Vec<Member>) -> PartJar {
    PartJar {
        destination: destination.to_owned(),
        members,
        reused: true,
    }
}

fn plugin_part(descriptor_module: &str, directory: &str, jars: Vec<PartJar>) -> Part {
    Part {
        descriptor_module: descriptor_module.to_owned(),
        directory: directory.to_owned(),
        order: PLUGIN_ORDER.to_owned(),
        descriptor: "plugin.xml".to_owned(),
        jars,
    }
}

fn layout_part(descriptor_module: &str, jars: Vec<PartJar>) -> Part {
    Part {
        descriptor_module: descriptor_module.to_owned(),
        order: LAYOUT_ORDER.to_owned(),
        jars,
        ..Part::default()
    }
}

/// A layout part as the assembly takes it.
fn in_part_order(part: Part, frontend_only: bool) -> AssembledPart {
    AssembledPart {
        part,
        frontend_only,
        ..AssembledPart::default()
    }
}

fn content(names: &[(&str, &str)]) -> Vec<ContentModule> {
    names.iter().map(|(name, loading)| ContentModule::new(name, loading)).collect()
}

fn entry_modules(plugin: &PluginLayout) -> Vec<&str> {
    plugin
        .entries
        .iter()
        .filter(|entry| entry.kind == "module")
        .map(|entry| entry.name.as_str())
        .collect()
}

fn assemble_one(part: Part, content: Vec<ContentModule>) -> Layout {
    assemble(
        &[AssembledPart {
            part,
            content,
            ..AssembledPart::default()
        }],
        &test_facts(),
    )
    .unwrap()
    .layout
}

/// The jars of `intellij.dev` as `dev_plugin` states them: its own jars in plan order, then the reused content module
/// jars in label order. The expected order is the header that the Kotlin fragment writes for the plugin.
#[test]
fn reused_jars_follow_content_order() {
    let names = [
        "intellij.platform.statistics.devkit",
        "intellij.platform.statistics.devkit.backend",
        "intellij.platform.statistics.devkit.frontend",
        "intellij.platform.ide.ui.inspector",
        "intellij.dev.psiViewer",
        "intellij.dev.codeInsight",
        "intellij.dev.leakDetection",
        "intellij.dev.pluginLoading",
        "intellij.java.dev",
        "intellij.groovy.dev",
        "intellij.kotlin.dev",
        "intellij.php.dev",
        "intellij.dev.core",
    ];
    let reused = |module: &str| reused_jar(&format!("lib/modules/{module}.jar"), modules(&[module]));
    let part = plugin_part(
        "intellij.dev",
        "plugins/dev",
        vec![
            jar(
                "lib/dev.jar",
                modules(&[
                    "intellij.dev",
                    "intellij.dev.psiViewer",
                    "intellij.dev.codeInsight",
                    "intellij.java.dev",
                    "intellij.kotlin.dev",
                ]),
            ),
            jar("lib/modules/intellij.php.dev.jar", modules(&["intellij.php.dev"])),
            reused("intellij.platform.ide.ui.inspector"),
            reused("intellij.platform.statistics.devkit.backend"),
            reused("intellij.platform.statistics.devkit.frontend"),
            reused("intellij.platform.statistics.devkit"),
            reused("intellij.dev.core"),
            reused("intellij.dev.leakDetection"),
            reused("intellij.dev.pluginLoading"),
            reused("intellij.groovy.dev"),
        ],
    );
    let result = assemble_one(part, names.iter().map(|name| ContentModule::new(name, "")).collect());
    let expected = [
        "intellij.platform.statistics.devkit",
        "intellij.platform.statistics.devkit.backend",
        "intellij.platform.statistics.devkit.frontend",
        "intellij.platform.ide.ui.inspector",
        "intellij.dev.psiViewer",
        "intellij.dev.codeInsight",
        "intellij.java.dev",
        "intellij.kotlin.dev",
        "intellij.dev",
        "intellij.dev.leakDetection",
        "intellij.dev.pluginLoading",
        "intellij.groovy.dev",
        "intellij.php.dev",
        "intellij.dev.core",
    ];
    assert_eq!(entry_modules(&result.plugins[0]), expected);
    let first = &result.plugins[0].entries[0];
    assert_eq!(
        first.path.as_deref(),
        Some("plugins/dev/lib/modules/intellij.platform.statistics.devkit.jar")
    );
    assert_eq!(
        first.relative_output_file.as_deref(),
        Some("modules/intellij.platform.statistics.devkit.jar")
    );
}

/// A reused jar with a custom path is a jar of the layout pass, as for `intellij.java.plugin`. The part states it in
/// classpath order, and it keeps that place. A reused jar that the content pass places goes among the jars of that pass.
#[test]
fn reused_jar_with_custom_path_keeps_its_place() {
    let part = plugin_part(
        "p.main",
        "plugins/p",
        vec![
            jar("lib/modules/p.content.jar", modules(&["p.content"])),
            reused_jar("lib/modules/p.reused.jar", modules(&["p.reused"])),
            jar("lib/launcher.jar", modules(&["p.launcher"])),
            reused_jar("lib/p_rt.jar", modules(&["p.rt"])),
            reused_jar("lib/resources/p.annotations.jar", modules(&["p.annotations"])),
            jar("lib/p.jar", modules(&["p.main"])),
        ],
    );
    let content = vec![
        ContentModule::new("p.content", ""),
        ContentModule::new("p.reused", ""),
        ContentModule::new("p.annotations", "embedded"),
    ];
    let result = assemble_one(part, content);
    assert_eq!(
        entry_modules(&result.plugins[0]),
        ["p.content", "p.reused", "p.launcher", "p.rt", "p.annotations", "p.main"]
    );
    assert_eq!(result.plugins[0].entries[3].path.as_deref(), Some("plugins/p/lib/p_rt.jar"));
    assert_eq!(
        result.plugins[0].entries[4].relative_output_file.as_deref(),
        Some("resources/p.annotations.jar")
    );
}

/// A plugin part keeps the plan order of its own jars, library jars included. A reused jar goes among the jars of the
/// content pass, before the first jar of the layout pass. A library reports one entry for each of its files, with the
/// file name.
#[test]
fn plugin_jars_keep_plan_order() {
    let mut main_members = modules(&["p.main", "p.other"]);
    main_members.push(library("@lib//:a", &["external/lib+/a1.jar", "external/lib+/a2.jar"]));
    let part = plugin_part(
        "p.main",
        "plugins/p",
        vec![
            jar("lib/modules/p.content.jar", modules(&["p.content"])),
            jar("lib/p.jar", main_members),
            jar("lib/b.jar", vec![library("@lib//:p-main-b", &["external/lib+/b.jar"])]),
            jar("lib/zeta.jar", vec![library("@lib//libs/zeta:zeta", &[])]),
            jar("lib/alpha.jar", vec![library("@@lib+//:alpha", &["external/lib+/alpha.jar"])]),
            reused_jar("lib/modules/p.reused.jar", modules(&["p.reused"])),
        ],
    );
    let result = assemble_one(part, content(&[("p.content", ""), ("p.reused", "")]));
    let actual: Vec<String> = result.plugins[0]
        .entries
        .iter()
        .map(|entry| {
            format!(
                "{}:{}@{}{}",
                entry.kind,
                entry.name,
                entry.relative_output_file.as_deref().unwrap(),
                entry.library_file.as_deref().map_or_else(String::new, |file| format!("!{file}"))
            )
        })
        .collect();
    // Each library entry names its file. A library without a file has one entry without it.
    let expected = [
        "module:p.content@modules/p.content.jar",
        "module:p.reused@modules/p.reused.jar",
        "module:p.main@p.jar",
        "module:p.other@p.jar",
        "projectLibrary:lib.a@p.jar!a1.jar",
        "projectLibrary:lib.a@p.jar!a2.jar",
        "moduleLibrary:p.main@b.jar!b.jar",
        "projectLibrary:lib.libs.zeta.zeta@zeta.jar",
        "projectLibrary:lib.alpha@alpha.jar!alpha.jar",
    ];
    assert_eq!(actual, expected);
}

/// The platform states its jars in the order of its layout. A frontend-only plugin is not in the distribution, so its
/// entries state no path.
#[test]
fn layout_order_and_frontend_only_plugins() {
    let platform = layout_part(
        "intellij.idea.customization",
        vec![
            jar("lib/util.jar", modules(&["intellij.platform.util", "intellij.platform.util.base"])),
            jar(
                "lib/app.jar",
                modules(&["intellij.platform.ide.impl", "intellij.idea.customization"]),
            ),
        ],
    );
    let frontend = layout_part(
        "intellij.frontend.split.customization",
        vec![jar("lib/frontend.jar", modules(&["intellij.frontend.split.customization"]))],
    );
    let parts = [in_part_order(platform.clone(), false), in_part_order(frontend, true)];
    let result = assemble(&parts, &test_facts()).unwrap().layout;
    assert_eq!(
        entry_modules(&result.plugins[0]),
        [
            "intellij.platform.util",
            "intellij.platform.util.base",
            "intellij.platform.ide.impl",
            "intellij.idea.customization"
        ]
    );
    assert_eq!(result.plugins[0].entries[2].path.as_deref(), Some("lib/app.jar"));
    let frontend_plugin = &result.plugins[1];
    assert!(frontend_plugin.additional_frontend_only_plugin);
    assert_eq!(frontend_plugin.entries[0].path, None);
    assert_eq!(frontend_plugin.entries[0].relative_output_file.as_deref(), Some("frontend.jar"));

    let duplicate = [in_part_order(platform.clone(), false), in_part_order(platform, false)];
    let Err(error) = assemble(&duplicate, &test_facts()) else {
        panic!("a duplicate plugin was accepted");
    };
    assert!(error.to_string().contains("two parts"), "a duplicate plugin was accepted: {error}");
}

#[test]
fn library_resolution() {
    let facts = test_facts();
    let libraries = Libraries::new(&facts).unwrap();
    let cases: [(Member, &[&str], &str); 6] = [
        (library("@lib//:a", &[]), &[], "@lib//:a"),
        (library("@@lib+//:a", &[]), &[], "@lib//:a"),
        (library("@lib//:a/a2.jar", &["external/lib+/a2.jar"]), &["p.main"], "@lib//:a"),
        (
            library("@lib//:shared.jar", &["external/lib+/shared.jar"]),
            &["p.other"],
            "@lib//:p-other-shared",
        ),
        // No module of the part depends on a container of the jar, so the label is a library of its own.
        (
            library("@lib//:a/a2.jar", &["external/lib+/a2.jar"]),
            &["p.unrelated"],
            "@lib//:a/a2.jar",
        ),
        (
            library("//unknown:label", &["external/lib+/other.jar"]),
            &["p.main"],
            "//unknown:label",
        ),
    ];
    for (member, part_modules, expected) in cases {
        match libraries.resolve(&member, part_modules) {
            Ok(label) => assert_eq!(label, expected, "{member:?}"),
            Err(error) => panic!("resolve({member:?}) failed: {error:#}"),
        }
    }
    let error = libraries.resolve(&library("@lib//libs/zeta", &[]), &[]).unwrap_err();
    assert!(format!("{error:#}").contains("does not name its target"), "{error:#}");

    let mut ambiguous = test_facts();
    ambiguous
        .modules
        .get_mut("p.main")
        .unwrap()
        .dependencies
        .push(serde_json::from_str(r#"{"library": "@@lib+//:shared1"}"#).unwrap());
    let libraries = Libraries::new(&ambiguous).unwrap();
    let error = libraries
        .resolve(&library("@lib//:shared.jar", &["external/lib+/shared.jar"]), &["p.main", "p.other"])
        .unwrap_err();
    assert_eq!(
        error.to_string(),
        "the jar @lib//:shared.jar belongs to 3 libraries, and 2 of them are dependencies of the modules of its part"
    );
}

#[test]
fn library_ids_come_from_labels() {
    for (label, expected) in [
        ("@@lib+//:kotlin-stdlib", "lib.kotlin-stdlib"),
        ("@@//plugins/webp/lib:webp-libwebp", "_main.plugins.webp.lib.webp-libwebp"),
        ("@@community+//platform/x:y", "community.platform.x.y"),
        (
            "@ultimate_lib//:org.apache.maven/maven-model-3.9.11.jar",
            "ultimate_lib.org.apache.maven.maven-model-3.9.11.jar",
        ),
    ] {
        assert_eq!(library_id(label).unwrap(), expected, "{label}");
    }
}

/// A library folds into its only dependent when the layout places it with that module: in a jar of the module, or in a
/// library-only jar in `lib/` itself or beside a jar of the module.
#[test]
fn libraries_fold_into_their_only_dependent() {
    let part = plugin_part(
        "p.main",
        "plugins/p",
        vec![
            jar("lib/p.jar", modules(&["p.main"])),
            jar("lib/b.jar", vec![]),
            jar("lib/modules/p.other.jar", modules(&["p.other"])),
            jar("lib/modules/shared.jar", vec![]),
            jar("lib/jps/a.jar", vec![]),
            jar("lib/x.jar", modules(&["p.x"])),
        ],
    );
    let placed = |destination: &'static str, label: &'static str| PlacedLibrary {
        part: &part,
        destination,
        label,
    };
    let dependents = BTreeMap::from([
        ("@lib//:in-jar".to_owned(), BTreeSet::from(["p.main".to_owned()])),
        ("@lib//:in-lib".to_owned(), BTreeSet::from(["p.other".to_owned()])),
        ("@lib//:beside".to_owned(), BTreeSet::from(["p.other".to_owned()])),
        ("@lib//:subdirectory".to_owned(), BTreeSet::from(["p.main".to_owned()])),
        ("@lib//:other-jar".to_owned(), BTreeSet::from(["p.main".to_owned()])),
        ("@lib//:two".to_owned(), BTreeSet::from(["p.main".to_owned(), "p.other".to_owned()])),
    ]);
    let owners = fold_owners(
        &[
            placed("lib/p.jar", "@lib//:in-jar"),
            placed("lib/b.jar", "@lib//:in-lib"),
            placed("lib/modules/shared.jar", "@lib//:beside"),
            placed("lib/jps/a.jar", "@lib//:subdirectory"),
            placed("lib/x.jar", "@lib//:other-jar"),
            placed("lib/p.jar", "@lib//:two"),
        ],
        &dependents,
    );
    assert_eq!(
        owners,
        BTreeMap::from([
            ("@lib//:in-jar".to_owned(), "p.main".to_owned()),
            ("@lib//:in-lib".to_owned(), "p.other".to_owned()),
            ("@lib//:beside".to_owned(), "p.other".to_owned()),
        ])
    );
}

#[test]
fn apparent_label_spells_the_bazel_targets_form() {
    for (input, expected) in [
        ("@@lib+//:x", "@lib//:x"),
        ("@@community+//platform/x:y", "@community//platform/x:y"),
        ("@@//build:x", "//build:x"),
        ("@lib//:x", "@lib//:x"),
        ("//plugins/p:p", "//plugins/p:p"),
    ] {
        assert_eq!(apparent_label(input).unwrap(), expected, "{input}");
    }
    for (input, message) in [
        ("//plugins/p", "the label //plugins/p does not name its target after a ':'"),
        (
            "@@lib+//libs/zeta",
            "the label @@lib+//libs/zeta does not name its target after a ':'",
        ),
        ("no-separator", "the label no-separator does not name its target after a ':'"),
        ("@@lib+", "the label @@lib+ has no package"),
        (
            "@@rules_jvm_external++maven+x//:y",
            "the label @@rules_jvm_external++maven+x//:y is not in the repository of a Bazel module",
        ),
        ("@@lib//:x", "the label @@lib//:x is not in the repository of a Bazel module"),
    ] {
        assert_eq!(apparent_label(input).unwrap_err().to_string(), message, "{input}");
    }
}

fn run_tool(args: &[String]) -> Run {
    testkit::run_tool(run, args)
}

/// The layout file keeps the field order and the formatting of the Kotlin serialization, with a final newline.
#[test]
fn assemble_command() {
    let files = Files::new();
    let descriptor = files.write(
        "plugin.xml",
        r#"<idea-plugin><content><module name="p.content"/></content></idea-plugin>"#,
    );
    let part = files.write(
        "part.json",
        &format!(
            r#"{{"descriptorModule":"p.main","directory":"plugins/p","order":"plugin","descriptor":{descriptor:?},"jars":[{{"destination":"lib/p.jar","members":[{{"module":"p.main"}}]}},{{"destination":"lib/modules/p.content.jar","members":[{{"module":"p.content"}}],"reused":true}}]}}"#
        ),
    );
    let platform = files.write(
        "platform.json",
        r#"{"descriptorModule":"intellij.idea.customization","directory":"","order":"layout","jars":[{"destination":"lib/util.jar","members":[{"module":"intellij.platform.util"}]},{"destination":"lib/app.jar","members":[{"module":"intellij.idea.customization"},{"library":"@@lib+//:alpha","jars":["external/lib+/alpha.jar"]}]}]}"#,
    );
    let facts = files.write("facts.json", TEST_FACTS);
    let output = files.path("layout.json").display().to_string();
    let result = run_tool(&[
        format!("--part={platform}"),
        format!("--part={part}"),
        format!("--facts={facts}"),
        format!("--output={output}"),
        format!("--selected-facts={}", files.path("selected.json").display()),
    ]);
    assert_eq!((result.code, result.errors.as_str()), (0, ""), "a run that succeeds writes nothing");
    let expected = r#"{
  "plugins": [
    {
      "descriptorModule": "intellij.idea.customization",
      "additionalFrontendOnlyPlugin": false,
      "entries": [
        {
          "kind": "module",
          "name": "intellij.platform.util",
          "path": "lib/util.jar",
          "relativeOutputFile": "util.jar"
        },
        {
          "kind": "module",
          "name": "intellij.idea.customization",
          "path": "lib/app.jar",
          "relativeOutputFile": "app.jar"
        },
        {
          "kind": "projectLibrary",
          "name": "lib.alpha",
          "path": "lib/app.jar",
          "relativeOutputFile": "app.jar",
          "libraryFile": "alpha.jar",
          "label": "@lib//:alpha"
        }
      ]
    },
    {
      "descriptorModule": "p.main",
      "additionalFrontendOnlyPlugin": false,
      "entries": [
        {
          "kind": "module",
          "name": "p.content",
          "path": "plugins/p/lib/modules/p.content.jar",
          "relativeOutputFile": "modules/p.content.jar"
        },
        {
          "kind": "module",
          "name": "p.main",
          "path": "plugins/p/lib/p.jar",
          "relativeOutputFile": "p.jar"
        }
      ]
    }
  ]
}
"#;
    assert_eq!(std::fs::read_to_string(&output).unwrap(), expected);
}

/// The assembly writes the facts of the modules and the library runtime modules of the layout. `alpha` has one
/// dependent in the layout, and the layout places it in the jar of that module, so it folds into it.
#[test]
fn assemble_command_selects_the_module_facts() {
    let files = Files::new();
    let platform = files.write(
        "platform.json",
        r#"{"descriptorModule":"intellij.idea.customization","directory":"","order":"layout","jars":[{"destination":"lib/app.jar","members":[{"module":"intellij.idea.customization"},{"library":"@@lib+//:alpha","jars":["external/lib+/alpha.jar"]}]}]}"#,
    );
    let facts = files.write("facts.json", TEST_FACTS);
    let output = files.path("layout.json").display().to_string();
    let selected = files.path("selected.json").display().to_string();
    let args = [
        format!("--part={platform}"),
        format!("--facts={facts}"),
        format!("--output={output}"),
        format!("--selected-facts={selected}"),
    ];
    let result = run_tool(&args);
    assert_eq!(result.code, 0, "{}", result.errors);
    let expected = r#"{
  "modules": {
    "intellij.idea.customization": {
      "dependencies": [
        {
          "module": "b",
          "contentModule": true
        }
      ]
    }
  },
  "projectLibraries": []
}
"#;
    assert_eq!(std::fs::read_to_string(&selected).unwrap(), expected);

    let result = run_tool(&args[..3]);
    assert_eq!(result.code, 1);
    assert_eq!(result.errors, "ERROR: --selected-facts is required\n");
}

#[test]
fn invalid_input() {
    let files = Files::new();
    let facts = files.write("facts.json", TEST_FACTS);
    let selected = format!("--selected-facts={}", files.path("selected.json").display());
    for (part, message) in [
        (
            r#"{"version":1,"descriptorModule":"p","directory":"","order":"layout","jars":[]}"#,
            "unknown field `version`",
        ),
        (
            r#"{"descriptorModule":"p","order":"layout","jars":[]}"#,
            "missing field `directory`",
        ),
        (
            r#"{"descriptorModule":"p","directory":"plugins/p","order":"plugin","jars":[]}"#,
            "names no descriptor",
        ),
        (
            r#"{"descriptorModule":"p","directory":"","order":"layout","jars":[{"destination":"p.jar","members":[{"module":"p"}]}]}"#,
            "not a jar under lib/",
        ),
        (
            r#"{"descriptorModule":"p","directory":"","order":"layout","jars":[{"destination":"lib/p.jar","members":[]}]}"#,
            "merges nothing",
        ),
        (
            r#"{"descriptorModule":"p","directory":"","order":"layout","jars":[{"destination":"lib/p.jar","members":[{"module":"p","library":"@lib//:a"}]}]}"#,
            "one module or one library",
        ),
        (
            r#"{"descriptorModule":"p","directory":"","order":"layout","extra":true,"jars":[]}"#,
            "unknown field",
        ),
        (
            r#"{"descriptorModule":"p","directory":"","order":"sorted","jars":[]}"#,
            r#"has the order "sorted", but "plugin" or "layout" is expected"#,
        ),
    ] {
        let part_file = files.write("part.json", part);
        let args = [
            format!("--part={part_file}"),
            format!("--facts={facts}"),
            format!("--output={}", files.path("layout.json").display()),
            selected.clone(),
        ];
        let result = run_tool(&args);
        assert!(
            result.code != 0 && result.errors.contains(message),
            "part {part}: exit {}, stderr {:?}, expected {message:?}",
            result.code,
            result.errors
        );
        assert!(result.errors.starts_with(&format!("ERROR: {part_file}: ")), "{}", result.errors);
    }
    for (args, message) in [
        (
            vec![format!("--facts={facts}"), "--output=out.json".to_owned(), selected.clone()],
            "ERROR: --part is required\n",
        ),
        (
            vec!["--part=a.json".to_owned(), "--output=out.json".to_owned()],
            "ERROR: --selected-facts is required\n",
        ),
        (
            vec![
                "--part=a.json".to_owned(),
                "--output=out.json".to_owned(),
                "--output=out.json".to_owned(),
                selected.clone(),
            ],
            "ERROR: --output must be specified at most once\n",
        ),
        (
            vec![
                format!("--facts={facts}"),
                "--output=out.json".to_owned(),
                selected.clone(),
                "--unknown=x".to_owned(),
            ],
            "ERROR: unknown option: --unknown\n",
        ),
        (
            vec![
                format!("--facts={facts}"),
                "--output=out.json".to_owned(),
                selected,
                "part.json".to_owned(),
            ],
            "ERROR: expected an option in the form --key=value, but got \"part.json\"\n",
        ),
        (vec!["--part=".to_owned()], "ERROR: --part must not be empty\n"),
        (vec!["--part".to_owned()], "ERROR: --part takes a value, as in --part=<value>\n"),
    ] {
        let result = run_tool(&args);
        assert_eq!((result.code, result.errors.as_str()), (1, message), "{args:?}");
    }
}

/// The content pass does not place a content module at a custom path, so its jar starts the layout pass. A reused jar
/// goes before it. An embedded content module is placed at `lib/<module>.jar`, and a frontend member at
/// `lib/<main>-frontend.jar`.
#[test]
fn custom_path_content_modules() {
    let part = plugin_part(
        "p.main",
        "plugins/p",
        vec![
            reused_jar("lib/modules/p.late.jar", modules(&["p.late"])),
            jar("lib/p.embedded.jar", modules(&["p.embedded"])),
            jar("lib/p-frontend.jar", modules(&["p.frontend"])),
            jar("lib/p.jar", modules(&["p.main", "p.shared"])),
            jar("lib/custom.jar", modules(&["p.custom"])),
        ],
    );
    let all = content(&[
        ("p.custom", ""),
        ("p.embedded", "embedded"),
        ("p.frontend", ""),
        ("p.shared", ""),
        ("p.late", ""),
    ]);
    let result = assemble_one(part, all);
    assert_eq!(
        entry_modules(&result.plugins[0]),
        ["p.embedded", "p.frontend", "p.shared", "p.main", "p.late", "p.custom"]
    );
}

/// A jar of project libraries starts the layout pass, so a reused jar goes before it. The generator makes each project
/// library a module of the plugin header, so this order is in the bytes of the repository. A jar of module libraries
/// does not end the content pass: the embedded content module after it keeps its place before the reused jar.
#[test]
fn project_library_jar_starts_the_layout_pass() {
    let part = plugin_part(
        "p.main",
        "plugins/p",
        vec![
            jar("lib/modules/p.content.jar", modules(&["p.content"])),
            jar("lib/b.jar", vec![library("@lib//:p-main-b", &[])]),
            jar("lib/p.embedded.jar", modules(&["p.embedded"])),
            jar("lib/alpha.jar", vec![library("@lib//:alpha", &[])]),
            reused_jar("lib/modules/p.reused.jar", modules(&["p.reused"])),
        ],
    );
    let result = assemble_one(part, content(&[("p.content", ""), ("p.embedded", "embedded"), ("p.reused", "")]));
    let actual: Vec<String> = result.plugins[0]
        .entries
        .iter()
        .map(|entry| format!("{}:{}", entry.kind, entry.name))
        .collect();
    assert_eq!(
        actual,
        [
            "module:p.content",
            "moduleLibrary:p.main",
            "module:p.embedded",
            "module:p.reused",
            "projectLibrary:lib.alpha"
        ]
    );
}

/// A layout part keeps its part order: the platform part states its jars in the platform jar order. Inside a jar, the
/// modules keep their merge order.
#[test]
fn layout_part_keeps_its_part_order() {
    let part = layout_part(
        "intellij.idea.customization",
        vec![
            jar("lib/nio-fs.jar", modules(&["intellij.platform.core.nio.fs"])),
            jar("lib/util.jar", modules(&["intellij.platform.util.base", "intellij.platform.util"])),
            jar("lib/ext/platform-main.jar", modules(&["intellij.platform.main"])),
        ],
    );
    let result = assemble(&[in_part_order(part, false)], &test_facts()).unwrap().layout;
    assert_eq!(
        entry_modules(&result.plugins[0]),
        [
            "intellij.platform.core.nio.fs",
            "intellij.platform.util.base",
            "intellij.platform.util",
            "intellij.platform.main"
        ]
    );
    assert_eq!(result.plugins[0].entries[3].path.as_deref(), Some("lib/ext/platform-main.jar"));
}

fn plan_part_args(files: &Files, plan: &str, independent: &str, descriptor: &str, output: &str) -> Vec<String> {
    vec![
        "plan-part".to_owned(),
        format!("--plan={}", files.write("plan.json", plan)),
        format!("--catalogue={}", files.write("catalogue.json", TEST_CATALOGUE)),
        format!("--independent-libraries={}", files.write("independent.json", independent)),
        "--descriptor-module=p.main".to_owned(),
        "--plugin-directory=plugins/p".to_owned(),
        format!("--descriptor={descriptor}"),
        format!("--output={output}"),
    ]
}

#[test]
fn plan_part() {
    let files = Files::new();
    let output = files.path("part.json").display().to_string();
    let args = plan_part_args(
        &files,
        TEST_PLAN,
        r#"{"libraries": [{"library": "@@lib+//:natives", "jars": ["external/lib+/natives.jar"]}]}"#,
        "bazel-out/bin/p/plugin.classpath.xml",
        &output,
    );
    let result = run_tool(&args);
    assert_eq!((result.code, result.errors.as_str()), (0, ""), "a run that succeeds writes nothing");
    let data = std::fs::read_to_string(&output).unwrap();
    let actual: Part = serde_json::from_str(&data).unwrap();
    assert_eq!((actual.descriptor_module.as_str(), actual.jars.len()), ("p.main", 4));
    let mut natives = modules(&["p.natives"]);
    natives.push(library("@lib//:natives", &["external/lib+/natives.jar"]));
    let mut main = modules(&["p.main", "p.other"]);
    main.push(library("@lib//:a", &["external/lib+/a1.jar", "external/lib+/a2.jar"]));
    let expected = Part {
        descriptor_module: "p.main".to_owned(),
        directory: "plugins/p".to_owned(),
        order: PLUGIN_ORDER.to_owned(),
        descriptor: "bazel-out/bin/p/plugin.classpath.xml".to_owned(),
        jars: vec![
            jar("lib/modules/p.content.jar", modules(&["p.content"])),
            jar("lib/modules/p.natives.jar", natives),
            jar("lib/p.jar", main),
            jar("lib/a2.jar", vec![library("@lib//:a/a2.jar", &["external/lib+/a2.jar"])]),
        ],
    };
    assert_eq!(actual, expected);
    assert!(data.ends_with("}\n"), "the part does not end with a newline: {data:?}");
    // The compact JSON form, in the field order of the part.
    assert!(
        data.starts_with(r#"{"descriptorModule":"p.main","directory":"plugins/p","order":"plugin","descriptor":"bazel-out/bin/p/plugin.classpath.xml","jars":[{"destination":"lib/modules/p.content.jar","members":[{"module":"p.content"}]}"#),
        "{data}"
    );
}

/// `--refused-module` names the content modules that the product mode of the chain refuses. The part leaves out the
/// jars that the packer omits for them: a jar whose every module is refused. A jar that merges a refused module with a
/// kept one stays, and a refused module that no jar merges fails.
#[test]
fn plan_part_leaves_out_the_jars_of_refused_modules() {
    let independent = r#"{"libraries": [{"library": "@lib//:natives", "jars": ["external/lib+/natives.jar"]}]}"#;
    let files = Files::new();
    let output = files.path("part.json").display().to_string();
    let mut args = plan_part_args(&files, TEST_PLAN, independent, "plugin.xml", &output);
    args.push("--refused-module=p.content".to_owned());
    args.push("--refused-module=p.other".to_owned());
    let result = run_tool(&args);
    assert_eq!((result.code, result.errors.as_str()), (0, ""), "a run that succeeds writes nothing");
    let actual: Part = serde_json::from_str(&std::fs::read_to_string(&output).unwrap()).unwrap();
    assert_eq!((actual.descriptor_module.as_str(), actual.jars.len()), ("p.main", 3));
    assert_eq!(
        actual.jars.iter().map(|jar| jar.destination.as_str()).collect::<Vec<_>>(),
        ["lib/modules/p.natives.jar", "lib/p.jar", "lib/a2.jar"]
    );
    let files = Files::new();
    let output = files.path("part.json").display().to_string();
    let mut args = plan_part_args(&files, TEST_PLAN, independent, "plugin.xml", &output);
    args.push("--refused-module=p.unknown".to_owned());
    let result = run_tool(&args);
    assert!(
        result.code != 0 && result.errors.contains(r#"refused module "p.unknown" matches no asset of the plan"#),
        "exit {}, stderr {:?}",
        result.code,
        result.errors
    );
}

/// The native tree of the reused natives jar is not a jar, so the part is the same with and without the tree.
#[test]
fn plan_part_skips_the_native_tree() {
    let independent = r#"{"libraries": [{"library": "@lib//:natives", "jars": ["external/lib+/natives.jar"]}]}"#;
    let native_tree = r#"{"destination": "lib/native", "inputs": ["native-tree:p.natives"], "kind": "tree", "classPath": false"#;
    let part = |plan: &str| {
        let files = Files::new();
        let output = files.path("part.json").display().to_string();
        let result = run_tool(&plan_part_args(&files, plan, independent, "plugin.xml", &output));
        assert_eq!(result.code, 0, "{}", result.errors);
        std::fs::read_to_string(&output).unwrap()
    };
    let expected = part(TEST_PLAN);
    let tree_anchor = r#"    {"destination": "js","#;
    let with_tree = TEST_PLAN.replacen(tree_anchor, &format!("    {native_tree}}},\n{tree_anchor}"), 1);
    assert_ne!(with_tree, TEST_PLAN);
    assert_eq!(part(&with_tree), expected, "a native tree");
}

#[test]
fn plan_part_refusals() {
    let independent = r#"{"libraries": [{"library": "@lib//:natives", "jars": ["external/lib+/natives.jar"]}]}"#;
    for (plan, message) in [
        (
            TEST_PLAN.replacen(r#""@lib//:a", "kind": "library""#, r#""@lib//:unknown", "kind": "library""#, 1),
            "neither the catalogue nor a reused jar",
        ),
        (
            TEST_PLAN.replacen(
                r#""@lib//:a/a2.jar", "kind": "archive""#,
                r#""@lib//:a/unknown.jar", "kind": "archive""#,
                1,
            ),
            "which the catalogue does not list",
        ),
        (
            TEST_PLAN.replacen(
                r#""@lib//:a/a2.jar", "kind": "archive""#,
                r#""@lib//:a/a2.jar", "kind": "unknown""#,
                1,
            ),
            // The plan file reader refuses the kind before the derivation reads it.
            r#"jar source "@lib//:a/a2.jar" has the kind "unknown""#,
        ),
        (
            TEST_PLAN.replacen(
                r#""layout-assets:0:output", "kind": "prepared""#,
                r#""other:0:output", "kind": "prepared""#,
                1,
            ),
            "which no layout-assets operation writes",
        ),
        (
            TEST_PLAN.replacen(
                r#"{"destination": "lib/p.jar","#,
                r#"{"scope": "distribution", "destination": "lib/p.jar","#,
                1,
            ),
            // The plan file reader refuses the retired scope as an unknown key.
            "unknown field `scope`",
        ),
        (
            TEST_PLAN.replacen(r#"{"destination": "lib/p.jar","#, r#"{"destination": "p.jar","#, 1),
            "not under lib/",
        ),
        (
            TEST_PLAN.replacen(
                r#"{"destination": "lib/p.jar","#,
                r#"{"kind": "tree", "destination": "lib/p.jar","#,
                1,
            ),
            "lib/p.jar has a jar recipe, but it is a tree asset, not a file",
        ),
        (
            TEST_PLAN.replacen(r#"{"destination": "lib/p.jar","#, r#"{"destination": "lib/p.zip","#, 1),
            "lib/p.zip has a jar recipe, but its name does not end in .jar",
        ),
    ] {
        let files = Files::new();
        let output = files.path("part.json").display().to_string();
        let result = run_tool(&plan_part_args(&files, &plan, independent, "plugin.xml", &output));
        assert!(
            result.code != 0 && result.errors.contains(message),
            "exit {}, stderr {:?}, expected {message:?}",
            result.code,
            result.errors
        );
    }
    let result = run_tool(&["plan-part".to_owned(), "--plan=plan.json".to_owned()]);
    assert_eq!((result.code, result.errors.as_str()), (1, "ERROR: --catalogue is required\n"));
}
