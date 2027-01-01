//! Tests of the resolution of a class name or a module through accio to a test target and a filter.

use super::*;
use pretty_assertions::assert_eq;

/// One class name costs one `symbol` call and one `modules` call for the files of its hits.
fn jps_test(build_file: &str, name: &str) -> TestRule {
    TestRule {
        kind: "jps_test".to_owned(),
        name: name.to_owned(),
        build_file: build_file.to_owned(),
    }
}

#[test]
fn a_unique_simple_name_resolves_to_label_plus_fqn() {
    let fake = fake_sample_tree();
    assert_eq!(
        resolve_in(&fake, "AgentThreadIdentityTest"),
        Ok(Resolution {
            labels: vec!["//plugins/sample/shared/core:ai-agent-core-tests_test".to_owned()],
            filter: Some("com.intellij.sample.shared.core.AgentThreadIdentityTest".to_owned()),
            rule: Some(jps_test("plugins/sample/shared/core/BUILD.bazel", "ai-agent-core-tests_test")),
            ..Resolution::default()
        })
    );
    assert_eq!(
        fake.accio_calls(),
        [
            symbol_call("AgentThreadIdentityTest"),
            "modules --paths plugins/sample/shared/core/testSrc/AgentThreadIdentityTest.kt".to_owned(),
        ]
    );
}

#[test]
fn a_method_is_appended_to_the_resolved_fqn() {
    let resolution = resolve_tree("AgentThreadIdentityTest#buildsAndParsesValidIdentity").expect("resolves");
    assert_eq!(
        resolution.filter.as_deref(),
        Some("com.intellij.sample.shared.core.AgentThreadIdentityTest#buildsAndParsesValidIdentity")
    );
}

#[test]
fn an_ambiguous_simple_name_names_every_candidate() {
    let failure = refusal(resolve_tree("AgentPromptChangesTreeContextContributorTest"));
    assert_eq!(failure.exit, exit::USAGE);
    for expected in [
        "2 classes named",
        "com.intellij.sample.backend.vcs.context",
        "//plugins/sample/backend/vcs:sample-backend-vcs-tests_test",
        "com.intellij.sample.frontend.prompt.vcs.context",
        "//plugins/sample/frontend/prompt/vcs:sample-frontend-prompt-vcs-tests_test",
    ] {
        assert!(failure.message.contains(expected), "no {expected:?} in:\n{}", failure.message);
    }
}

/// The FQN is the query of accio, so it names one class.
#[test]
fn the_fully_qualified_form_disambiguates_a_colliding_name() {
    let fake = fake_sample_tree();
    let fqn = "com.intellij.sample.frontend.prompt.vcs.context.AgentPromptChangesTreeContextContributorTest";
    let resolution = resolve_in(&fake, fqn).expect("resolves");
    assert_eq!(
        resolution.labels,
        ["//plugins/sample/frontend/prompt/vcs:sample-frontend-prompt-vcs-tests_test"]
    );
    assert_eq!(fake.accio_calls()[0], symbol_call(fqn));
}

