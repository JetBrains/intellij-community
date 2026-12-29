use pretty_assertions::assert_eq;

use super::*;
use crate::fake::{FakeRuntime, timing};
use crate::lanes::Lanes;

fn timings() -> Vec<TargetTiming> {
    vec![timing(
        "//sample:tests",
        &[("com.sample.SlowTest", 35.4), ("com.sample.AtLimitTest", 30.0)],
    )]
}

fn budget() -> ClassTimeBudget {
    ClassTimeBudget {
        seconds: 30,
        baseline: "plugins/sample/tests/integration/class-time-budget.tsv".to_owned(),
    }
}

#[test]
fn a_class_over_the_limit_without_a_reason_is_a_violation() {
    let baseline = ClassTimeBudgetBaseline::parse("").expect("an empty baseline is valid");
    let violations = budget().violations(&timings(), &baseline);

    assert_eq!(violations.len(), 1);
    assert_eq!(violations[0].target_label, "//sample:tests");
    assert_eq!(violations[0].class_name, "com.sample.SlowTest");
    assert!((violations[0].seconds - 35.4).abs() < 0.000_1);
    assert_eq!(violations[0].summary(), "com.sample.SlowTest in //sample:tests: 35.4s > 30s");
}

#[test]
fn a_class_over_the_limit_with_a_reason_is_allowed() {
    let baseline = ClassTimeBudgetBaseline::parse("com.sample.SlowTest\tUses a costly project fixture\n").expect("baseline parses");

    assert_eq!(budget().violations(&timings(), &baseline), Vec::<ClassTimeBudgetViolation>::new());
}

#[test]
fn a_class_at_the_limit_is_allowed() {
    let timings = [timing("//sample:tests", &[("com.sample.AtLimitTest", 30.0)])];
    let baseline = ClassTimeBudgetBaseline::default();

    assert_eq!(budget().violations(&timings, &baseline), Vec::<ClassTimeBudgetViolation>::new());
}

#[test]
fn a_non_jvm_suite_identifier_can_have_a_baseline_reason() {
    let suite = "@@community+//tools/vm/crates/avl-vm:avl-vm-test in @@community+//tools/vm/crates/avl-vm:avl-vm-test";
    let baseline = ClassTimeBudgetBaseline::parse(&format!("{suite}\tThe Rust runner reports one suite for this target.\n"))
        .expect("the suite identifier parses");
    let timings = [timing("@@community+//tools/vm/crates/avl-vm:avl-vm-test", &[(suite, 41.8)])];

    assert_eq!(budget().violations(&timings, &baseline), Vec::<ClassTimeBudgetViolation>::new());
}

#[test]
fn a_baseline_requires_unique_class_names_and_reasons() {
    assert_eq!(
        ClassTimeBudgetBaseline::parse("com.sample.SlowTest\n").unwrap_err(),
        "line 1 has no tab between class name and reason"
    );
    assert_eq!(
        ClassTimeBudgetBaseline::parse("com.sample.SlowTest\t   \n").unwrap_err(),
        "line 1 has no single-line reason"
    );
    assert_eq!(
        ClassTimeBudgetBaseline::parse("com.sample.SlowTest\tfirst reason\ncom.sample.SlowTest\tsecond reason\n").unwrap_err(),
        "line 2 repeats class com.sample.SlowTest"
    );
}

#[test]
fn a_budget_needs_a_positive_limit_and_a_repo_relative_path() {
    let mut budget = budget();
    budget.seconds = 0;
    assert_eq!(budget.validate().unwrap_err(), "classTimeBudget.seconds must be greater than zero");

    for path in [
        "",
        "/tmp/budget.tsv",
        "../budget.tsv",
        "plugins/../budget.tsv",
        "plugins\\budget.tsv",
    ] {
        let budget = ClassTimeBudget {
            seconds: 30,
            baseline: path.to_owned(),
        };
        assert!(budget.validate().is_err(), "accepted {path:?}");
    }
}

/// A checkout with one area whose lane has a budget and excludes `slow`, and with one test target of each kind.
fn checkout_with_budget() -> (FakeRuntime, Areas) {
    let lanes = r#"{"lanes": [
        {"name": "fast", "target": "//plugins/sample/...", "extra": ["--test_tag_filters=-slow"],
         "classTimeBudget": {"seconds": 30, "baseline": "plugins/sample/budget.tsv"}},
        {"name": "all", "target": "//plugins/sample/...", "extra": []}
    ]}"#;
    let fake = FakeRuntime::new([
        ("plugins/sample/budget.tsv", "com.sample.ReviewedTest\tIt drives the full UI.\n"),
        (
            "plugins/sample/a/BUILD.bazel",
            "jps_test(\n    name = \"fast-tests\",\n)\n\njps_test(\n    name = \"slow-tests\",\n    tags = [\"slow\"],\n)\n",
        ),
    ]);
    let areas = Areas::new(vec![Area::new(
        "plugins/sample",
        "plugins/sample/lanes.json",
        Lanes::parse(lanes).expect("the lanes are valid"),
    )]);
    (fake, areas)
}

#[test]
fn a_run_without_a_lane_judges_the_targets_that_the_lane_of_the_area_runs() {
    let (fake, areas) = checkout_with_budget();
    let timings = [
        timing(
            "//plugins/sample/a:fast-tests_test",
            &[
                ("com.sample.OverTest", 31.0),
                ("com.sample.ReviewedTest", 90.0),
                ("com.sample.QuickTest", 1.0),
            ],
        ),
        timing("//plugins/sample/a:slow-tests_test", &[("com.sample.SweepTest", 90.0)]),
        timing("//plugins/other/a:tests_test", &[("com.other.OtherTest", 90.0)]),
    ];

    let violations = area_violations(&fake, &areas, &timings).expect("the baseline is valid");
    let summaries: Vec<String> = violations.iter().map(ClassTimeBudgetViolation::summary).collect();
    assert_eq!(
        summaries,
        ["com.sample.OverTest in //plugins/sample/a:fast-tests_test: 31.0s > 30s"]
    );
}

#[test]
fn a_run_without_a_target_of_the_area_reads_no_baseline() {
    let (fake, areas) = checkout_with_budget();
    let timings = [timing("//plugins/other/a:tests_test", &[("com.other.OtherTest", 90.0)])];

    assert_eq!(area_violations(&fake, &areas, &timings).expect("nothing to read"), []);
    assert_eq!(fake.state().reads, Vec::<String>::new());
}
