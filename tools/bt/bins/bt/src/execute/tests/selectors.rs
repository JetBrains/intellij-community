//! Tests of the selectors and the lanes that a run resolves to a Bazel command.

use super::*;
use pretty_assertions::assert_eq;

#[test]
fn every_lane_dry_runs_to_a_concrete_target() {
    for spec in lanes().iter() {
        let outcome = run(&["--lane", &spec.name, "--dry-run"], &fake_sample_tree());
        assert_eq!(outcome.exit_code, exit::GREEN, "lane {}", spec.name);
        assert!(outcome.text.contains(&spec.targets[0]), "lane {}:\n{}", spec.name, outcome.text);
    }
}

/// bt's own mode rules are pinned by their wording; the parse errors clap raises are pinned by the flag or the
/// value they name, since clap words those.
#[test]
fn the_invocation_modes_are_refused_when_they_conflict() {
    let cases: [(&[&str], &str); 8] = [
        (&["FooTest", "--lane", "fast"], "mutually exclusive"),
        (&["--lane", "nope"], "Unknown lane: nope"),
        // The same rule raw bazel has: a wildcard pattern and a test filter cannot be combined.
        (
            &["--lane", "fast", "--filter", "a.b.C"],
            "cannot be combined with the wildcard pattern",
        ),
        (&["FooTest", "--filter", "a.b.C"], "only valid with an explicit label"),
        (
            &["plugins/sample/shared/core", "--filter", "Foo"],
            "only valid with an explicit label",
        ),
        (&["//plugins/sample/...", "--filter", "a.b.C"], "only valid with an explicit label"),
        (&["FooTest", "--shards", "six"], "six"),
        (&["--lane", "fast", "--lane", "ui"], "--lane"),
    ];
    for (argv, message) in cases {
        let fake = fake_sample_tree();
        let failure = refusal(execute(argv, &fake));
        assert!(
            failure.message.contains(message),
            "{argv:?} refused with {:?}, want {message:?}",
            failure.message
        );
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(fake.spawned().is_empty(), "{argv:?} spawned before refusing");
    }
}

/// `--lane` beside a selector is a second mode, whatever the selector.
#[test]
fn lane_beside_a_class_selector_is_refused() {
    let failure = refusal(execute(
        ["AgentThreadIdentityTest", "--lane", "ui", "--dry-run"],
        &fake_sample_tree(),
    ));
    assert!(failure.message.contains("mutually exclusive"), "{}", failure.message);
}

/// A label outside plugins/sample is not resolved at all, which is what makes the wrapper usable for any target.
#[test]
fn an_external_label_with_a_filter_passes_both_through_untouched() {
    assert_mentions(
        &dry_run(&[
            "//tests/ideaProjectStructure:projectStructureTests_test",
            "--filter",
            "com.intellij.ideaProjectStructure.fast.KotlinFacetsConfigurationTest",
        ]),
        &[
            "label   //tests/ideaProjectStructure:projectStructureTests_test",
            "--test_filter=com.intellij.ideaProjectStructure.fast.KotlinFacetsConfigurationTest",
        ],
    );
}

/// The hazard this closes: `//plugins/sample/...` without the lane's flags builds every non-test target and launches
/// real IDEs through IDE Starter, one keystroke from the safe command.
#[test]
fn a_hand_written_wildcard_gets_the_fast_lane_guards() {
    for (selector, label) in [
        ("plugins/sample/shared/core", "//plugins/sample/shared/core/..."),
        ("//plugins/sample/...", "//plugins/sample/..."),
    ] {
        assert_mentions(
            &dry_run(&[selector]),
            &[
                &format!("label   {label}"),
                "--build_tests_only",
                "--test_tag_filters=-sample-integration-ui,-sample-integration-headless",
                " -k ",
            ],
        );
    }
}

#[test]
fn a_directory_inside_the_integration_tree_keeps_its_tags() {
    let fake = fake_sample_tree();
    fake.put(
        "plugins/sample/tests/integration/headless/acp/BUILD.bazel",
        &build_bazel_text("acp_test"),
    );
    let text = run(&["plugins/sample/tests/integration/headless/acp", "--dry-run"], &fake).text;
    assert_mentions(&text, &["label   //plugins/sample/tests/integration/headless/acp/..."]);
    assert!(!text.contains("--test_tag_filters"), "{text}");
}