/// A name without a class passes on the note of accio, which holds its `did you mean` text.
#[test]
fn an_unknown_name_passes_on_the_note_of_accio() {
    let fake = fake_sample_tree();
    fake.answer_accio(
        &symbol_call("AgentThreadCliTst"),
        Ok(r#"[{"complete": true, "hits": [], "match": "none", "note": "did you mean AgentThreadCliTest"}]"#.to_owned()),
    );
    let failure = refusal(resolve_in(&fake, "AgentThreadCliTst"));
    assert_eq!(
        (failure.exit, failure.message.as_str()),
        (
            exit::USAGE,
            "No test class named AgentThreadCliTst\n  accio: did you mean AgentThreadCliTest"
        )
    );
}

/// A name with more classes than the limit is refused, never cut to the first ones.
#[test]
fn a_name_that_accio_cuts_is_refused_as_too_many_classes() {
    let fake = fake_sample_tree();
    fake.state().accio.incomplete.insert("AgentThreadCliTest".to_owned());
    let failure = refusal(resolve_in(&fake, "AgentThreadCliTest"));
    assert_eq!(
        (failure.exit, failure.message.as_str()),
        (
            exit::USAGE,
            "accio finds 201 classes named AgentThreadCliTest, more than the limit 200; pass the fully-qualified name"
        )
    );
}

/// A lead of accio is not complete, but the limit did not cut it, so its hits are every class of the name. One class
/// resolves, and a lead without a class passes on the note of accio.
#[test]
fn a_lead_of_accio_resolves_like_a_complete_answer() {
    let fake = fake_sample_tree();
    fake.state().accio.leads.insert("AgentThreadIdentityTest".to_owned());
    assert_eq!(
        resolve_in(&fake, "AgentThreadIdentityTest").map(|resolution| resolution.filter),
        Ok(Some("com.intellij.sample.shared.core.AgentThreadIdentityTest".to_owned()))
    );

    fake.state().accio.leads.insert("AgentThreadMissingTest".to_owned());
    let failure = refusal(resolve_in(&fake, "AgentThreadMissingTest"));
    assert_eq!(
        (failure.exit, failure.message.as_str()),
        (
            exit::USAGE,
            "No test class named AgentThreadMissingTest\n  accio: `AgentThreadMissingTest` may be declared by a macro accio does not expand"
        )
    );
}

/// A class of a production root is no test class, and the refusal says where accio found it.
#[test]
fn a_class_outside_every_test_source_root_is_no_test_class() {
    let failure = refusal(resolve_tree("Api"));
    assert_eq!(
        failure.message,
        "No test class named Api\n  accio finds it only outside a test source root: plugins/sample/shared/api/src/Api.kt"
    );
}

/// A class in a module without a test target gets the refusal of `--module` with the class filled in.
#[test]
fn a_class_of_a_module_without_a_test_target_is_refused_with_the_tests_cmd_command() {
    let failure = refusal(resolve_tree("OrphanTest"));
    assert_eq!((failure.code.as_ref(), failure.exit), (MODULE_WITHOUT_TEST_TARGET, exit::USAGE));
    assert_eq!(
        failure.message,
        "module intellij.sample.notest.tests of com.intellij.sample.notest.OrphanTest has no test target in \
         plugins/sample/notest/BUILD.bazel. Run: ./tests.cmd --module intellij.sample.notest.tests --test \
         com.intellij.sample.notest.OrphanTest"
    );
}

/// A class outside every area runs only when the migrated list names its module, as `--module` does.
#[test]
fn a_class_of_a_module_outside_the_migrated_list_is_refused_with_the_tests_cmd_command() {
    let fake = fake_sample_tree();
    fake.put("community/MODULE.bazel", "");
    fake.put("community/build/bazel-migrated-test-modules.txt", "intellij.x.tests\n");
    fake.add_class("goland/tests/testSrc/GoTest.kt", "com.goide.GoTest");
    fake.add_module(tests_module_json(
        "goland/tests",
        "intellij.goland",
        "intellij.goland.tests",
        "go-tests_test",
    ));
    let failure = refusal(resolve_in(&fake, "GoTest"));
    assert_eq!((failure.code.as_ref(), failure.exit), (MODULE_NOT_MIGRATED, exit::USAGE));
    assert_eq!(
        failure.message,
        "the tests of module intellij.goland.tests do not run under Bazel yet \
         (community/build/bazel-migrated-test-modules.txt). Run: ./tests.cmd --module intellij.goland.tests --test \
         com.goide.GoTest. The label //goland/tests:go-tests_test still runs on its own: ./community/tools/bt.cmd \
         //goland/tests:go-tests_test --filter com.goide.GoTest"
    );
    fake.put("community/build/bazel-migrated-test-modules.txt", "intellij.goland.*\n");
    assert_eq!(
        resolve_in(&fake, "GoTest").map(|resolution| resolution.labels),
        Ok(vec!["//goland/tests:go-tests_test".to_owned()])
    );
}

/// `community/platform/util` holds three `.iml` files. The class belongs to the module whose test root holds its
/// file, here a module of `jps_more`, and its target is the one that runs that module.
#[test]
fn a_class_of_a_root_with_several_iml_files_resolves_to_the_target_of_its_module() {
    let root = "community/platform/util";
    let fake = fake_sample_tree();
    fake.put("community/MODULE.bazel", "");
    fake.put("community/build/bazel-migrated-test-modules.txt", "intellij.platform.util.tests\n");
    fake.add_class(
        "community/platform/util/testSrc/com/intellij/openapi/util/io/FileUtilLightTest.java",
        "com.intellij.openapi.util.io.FileUtilLightTest",
    );
    fake.add_module(module_entry_json(
        root,
        Some(&jps_json("intellij.platform.util", root, &[("src", false)], None)),
        &[
            &jps_json("intellij.platform.util.tests", root, &[("testSrc", true)], None),
            &jps_json("intellij.platform.util.ui", root, &[("ui/src", false)], None),
        ],
        Some(&[
            target_json(root, "jps_test", "util-tests_test", None, &[], &["util-tests_test_lib"]),
            target_json(root, "jvm_library", "util", Some("intellij.platform.util"), &[], &[]),
            target_json(
                root,
                "jvm_library",
                "util-tests_test_lib",
                Some("intellij.platform.util.tests"),
                &[],
                &[],
            ),
        ]),
    ));
    assert_eq!(
        resolve_in(&fake, "FileUtilLightTest"),
        Ok(Resolution {
            labels: vec!["@community//platform/util:util-tests_test".to_owned()],
            filter: Some("com.intellij.openapi.util.io.FileUtilLightTest".to_owned()),
            rule: Some(jps_test("community/platform/util/BUILD.bazel", "util-tests_test")),
            ..Resolution::default()
        })
    );
}

/// `platform/daemon/lambdaTests` has no test module: the main module owns the test root, and a `starter_test` runs
/// the `_test_lib` of the main module.
#[test]
fn a_class_of_a_main_module_with_a_test_root_resolves_to_its_starter_test() {
    let root = "plugins/sample/lambdaTests";
    let fake = fake_sample_tree();
    fake.add_class("plugins/sample/lambdaTests/tests/LambdaTest.kt", "com.intellij.lambda.LambdaTest");
    fake.add_module(module_entry_json(
        root,
        Some(&jps_json("intellij.sample.lambdaTests", root, &[("tests", true)], None)),
        &[],
        Some(&[
            target_json(
                root,
                "jvm_library",
                "lambdaTests_test_lib",
                Some("intellij.sample.lambdaTests"),
                &[],
                &[],
            ),
            target_json(root, "starter_test", "lambdaTests_test", None, &[], &["lambdaTests_test_lib"]),
        ]),
    ));
    assert_eq!(
        resolve_in(&fake, "LambdaTest").map(|resolution| resolution.labels),
        Ok(vec!["//plugins/sample/lambdaTests:lambdaTests_test".to_owned()])
    );
}

const PROMPT_UI: &str = "plugins/sample/frontend/prompt/ui";

/// The `BUILD.bazel` of [`PROMPT_UI`] once the slow cases of a module leave its main target: the main target excludes
/// the tag, a slow target includes it, and the budget target names one class.
const PROMPT_UI_BUILD: &str = r#"jps_test(
    name = "ui-tests_test",
    env = {"JB_TEST_JUNIT5_FILTERS": "exclude-tag=sample-slow"},
    runtime_deps = [":ui-tests_test_lib"],
)

