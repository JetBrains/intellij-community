use pretty_assertions::assert_eq;
use serde_json::json;

use super::*;
use bt_core::fake::{
    AttemptSpec, CaseSpec, FakeRuntime, LANES_FILE, REPO_ROOT, SNAPSHOT, area_files, attempt, bep_lines, build_bazel_text, case, failing,
    lanes, loading_failure_events, refusal, suite, suite_xml, test_result_event, tests_module_json,
};
use bt_core::runtime::SpawnResult;

mod affected;
mod changed;
mod invocation;
mod modules;
mod rerun;
mod run;
mod selectors;
mod shards;

/// A fake tree with `bt.json` and the fixture lane table, which every invocation reads first.
fn with_areas(fake: FakeRuntime) -> FakeRuntime {
    for (path, text) in area_files() {
        fake.put(&path, &text);
    }
    fake
}

/// The fixture tree with `bt.json` and the fixture lane table.
fn fake_sample_tree() -> FakeRuntime {
    with_areas(bt_core::fake::fake_sample_tree())
}

const CLASS_TIME_BUDGET_FILE: &str = "plugins/sample/tests/integration/class-time-budget.tsv";

fn class_time_budget_tree(baseline: &str) -> FakeRuntime {
    let fake = fake_sample_tree();
    let lanes = bt_core::fake::lanes_text_with_fast_lane(|fast| {
        fast.insert(
            "classTimeBudget".to_owned(),
            json!({
                "seconds": 30,
                "baseline": CLASS_TIME_BUDGET_FILE,
            }),
        );
    });
    fake.put(LANES_FILE, &lanes);
    fake.put(CLASS_TIME_BUDGET_FILE, baseline);
    fake
}

const CORE_LABEL: &str = "//plugins/sample/shared/core:ai-agent-core-tests_test";
const BEP_PATH: &str = "/tmp/bt-test-bep.json";
const XML_PATH: &str = "/exec/testlogs/p/t/test.xml";

fn run(argv: &[&str], fake: &FakeRuntime) -> Outcome {
    execute(argv, fake).unwrap_or_else(|failure| panic!("{argv:?} refused: {failure:?}"))
}

fn dry_run(argv: &[&str]) -> String {
    let fake = fake_sample_tree();
    let mut argv = argv.to_vec();
    argv.push("--dry-run");
    let outcome = run(&argv, &fake);
    assert!(fake.spawned().is_empty(), "--dry-run spawned {:?}", fake.spawned());
    outcome.text
}

#[track_caller]
fn assert_mentions(text: &str, expected: &[&str]) {
    for expected in expected {
        assert!(text.contains(expected), "no {expected:?} in:\n{text}");
    }
}

fn spawn_answers(fake: &FakeRuntime, exit_code: i32, output: &str) {
    fake.state().spawn_result = SpawnResult {
        exit_code,
        output: output.to_owned(),
    };
}

/// A run of the core target whose BEP names one attempt with this status, reading the given test.xml.
fn one_attempt(fake: &FakeRuntime, status: &'static str, xml: &str) {
    fake.put_absolute(XML_PATH, xml);
    fake.put_absolute(
        BEP_PATH,
        &bep_lines(&[test_result_event(&AttemptSpec {
            status,
            xml: XML_PATH,
            ..attempt(CORE_LABEL)
        })]),
    );
}

/// The `bazel test` command lines of a run, in their order.
fn test_commands(fake: &FakeRuntime) -> Vec<String> {
    fake.spawned()
        .iter()
        .map(|argv| argv.join(" "))
        .filter(|command| command.contains(" test "))
        .collect()
}

/// Checks that the run started one test invocation, and returns it.
#[track_caller]
fn single_test_command(fake: &FakeRuntime) -> String {
    let mut tests = test_commands(fake);
    assert_eq!(tests.len(), 1, "{tests:#?}");
    tests.remove(0)
}

/// The FQN of the class of the cases of [`failed_run`].
const FAILED_CLASS: &str = "com.intellij.sample.shared.core.AgentThreadIdentityTest";

/// The digest of a run in `fake` whose one test failed under the given class and name. A class without a dot is a
/// module path of libtest, whose wrapper names the suite by the label of the target.
fn failed_run_in(fake: &FakeRuntime, class_name: &str, name: &str) -> String {
    one_attempt(
        fake,
        "FAILED",
        &suite_xml(&suite(
            if class_name.contains('.') { FAILED_CLASS } else { CORE_LABEL },
            vec![CaseSpec {
                class_name: class_name.to_owned(),
                ..failing(name, "E", "boom", "\tat com.intellij.sample.X.y(X.kt:1)")
            }],
        )),
    );
    spawn_answers(fake, 3, "");
    run(&["AgentThreadIdentityTest"], fake).text
}

/// The digest of a run in an ultimate checkout whose one test of [`FAILED_CLASS`] failed under the given name.
fn failed_run(name: &str) -> String {
    let fake = fake_sample_tree();
    fake.put("community/MODULE.bazel", "");
    failed_run_in(&fake, FAILED_CLASS, name)
}
