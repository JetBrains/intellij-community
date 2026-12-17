//! Tests of a run of a module and of the filter that bt checks before Bazel starts.

use super::*;
use pretty_assertions::assert_eq;

/// The fixture tree with a migrated community module of the ultimate root: the module list, its BUILD.bazel and the
/// migrated list.
fn fake_module_tree() -> FakeRuntime {
    let fake = fake_sample_tree();
    fake.put("community/MODULE.bazel", "");
    fake.put(
        ".idea/modules.xml",
        r#"<module fileurl="file://$PROJECT_DIR$/community/platform/util/intellij.platform.util.tests.iml" filepath="$PROJECT_DIR$/community/platform/util/intellij.platform.util.tests.iml" />
<module fileurl="file://$PROJECT_DIR$/goland/tests/intellij.goland.tests.iml" filepath="$PROJECT_DIR$/goland/tests/intellij.goland.tests.iml" />
<module fileurl="file://$PROJECT_DIR$/community/platform/build-scripts/tests/intellij.platform.buildScripts.tests.iml" filepath="$PROJECT_DIR$/community/platform/build-scripts/tests/intellij.platform.buildScripts.tests.iml" />"#,
    );
    for (dir, module, target) in [
        ("community/platform/util", "intellij.platform.util.tests", "util-tests_test"),
        ("goland/tests", "intellij.goland.tests", "go-tests_test"),
        (
            "community/platform/build-scripts/tests",
            "intellij.platform.buildScripts.tests",
            "tests_test",
        ),
    ] {
        let main = module.strip_suffix(".tests").unwrap_or(module);
        fake.add_module(bt_core::fake::tests_module_json(dir, main, module, target));
    }
    fake.put("community/build/bazel-migrated-test-modules.txt", "intellij.platform.util.tests\n");
    fake
}

const UTIL_LABEL: &str = "@community//platform/util:util-tests_test";