jps_test(
    name = "ui-budget_test",
    env = {"JB_TEST_JUNIT5_FILTERS": "include-classname=com\\.intellij\\.sample\\.ui\\.BudgetTest"},
    runtime_deps = [":ui-tests_test_lib"],
)

jps_test(
    name = "ui-slow_test",
    env = {"JB_TEST_JUNIT5_FILTERS": "include-tag=sample-slow"},
    tags = ["sample-slow"],
    runtime_deps = [":ui-tests_test_lib"],
)
"#;

/// The fixture tree with the module root [`PROMPT_UI`], whose test targets are `targets`, each a name and whether it
/// pins `JB_TEST_JUNIT5_FILTERS`, and whose `BUILD.bazel` is `build_text`.
fn prompt_ui_tree(targets: &[(&str, bool)], build_text: &str) -> FakeRuntime {
    let root = PROMPT_UI;
    let tests = jps_json("intellij.sample.frontend.prompt.ui.tests", root, &[("testSrc", true)], None);
    let fake = fake_sample_tree();
    let mut rules: Vec<String> = targets
        .iter()
        .map(|(name, filtered)| {
            let env: &[&str] = if *filtered { &["JB_TEST_JUNIT5_FILTERS"] } else { &[] };
            target_json(root, "jps_test", name, None, env, &["ui-tests_test_lib"])
        })
        .collect();
    rules.push(target_json(
        root,
        "jvm_library",
        "ui-tests_test_lib",
        Some("intellij.sample.frontend.prompt.ui.tests"),
        &[],
        &[],
    ));
    fake.add_module(module_entry_json(
        root,
        Some(&jps_json(
            "intellij.sample.frontend.prompt.ui",
            root,
            &[("src", false)],
            Some(&tests),
        )),
        &[],
        Some(&rules),
    ));
    fake.put(&format!("{root}/BUILD.bazel"), build_text);
    fake
}

