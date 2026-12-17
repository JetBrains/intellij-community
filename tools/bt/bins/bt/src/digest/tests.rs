use bt_junit::{CaseFailure, FailureKind, Outcome, TestCase};

use std::path::Path;

use super::*;
use bt_core::bep::parse_bep;
use bt_core::exit;
use bt_core::fake::{AttemptSpec, FakeRuntime, attempt, bep_lines, case, suite, suite_xml, test_result_event, wrapper_xml};
use bt_core::result::{Failure, FlakyRun, ShardTimeout, collect_results};
use bt_core::runtime::Runtime;
use bt_core::shard_advice::UnevenShards;

mod collected;
mod render;
mod rerun;
mod text;

const DIGEST_LABEL: &str = "//plugins/sample/backend/session/runtime:sample-backend-session-runtime-tests_test";

fn digest_target(apply: impl FnOnce(&mut TargetResult)) -> TargetResult {
    let mut target = TargetResult {
        label: DIGEST_LABEL.to_owned(),
        tests: 47,
        shards: 6,
        ..TargetResult::default()
    };
    apply(&mut target);
    target
}

fn target(label: &str, shards: u32, cached: bool, duration_ms: u64) -> TargetResult {
    TargetResult {
        label: label.to_owned(),
        shards,
        cached,
        duration_ms,
        ..TargetResult::default()
    }
}

fn digest_result(apply: impl FnOnce(&mut RunResult)) -> RunResult {
    let mut result = RunResult {
        status: RunStatus::Pass,
        exit_code: exit::GREEN,
        duration_ms: 12_300,
        targets: Vec::new(),
        failures: Vec::new(),
        flaky: Vec::new(),
        build_errors: Vec::new(),
        degraded: false,
        timings: Vec::new(),
        lower_bounds: Vec::new(),
        timeouts: Vec::new(),
        class_reports: Vec::new(),
    };
    apply(&mut result);
    result
}

fn digest_failure(apply: impl FnOnce(&mut TestCase)) -> TestCase {
    let mut failure = TestCase {
        class_name: "com.intellij.sample.threads.AgentThreadCliTest".to_owned(),
        name: "resolvesWorktreeCwd".to_owned(),
        suite_name: String::new(),
        outcome: Outcome::Failed,
        failure: Some(CaseFailure {
            kind: FailureKind::Failure,
            r#type: Some("org.opentest4j.AssertionFailedError".to_owned()),
            message: Some(r#"expected: <"/repo/wt"> but was: <"/repo">"#.to_owned()),
            detail: "\tat com.intellij.sample.threads.AgentThreadCliTest.resolvesWorktreeCwd(AgentThreadCliTest.kt:88)".to_owned(),
        }),
        time_seconds: 0.1,
    };
    apply(&mut failure);
    failure
}

/// The case as a failure of the target of the digest.
fn failed(case: TestCase) -> Failure {
    Failure {
        label: DIGEST_LABEL.to_owned(),
        case,
    }
}

fn render(result: &RunResult) -> String {
    render_digest(result, &RenderOptions::default())
}