/// A run names one pattern for a directory under `community/` of the ultimate root.
#[test]
fn a_directory_under_community_runs_in_the_community_repository() {
    let fake = fake_sample_tree();
    fake.put("community/MODULE.bazel", "");
    fake.put("community/tools/vm/BUILD.bazel", "");
    assert_mentions(
        &run(&["community/tools/vm", "--dry-run"], &fake).text,
        &["label   @community//tools/vm/..."],
    );
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

/// A run names the `@community` label for a label under `community/` of the ultimate root.
#[test]
fn a_label_under_community_runs_in_the_community_repository() {
    let fake = fake_sample_tree();
    fake.put("community/MODULE.bazel", "");
    assert_mentions(
        &run(&["//community/tools/bt/...", "--dry-run"], &fake).text,
        &["label   @community//tools/bt/..."],
    );
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

#[test]
fn the_all_lane_carries_no_extras_so_it_still_covers_integration() {
    let text = dry_run(&["--lane", "all"]);
    for forbidden in ["--test_tag_filters", "--build_tests_only"] {
        assert!(!text.contains(forbidden), "{text}");
    }
}

#[test]
fn a_directory_that_does_not_exist_fails_before_bazel_is_spawned() {
    let fake = fake_sample_tree();
    let failure = refusal(execute(["plugins/sample/does/not/exist"], &fake));
    assert!(failure.message.contains("No such directory"), "{}", failure.message);
    assert_eq!(fake.spawned(), Vec::<Vec<String>>::new());
}

#[test]
fn multiple_explicit_labels_run_with_keep_going_and_no_wildcard_guards() {
    let fake = fake_sample_tree();
    fake.put("community/MODULE.bazel", "");
    let text = run(
        &[
            "//a:test",
            "//a:clippy",
            "//community/tools/bt:bt_test",
            "//a:test",
            "@community//tools/bt:bt_test",
            "--dry-run",
        ],
        &fake,
    )
    .text;
    assert_mentions(
        &text,
        &[
            "label   //a:test (+2 more)",
            " -k ",
            "//a:test //a:clippy @community//tools/bt:bt_test",
        ],
    );
    assert!(!text.contains("--test_tag_filters"), "{text}");
    assert!(!text.contains("--build_tests_only"), "{text}");
    // Duplicates were removed.
    assert_eq!(text.matches("//a:test").count(), 2, "once in label line, once in argv:\n{text}");
}

#[test]
fn multiple_patterns_or_dirs_get_keep_going_and_wildcard_guards() {
    let patterns = dry_run(&["//plugins/sample/shared/core/...", "//plugins/sample/backend/..."]);
    assert_mentions(
        &patterns,
        &[
            "label   //plugins/sample/shared/core/... (+1 more)",
            " -k ",
            "--build_tests_only",
            "--test_tag_filters=-sample-integration-ui,-sample-integration-headless",
            "//plugins/sample/shared/core/... //plugins/sample/backend/...",
        ],
    );

    let fake = fake_sample_tree();
    fake.put("plugins/sample/backend/vcs/BUILD.bazel", "");
    let mixed = run(&["//a:test", "plugins/sample/backend/vcs", "--dry-run"], &fake).text;
    assert_mentions(
        &mixed,
        &[
            " -k ",
            "--build_tests_only",
            "--test_tag_filters=",
            "//a:test //plugins/sample/backend/vcs/...",
        ],
    );
}

#[test]
fn multiple_selectors_refuse_a_filter() {
    let cases: [(&[&str], &str); 3] = [
        (&["//a:a_test", "//b:b_test", "--filter", "a.b.C"], "multiple selectors"),
        (&["//a:a_test", "//b:b_test", "--test_filter", "contract"], "multiple selectors"),
        (&["//a:a_test", "//b:b_test", "--", "--test_filter=contract"], "multiple selectors"),
    ];
    for (argv, expected) in cases {
        let fake = fake_sample_tree();
        let failure = refusal(execute(argv, &fake));
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(
            failure.message.contains(expected),
            "{argv:?} refused with {:?}, want {expected:?}",
            failure.message
        );
        assert!(fake.spawned().is_empty(), "{argv:?} spawned before refusing");
    }
}

/// Two classes of one target run in one JVM: the runner takes the list through `JB_TEST_FILTER`, with no
/// `--test_filter` and no sharding. A `#method` becomes `class:method`, the form of the runner.
#[test]
fn several_classes_of_one_target_run_once_through_the_class_list_of_the_runner() {
    let text = dry_run(&["AgentThreadIdentityTest", "AgentThreadCliTest#works", "AgentThreadIdentityTest"]);
    assert_mentions(
        &text,
        &[
            "label   //plugins/sample/shared/core:ai-agent-core-tests_test",
            "filter  com.intellij.sample.shared.core.AgentThreadIdentityTest;com.intellij.sample.shared.core.AgentThreadCliTest#works",
            "--test_sharding_strategy=disabled",
            "--test_env=JB_TEST_FILTER=com.intellij.sample.shared.core.AgentThreadIdentityTest;com.intellij.sample.shared.core.AgentThreadCliTest:works",
        ],
    );
    assert!(!text.contains("--test_filter"), "{text}");
    assert_eq!(text.matches("argv    ").count(), 1, "one bazel command:\n{text}");
}

const VCS_LABEL: &str = "//plugins/sample/backend/vcs:sample-backend-vcs-tests_test";
const VCS_CLASS: &str = "com.intellij.sample.backend.vcs.context.AgentPromptChangesTreeContextContributorTest";

fn argv_lines(text: &str) -> Vec<&str> {
    text.lines().filter(|line| line.starts_with("argv    ")).collect()
}

/// Classes of two targets run as one bazel command, and each target takes its own classes through the value that names
/// it. A label beside them runs first, with its own command, and the classes keep no wildcard guards.
#[test]
fn classes_of_several_targets_share_one_command_after_the_labels() {
    let text = dry_run(&["AgentThreadIdentityTest", "//a:a_test", VCS_CLASS, "AgentThreadCliTest#works"]);
    let argv = argv_lines(&text);
    assert_eq!(argv.len(), 2, "{text}");
    assert!(argv[0].contains(" //a:a_test") && !argv[0].contains("--test_env"), "{}", argv[0]);
    assert_mentions(
        argv[1],
        &[
            " -k ",
            "--test_sharding_strategy=disabled",
            &format!(
                "--test_env=JB_TEST_FILTER_BY_TARGET={CORE_LABEL};com.intellij.sample.shared.core.AgentThreadIdentityTest;com.intellij.sample.shared.core.AgentThreadCliTest:works;{VCS_LABEL};{VCS_CLASS}"
            ),
            CORE_LABEL,
            VCS_LABEL,
        ],
    );
    assert!(!argv[1].contains("--test_filter="), "{}", argv[1]);
    assert_mentions(
        &text,
        &[
            &format!(
                "label   {CORE_LABEL}\nfilter  com.intellij.sample.shared.core.AgentThreadIdentityTest;com.intellij.sample.shared.core.AgentThreadCliTest#works\n"
            ),
            &format!("label   {VCS_LABEL}\nfilter  {VCS_CLASS}\n"),
        ],
    );
    assert!(!text.contains("--build_tests_only"), "{text}");
}

/// A `starter_test` runs an IDE, so it keeps a command of its own beside the shared one.
#[test]
fn a_target_of_another_rule_has_a_command_of_its_own() {
    let fake = fake_sample_tree();
    let root = "plugins/sample/starter";
    fake.add_class_source(
        &format!("{root}/testSrc/StartTest.kt"),
        "com.intellij.sample.starter.StartTest",
        "package com.intellij.sample.starter\n\nclass StartTest {\n}\n",
    );
    fake.add_module(
        tests_module_json(root, "intellij.sample.starter", "intellij.sample.starter.tests", "starter_test")
            .replace("jps_test", "starter_test"),
    );
    let text = run(&["StartTest", "AgentThreadIdentityTest", VCS_CLASS, "--dry-run"], &fake).text;
    let argv = argv_lines(&text);
    assert_eq!(argv.len(), 2, "{text}");
    assert!(argv[0].contains(CORE_LABEL) && argv[0].contains(VCS_LABEL), "{}", argv[0]);
    assert_mentions(
        argv[1],
        &[
            "--test_filter=com.intellij.sample.starter.StartTest",
            "//plugins/sample/starter:starter_test",
        ],
    );
}

/// One bazel run of two targets gives one digest. A target that does not build leaves the result of the other.
#[test]
fn a_shared_run_reports_each_target_also_when_one_does_not_build() {
    let run_of = |vcs_event: serde_json::Value, exit_code: i32| {
        let fake = fake_sample_tree();
        fake.put_absolute(XML_PATH, &suite_xml(&suite(FAILED_CLASS, vec![case("passes")])));
        let passed = test_result_event(&AttemptSpec {
            status: "PASSED",
            xml: XML_PATH,
            ..attempt(CORE_LABEL)
        });
        fake.put_absolute(
            "/exec/testlogs/v/t/test.xml",
            &suite_xml(&suite(
                VCS_CLASS,
                vec![failing("fails", "E", "boom", "\tat com.intellij.sample.X.y(X.kt:1)")],
            )),
        );
        fake.put_absolute(BEP_PATH, &bep_lines(&[passed, vcs_event]));
        spawn_answers(&fake, exit_code, "");
        let outcome = run(&["AgentThreadIdentityTest", VCS_CLASS], &fake);
        single_test_command(&fake);
        outcome
    };

    let failed = run_of(
        test_result_event(&AttemptSpec {
            status: "FAILED",
            xml: "/exec/testlogs/v/t/test.xml",
            ..attempt(VCS_LABEL)
        }),
        3,
    );
    assert_eq!(failed.exit_code, exit::TEST_FAILED, "{}", failed.text);
    assert_mentions(
        &failed.text,
        &[
            "FAIL  1 of 2 tests  2 targets",
            "1) AgentPromptChangesTreeContextContributorTest#fails",
        ],
    );

    let broken = run_of(json!({"id": {"targetCompleted": {"label": VCS_LABEL}}, "completed": {}}), 1);
    assert_eq!(broken.exit_code, exit::BUILD_FAILED, "{}", broken.text);
    assert_mentions(&broken.text, &["BUILD FAILED", "1 test", VCS_LABEL]);
}

/// `cmd.exe` takes a short command line, so a class list that is too long for it leaves each target its own command.
#[test]
fn a_class_list_that_is_too_long_for_windows_runs_each_target_on_its_own() {
    let method = "m".repeat(7000);
    let selector = format!("AgentThreadIdentityTest#{method}");
    let argv = [selector.as_str(), VCS_CLASS, "--dry-run"];
    assert_eq!(argv_lines(&run(&argv, &fake_sample_tree()).text).len(), 1);

    let tree = bt_core::fake::sample_tree();
    let windows = with_areas(FakeRuntime::on(
        Platform::Windows,
        "C:\\repo",
        tree.iter().map(|(path, text)| (path.as_str(), text.as_str())),
    ));
    windows.state().accio = bt_core::fake::sample_accio();
    let text = run(&argv, &windows).text;
    let argv = argv_lines(&text);
    assert_eq!(argv.len(), 2, "{text}");
    assert!(argv[0].contains("--test_filter=") && argv[1].contains("--test_filter="), "{text}");
}

#[test]
fn rust_libtest_filters_pass_through_and_disable_sharding() {
    for filter in ["local_ahp_tests::", "a::b::", "contract", "diagram_engine_"] {
        let text = dry_run(&["//plugins/sample/native:native_test", "--filter", filter]);
        assert_mentions(
            &text,
            &[
                &format!("filter  {filter}"),
                "--test_sharding_strategy=disabled",
                &format!("--test_filter={filter}"),
            ],
        );
    }
}