/// An agent gave `--filter pkg.Class.method`. bt built the target, and then the runner threw on the value. Now the dry
/// run shows the form of the runner and the note, and a value that no form expresses is refused before bazel starts.
#[test]
fn a_filter_takes_the_form_of_the_runner_before_bazel_starts() {
    let fake = fake_module_tree();
    let dry_run = |filter: &str| {
        run(
            &["--module", "intellij.platform.util.tests", "--filter", filter, "--dry-run"],
            &fake,
        )
    };
    let method = dry_run("com.intellij.openapi.util.io.FileUtilLightTest.isAncestor");
    assert_mentions(
        &method.text,
        &[
            "filter  com.intellij.openapi.util.io.FileUtilLightTest#isAncestor",
            "note    --filter com.intellij.openapi.util.io.FileUtilLightTest.isAncestor runs as \
             com.intellij.openapi.util.io.FileUtilLightTest#isAncestor: the runner reads a method after #, not after a dot",
            "--test_filter=com.intellij.openapi.util.io.FileUtilLightTest#isAncestor",
        ],
    );
    let wildcard = dry_run("com.intellij.openapi.util.io.*");
    assert_mentions(
        &wildcard.text,
        &["filter  com.intellij.openapi.util.io", "--test_filter=com.intellij.openapi.util.io"],
    );
    assert!(!wildcard.text.contains("--test_sharding_strategy"), "{}", wildcard.text);
    let regex = refusal(execute(
        [
            "--module",
            "intellij.platform.util.tests",
            "--filter",
            "com.intellij.openapi.util.io.(ATest|BTest)",
        ],
        &fake,
    ));
    assert_eq!(regex.exit, exit::USAGE, "{}", regex.message);
    assert!(regex.message.contains("no wildcard, no regex and no list"), "{}", regex.message);
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

#[test]
fn a_module_runs_its_jps_test_with_the_filter() {
    let fake = fake_module_tree();
    let class = run(
        &[
            "--module",
            "intellij.platform.util.tests",
            "--filter",
            "com.intellij.openapi.util.io.FileUtilLightTest",
            "--dry-run",
        ],
        &fake,
    );
    assert_mentions(
        &class.text,
        &[
            &format!("label   {UTIL_LABEL}"),
            "filter  com.intellij.openapi.util.io.FileUtilLightTest",
            "--test_filter=com.intellij.openapi.util.io.FileUtilLightTest",
        ],
    );
    let package = run(
        &[
            "--module",
            "intellij.platform.util.tests",
            "--filter",
            "com.intellij.openapi.util.io",
            "--dry-run",
        ],
        &fake,
    );
    assert_mentions(
        &package.text,
        &["filter  com.intellij.openapi.util.io", "--test_filter=com.intellij.openapi.util.io"],
    );
    assert!(!package.text.contains("JB_TEST_JUNIT5_FILTERS"), "{}", package.text);
    let unfiltered = run(&["--module", "intellij.platform.util.tests", "--dry-run"], &fake);
    assert_mentions(&unfiltered.text, &[&format!("label   {UTIL_LABEL}"), "filter  (none)"]);
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

#[test]
fn a_module_outside_the_migrated_list_is_refused_before_bazel_starts() {
    let fake = fake_module_tree();
    let failure = refusal(execute(["--module", "intellij.goland.tests", "--dry-run"], &fake));
    assert_eq!((failure.code.as_ref(), failure.exit), ("module_not_migrated", exit::USAGE));
    assert_mentions(
        &failure.message,
        &[
            "./tests.cmd --module intellij.goland.tests --test <FQN>",
            "./community/tools/bt.cmd //goland/tests:go-tests_test --filter <FQN>",
        ],
    );
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

/// The hint of a refused community module names an `@community//` label, and the hint runs as printed: the parser reads
/// that label as a label, so `--filter` goes with it.
#[test]
fn the_hint_of_a_refused_community_module_runs_with_its_filter() {
    let fake = fake_module_tree();
    let failure = refusal(execute(["--module", "intellij.platform.buildScripts.tests", "--dry-run"], &fake));
    assert_eq!(failure.code.as_ref(), "module_not_migrated");
    let hint = failure
        .message
        .split("./community/tools/bt.cmd ")
        .nth(1)
        .unwrap_or_else(|| panic!("no bt hint in: {}", failure.message));
    let mut argv: Vec<&str> = hint.split_whitespace().collect();
    assert_eq!(argv, ["@community//platform/build-scripts/tests:tests_test", "--filter", "<FQN>"]);
    argv[2] = "org.jetbrains.intellij.build.FooTest";
    argv.push("--dry-run");
    assert_mentions(
        &run(&argv, &fake).text,
        &[
            "label   @community//platform/build-scripts/tests:tests_test",
            "--test_filter=org.jetbrains.intellij.build.FooTest",
        ],
    );
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

/// The next run of a failed target overwrites out/bazel-testlogs, so a red run copies the logs of its failed shards to
/// a run directory of its own, and the digest names it.
#[test]
fn a_red_run_keeps_the_logs_of_its_failed_shard_and_names_the_run_directory() {
    let fake = fake_sample_tree();
    one_attempt(
        &fake,
        "FAILED",
        &suite_xml(&suite(
            "AgentThreadIdentityTest",
            vec![failing("a", "E", "boom", "\tat com.intellij.sample.X.y(X.kt:1)")],
        )),
    );
    // The log path that the fixture BEP reports for an attempt without its own.
    fake.put_absolute("/exec/testlogs/pkg/target/test.log", "the log of the failed shard");
    spawn_answers(&fake, 3, "");

    let digest = run(&["AgentThreadIdentityTest"], &fake).text;

    let kept = digest
        .lines()
        .find_map(|line| line.strip_prefix("kept   "))
        .unwrap_or_else(|| panic!("no kept line in:\n{digest}"));
    let run_dir = kept.split_whitespace().next().unwrap_or_default();
    assert!(run_dir.starts_with("out/bt-runs/"), "{digest}");
    let copied: Vec<String> = fake.state().files.keys().filter(|path| path.contains(run_dir)).cloned().collect();
    assert_eq!(
        copied,
        [
            format!("/repo/{run_dir}/pkg/target/test.log"),
            format!("/repo/{run_dir}/pkg/target/test.xml")
        ]
    );
}

/// bt takes the FQN of a class selector from the `package` line itself, so the agent gave no filter to correct. The
/// NO TESTS digest must not tell it to fix the form of a filter.
#[test]
fn a_class_selector_that_runs_no_test_gets_no_filter_hint() {
    let fake = fake_sample_tree();
    one_attempt(&fake, "FAILED", &suite_xml(&suite("AgentThreadIdentityTest", Vec::new())));
    spawn_answers(&fake, 3, "");
    let outcome = run(&["AgentThreadIdentityTest"], &fake);
    assert_eq!(outcome.exit_code, exit::NO_TESTS, "{}", outcome.text);
    assert!(!outcome.text.contains("\nhint "), "{}", outcome.text);
}

/// The note of a nested class goes into the dry run, and a run writes it to the stderr before bazel starts.
#[test]
fn the_note_of_a_nested_class_is_in_the_dry_run_and_on_the_stderr() {
    let fake = fake_sample_tree();
    fake.add_class(
        "plugins/sample/shared/core/testSrc/AgentIdTest.kt",
        "com.intellij.sample.shared.core.AgentIdTest$Parsing",
    );
    let note = "com.intellij.sample.shared.core.AgentIdTest$Parsing is a nested class, so the filter is its outer class \
                com.intellij.sample.shared.core.AgentIdTest: the runner finds an @Nested class only through its outer class";
    let dry = run(&["Parsing", "--dry-run"], &fake);
    assert_mentions(
        &dry.text,
        &["filter  com.intellij.sample.shared.core.AgentIdTest", &format!("note    {note}")],
    );
    spawn_answers(&fake, 0, "");
    run(&["Parsing"], &fake);
    assert!(
        fake.state().stderr.iter().any(|line| *line == format!("note: {note}")),
        "{:?}",
        fake.state().stderr
    );
}

/// `--module` with a `--filter` class that carries a JUnit tag runs the target of the module that includes the tag. A
/// package filter names no class, so it runs the main target.
#[test]
fn a_module_runs_the_class_of_a_tag_in_the_target_that_includes_the_tag() {
    let root = "plugins/sample/m";
    let fake = fake_sample_tree();
    fake.put(
        ".idea/modules.xml",
        &format!(r#"<module filepath="$PROJECT_DIR$/{root}/intellij.sample.m.tests.iml" />"#),
    );
    let tests = bt_core::fake::jps_json("intellij.sample.m.tests", root, &[("testSrc", true)], None);
    let target = |name: &str| bt_core::fake::target_json(root, "jps_test", name, None, &["JB_TEST_JUNIT5_FILTERS"], &["m_test_lib"]);
    fake.add_module(bt_core::fake::module_entry_json(
        root,
        Some(&bt_core::fake::jps_json("intellij.sample.m", root, &[("src", false)], Some(&tests))),
        &[],
        Some(&[
            target("m_test"),
            target("m-slow_test"),
            bt_core::fake::target_json(root, "jvm_library", "m_test_lib", Some("intellij.sample.m.tests"), &[], &[]),
        ]),
    ));
    fake.put(
        &format!("{root}/BUILD.bazel"),
        "jps_test(\n    name = \"m_test\",\n    env = {\"JB_TEST_JUNIT5_FILTERS\": \"exclude-tag=sample-slow\"},\n)\n\n\
         jps_test(\n    name = \"m-slow_test\",\n    env = {\"JB_TEST_JUNIT5_FILTERS\": \"include-tag=sample-slow\"},\n)\n",
    );
    fake.add_class_source(
        &format!("{root}/testSrc/SweepTest.kt"),
        "com.m.SweepTest",
        "import org.junit.jupiter.api.Tag\n\n@Tag(\"sample-slow\")\nclass SweepTest\n",
    );
    let label_of = |filter: &str| {
        run(&["--module", "intellij.sample.m.tests", "--filter", filter, "--dry-run"], &fake)
            .text
            .lines()
            .find_map(|line| line.strip_prefix("label   ").map(str::to_owned))
    };
    assert_eq!(
        label_of("com.m.SweepTest#sweeps").as_deref(),
        Some("//plugins/sample/m:m-slow_test")
    );
    assert_eq!(label_of("com.m.SweepTest").as_deref(), Some("//plugins/sample/m:m-slow_test"));
    assert_eq!(label_of("com.m").as_deref(), Some("//plugins/sample/m:m_test"));
}