/// A target that pins `JB_TEST_JUNIT5_FILTERS` runs a named subset of the same `_test_lib`, so the unfiltered target
/// is the answer for every class of the module.
#[test]
fn the_unfiltered_target_wins_over_a_filtered_one_of_the_same_test_library() {
    let build_text = "jps_test(\n    name = \"ui-budget_test\",\n    env = {\"JB_TEST_JUNIT5_FILTERS\": \"include-classname=x\"},\n)\n";
    let fake = prompt_ui_tree(&[("ui-budget_test", true), ("ui-tests_test", false)], build_text);
    fake.add_class(
        "plugins/sample/frontend/prompt/ui/testSrc/BudgetTest.kt",
        "com.intellij.sample.ui.BudgetTest",
    );
    assert_eq!(
        resolve_in(&fake, "BudgetTest").map(|resolution| resolution.labels),
        Ok(vec!["//plugins/sample/frontend/prompt/ui:ui-tests_test".to_owned()])
    );
}

/// A class with `@Tag("sample-slow")` runs in the target that includes the tag, with or without a method. Every other
/// class of the module runs in the main target, which excludes the tag.
#[test]
fn a_class_with_the_slow_tag_runs_in_the_slow_target_of_its_module() {
    let fake = prompt_ui_tree(
        &[("ui-tests_test", true), ("ui-budget_test", true), ("ui-slow_test", true)],
        PROMPT_UI_BUILD,
    );
    fake.add_class_source(
        "plugins/sample/frontend/prompt/ui/testSrc/SweepTest.kt",
        "com.intellij.sample.ui.SweepTest",
        "package com.intellij.sample.ui\n\nimport org.junit.jupiter.api.Tag\n\n@Tag(\"sample-slow\")\nclass SweepTest {\n}\n",
    );
    fake.add_class_source(
        "plugins/sample/frontend/prompt/ui/testSrc/FastTest.kt",
        "com.intellij.sample.ui.FastTest",
        "package com.intellij.sample.ui\n\nclass FastTest {\n}\n",
    );
    for (raw, label) in [
        ("SweepTest", "ui-slow_test"),
        ("SweepTest#sweeps", "ui-slow_test"),
        ("com.intellij.sample.ui.SweepTest", "ui-slow_test"),
        ("FastTest", "ui-tests_test"),
    ] {
        assert_eq!(
            resolve_in(&fake, raw).map(|resolution| resolution.labels),
            Ok(vec![format!("//{PROMPT_UI}:{label}")]),
            "{raw}"
        );
    }
}

