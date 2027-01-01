use std::io::Write as _;
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use avl_host_testkit::agent::{active_reply, agent_reply, answer_pull, argv_value, run_state};
use avl_host_testkit::git::FAKE_HEAD;
use avl_host_testkit::{answer_exit, answer_text, handler};
use avl_testkit::tartfake::Answer;
use avl_trace::bundle::{ROOT_DIR_NAME, SPANS_FILE, VIDEO_FILE};
use avl_trace_tools::discover::{SourceKind, bundle_id};
use avl_trace_tools::pack::Report;
use avl_wire::daemon::{RunEventKind, WatchdogExpired};
use avl_wire::progress::{Kind, PhaseChange};
use avl_wire::report::{Status, decode_run_report};
use avl_wire::verb::AgentVerb;
use regex::Regex;
use serde_json::json;

use super::*;
use crate::daemon::fixture::Fixture;
use crate::daemon::http::RETIRED_JVM_PROTOCOL_VERSION;
use crate::lane::secrets::{RunSecretFile, ScriptedStdin, SecretSource};
use avl_base::RefusalExt;

mod decisions;
mod evidence;
mod secrets;
mod warm;

use crate::daemon::testing::{PLENTIFUL_DF, Recorded, ndjson_line, passing_run_lines};
use crate::daemon::traces::TRACE_PACK_TIMEOUT;

fn healthy(launch: &'static str, mount: &'static str, ide_running: bool) -> HealthyDaemon<'static> {
    healthy_with_plugins(launch, mount, "plugins-1", ide_running)
}

fn healthy_with_plugins(launch: &'static str, mount: &'static str, plugins: &'static str, ide_running: bool) -> HealthyDaemon<'static> {
    HealthyDaemon {
        recorded: DaemonDigests { launch, mount, plugins },
        ide_running,
        agent: None,
    }
}

const POLICY: WatchdogPolicy = WatchdogPolicy {
    active_execution: Duration::from_mins(30),
    progress_gap: Duration::from_secs(300),
};

fn lane_ui() -> RunSelection {
    RunSelection {
        selectors: Vec::new(),
        junit5_filters: Vec::new(),
        description: "lane ui".to_owned(),
        lane: Some("ui".to_owned()),
    }
}

/// Everything one warm iteration needs: a healthy daemon, a passing stream, and the JUnit XML its report reads.
async fn iteration_fixture(iteration_id: &str) -> (Fixture, PreparedBuild, HostState) {
    iteration_fixture_over(Fixture::new().await, iteration_id).await
}

/// [`iteration_fixture`] over a given fixture. On a Docker pool the container is then current and running.
async fn iteration_fixture_over(fixture: Fixture, iteration_id: &str) -> (Fixture, PreparedBuild, HostState) {
    fixture.on("df", answer_text(PLENTIFUL_DF));
    let prep = fixture.prepared().await;
    let state = fixture.seed_healthy_daemon(&prep);
    fixture.seed_current_container().await;
    fixture.script_run(passing_run_lines(iteration_id));
    (fixture, prep, state)
}

/// One iteration inside the run `suite-run-1`, which is where its traces go, over a fresh build.
async fn run_warm_iteration(fixture: &Fixture, fresh_ide: bool) -> RunAttempt {
    run_iteration_with(fixture, &Ctx::background(), fresh_ide, &RunSecrets::default()).await
}

/// [`run_warm_iteration`] under `ctx`, with `secrets` as `run --test-env` hands them over.
async fn run_iteration_with(fixture: &Fixture, ctx: &Ctx, fresh_ide: bool, secrets: &RunSecrets) -> RunAttempt {
    let built = fixture.prepared().await;
    fixture
        .host
        .run_one_iteration(
            &ctx.clone().with_run_id("suite-run-1"),
            &fixture.lease(),
            &built,
            &lane_ui(),
            POLICY,
            fresh_ide,
            false,
            secrets,
        )
        .await
}

fn report_of(attempt: &RunAttempt) -> &RunReport {
    match (&attempt.report, &attempt.error) {
        (Some((report, _)), _) => report,
        (None, error) => panic!("the iteration left no report: {error:?}"),
    }
}

fn error_of(attempt: &RunAttempt) -> &Refusal {
    attempt
        .error
        .as_ref()
        .unwrap_or_else(|| panic!("the iteration was expected to fail: {:?}", attempt.report))
}