/// `--module` with the FQN of a tagged class picks the slow target too. Without a class the module runs its main
/// target, and accio is asked for no class.
#[test]
fn a_module_with_the_class_of_a_tag_runs_its_slow_target() {
    let fake = prompt_ui_tree(
        &[("ui-tests_test", true), ("ui-budget_test", true), ("ui-slow_test", true)],
        PROMPT_UI_BUILD,
    );
    fake.put("community/MODULE.bazel", "");
    fake.put(
        ".idea/modules.xml",
        &format!(r#"<module filepath="$PROJECT_DIR$/{PROMPT_UI}/intellij.sample.frontend.prompt.ui.tests.iml" />"#),
    );
    fake.add_class_source(
        "plugins/sample/frontend/prompt/ui/testSrc/SweepTest.kt",
        "com.intellij.sample.ui.SweepTest",
        "import org.junit.jupiter.api.Tag\n\n@Tag(\"sample-slow\")\nclass SweepTest\n",
    );
    let inputs = ResolutionInputs::new(&fake, areas());
    let module = "intellij.sample.frontend.prompt.ui.tests";
    let label = |class: Option<&str>| resolve_module(&fake, &inputs, module, class).map(|resolution| resolution.labels);
    assert_eq!(label(None), Ok(vec![format!("//{PROMPT_UI}:ui-tests_test")]));
    assert!(
        fake.accio_calls().iter().all(|call| !call.starts_with("symbol")),
        "{:?}",
        fake.accio_calls()
    );
    assert_eq!(
        label(Some("com.intellij.sample.ui.SweepTest")),
        Ok(vec![format!("//{PROMPT_UI}:ui-slow_test")])
    );
    assert_eq!(
        label(Some("com.intellij.sample.ui.Unknown")),
        Ok(vec![format!("//{PROMPT_UI}:ui-tests_test")])
    );
    assert_eq!(
        filter_class("com.intellij.sample.ui.SweepTest#sweeps"),
        Some("com.intellij.sample.ui.SweepTest")
    );
    assert_eq!(filter_class("com.intellij.sample.ui"), None);
    assert_eq!(filter_class("SweepTest#sweeps"), None);
}

/// The runner finds an `@Nested` class only through its outer class, so the filter of a nested class without a method
/// is its outer class, and a note says so. With a method, the filter keeps the `$` form, which the runner selects.
#[test]
fn a_nested_class_runs_through_its_outer_class() {
    let fake = fake_sample_tree();
    fake.add_class(
        "plugins/sample/shared/core/testSrc/AgentIdTest.kt",
        "com.intellij.sample.shared.core.AgentIdTest$Parsing",
    );
    let resolution = resolve_in(&fake, "Parsing").expect("resolves");
    assert_eq!(resolution.filter.as_deref(), Some("com.intellij.sample.shared.core.AgentIdTest"));
    assert_eq!(
        resolution.notes,
        [
            "com.intellij.sample.shared.core.AgentIdTest$Parsing is a nested class, so the filter is its outer class \
          com.intellij.sample.shared.core.AgentIdTest: the runner finds an @Nested class only through its outer class"
        ]
    );
    let method = resolve_in(&fake, "Parsing#readsTheId").expect("resolves");
    assert_eq!(
        method.filter.as_deref(),
        Some("com.intellij.sample.shared.core.AgentIdTest$Parsing#readsTheId")
    );
    assert_eq!(method.notes, Vec::<String>::new());
}

/// A secondary class of a file resolves by its own name: accio indexes declarations, not file names.
#[test]
fn a_class_whose_filename_differs_is_still_found() {
    let fake = fake_sample_tree();
    fake.add_class(
        "plugins/sample/shared/core/testSrc/Fixtures.kt",
        "com.intellij.sample.shared.core.SecondaryTest",
    );
    let resolution = resolve_in(&fake, "SecondaryTest").expect("resolves");
    assert_eq!(resolution.filter.as_deref(), Some("com.intellij.sample.shared.core.SecondaryTest"));
}

/// A failed call is exit 6 with the words of accio, and an accio without `fqn` is refused the same way.
#[test]
fn a_failed_accio_call_is_infrastructure() {
    let fake = fake_sample_tree();
    fake.answer_accio(
        &symbol_call("AgentThreadCliTest"),
        Err(accio_failed("accio exited with 1:\nno index")),
    );
    let failure = refusal(resolve_in(&fake, "AgentThreadCliTest"));
    assert_eq!((failure.code.as_ref(), failure.exit), (ACCIO_FAILED, exit::INFRA));

    let old = fake_sample_tree();
    old.answer_accio(
        &symbol_call("AgentThreadCliTest"),
        Ok(r#"[{"complete": true, "hits": [{"file": "a/A.kt", "line": 1, "kind": "class", "language": "kotlin", "name": "AgentThreadCliTest"}]}]"#.to_owned()),
    );
    let failure = refusal(resolve_in(&old, "AgentThreadCliTest"));
    assert_eq!((failure.code.as_ref(), failure.exit), (ACCIO_FAILED, exit::INFRA));
    assert!(failure.message.contains("names no fqn"), "{}", failure.message);
}

/// A class of the same name in another language is no candidate, and it needs no `fqn`: only a Kotlin or a Java hit
/// can be a JUnit class.
#[test]
fn a_class_of_another_language_is_no_candidate() {
    let fake = fake_sample_tree();
    fake.answer_accio(
        &symbol_call("AgentThreadCliTest"),
        Ok(r#"[{"complete": true, "hits": [
            {"file": "python/testData/agent_thread_cli_test.py", "line": 1, "kind": "class", "language": "python", "name": "AgentThreadCliTest"},
            {"file": "plugins/sample/shared/core/testSrc/AgentThreadCliTest.kt", "line": 3, "kind": "class", "language": "kotlin", "name": "AgentThreadCliTest", "fqn": "com.intellij.sample.shared.core.AgentThreadCliTest"}
        ]}]"#
            .to_owned()),
    );
    let resolution = resolve_in(&fake, "AgentThreadCliTest").unwrap_or_else(|failure| panic!("{failure}"));
    assert_eq!(
        resolution.filter.as_deref(),
        Some("com.intellij.sample.shared.core.AgentThreadCliTest")
    );
}

/// A planner prefetches its names in one call. A name that the batch answered makes no second call, and a failed
/// batch is the refusal of each of its names, also without a second call.
#[test]
fn a_prefetch_asks_once_for_every_name_and_keeps_a_refusal() {
    let fake = fake_sample_tree();
    let inputs = ResolutionInputs::new(&fake, areas());
    inputs.prefetch_symbols(&["AgentThreadCliTest", "AgentThreadIdentityTest", "AgentThreadCliTest"]);
    for name in ["AgentThreadCliTest", "AgentThreadIdentityTest"] {
        resolve_selector(&fake, &classify(name), &inputs).unwrap_or_else(|failure| panic!("{name}: {failure}"));
    }
    let symbol_calls: Vec<String> = fake.accio_calls().into_iter().filter(|call| call.starts_with("symbol")).collect();
    assert_eq!(
        symbol_calls,
        ["symbol AgentThreadCliTest AgentThreadIdentityTest --kind class --limit 200"]
    );
    // A prefetch of known names asks nothing.
    inputs.prefetch_symbols(&["AgentThreadCliTest"]);
    assert_eq!(fake.accio_calls().iter().filter(|call| call.starts_with("symbol")).count(), 1);

    let failing = fake_sample_tree();
    failing.answer_accio(
        "symbol OneTest TwoTest --kind class --limit 200",
        Err(accio_failed("accio exited with 1")),
    );
    let inputs = ResolutionInputs::new(&failing, areas());
    inputs.prefetch_symbols(&["OneTest", "TwoTest"]);
    for name in ["OneTest", "TwoTest"] {
        let failure = refusal(resolve_selector(&failing, &classify(name), &inputs));
        assert_eq!(failure.code.as_ref(), ACCIO_FAILED, "{name}");
    }
    assert_eq!(failing.accio_calls(), ["symbol OneTest TwoTest --kind class --limit 200"]);
}

/// A class name resolves in the whole repository, also in a checkout without an area. Its module then runs only when
/// the migrated list names it.
#[test]
fn a_name_resolves_without_an_area() {
    let fake = fake_sample_tree();
    fake.put("build/bazel-migrated-test-modules.txt", "intellij.sample.shared.core.tests\n");
    let empty = Areas::default();
    let resolution = resolve_selector(&fake, &classify("AgentThreadCliTest"), &ResolutionInputs::new(&fake, &empty))
        .unwrap_or_else(|failure| panic!("{failure:?}"));
    assert_eq!(resolution.labels, ["//plugins/sample/shared/core:ai-agent-core-tests_test"]);
}

/// A module selector resolves from the module list and one `accio modules` call, with no area.
#[test]
fn a_module_selector_resolves_from_the_module_list_and_accio() {
    let fake = fake_sample_tree();
    fake.put("community/MODULE.bazel", "");
    fake.put(
        ".idea/modules.xml",
        r#"<module fileurl="file://$PROJECT_DIR$/community/plugins/x/intellij.x.tests.iml" filepath="$PROJECT_DIR$/community/plugins/x/intellij.x.tests.iml" />"#,
    );
    fake.add_module(tests_module_json("community/plugins/x", "intellij.x", "intellij.x.tests", "x_test"));
    fake.put("community/build/bazel-migrated-test-modules.txt", "intellij.x.tests\n");
    let empty = Areas::default();
    let resolution = resolve_selector(
        &fake,
        &Selector::new(SelectorKind::Module, "intellij.x.tests"),
        &ResolutionInputs::new(&fake, &empty),
    )
    .unwrap_or_else(|failure| panic!("{failure:?}"));
    assert_eq!(resolution.labels, ["@community//plugins/x:x_test"]);
    assert!(!resolution.multi_target);
    assert_eq!(fake.accio_calls(), ["modules --paths community/plugins/x"]);
    assert!(fake.reads().iter().all(|read| !read.starts_with("readDir")), "{:?}", fake.reads());
}
