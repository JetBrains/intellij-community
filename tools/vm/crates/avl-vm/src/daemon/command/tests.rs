use std::path::PathBuf;

use avl_host_sys::Signal;
use avl_host_testkit::agent::{agent_envelope, agent_reply, argv_value, run_state};
use avl_host_testkit::git::FAKE_HEAD;
use avl_host_testkit::{answer_text, handler, refusal};
use avl_wire::progress::{Checkout, Failure, Kind, TraceRef, VerdictTraces};
use avl_wire::report::{Failure as ReportFailure, FailureKind, TraceArchive, TraceBundle, Tree};
use clap::Parser;
use pretty_assertions::assert_eq;
use serde_json::{Value, json};

use super::*;
use crate::daemon::fixture::Fixture;
use crate::daemon::host::WatchdogPolicy;
use crate::daemon::run::tests::{suite_catalog, three_lane_catalog};
use crate::daemon::run::{LaneIteration, RunSelection};
use crate::daemon::testing::{PLENTIFUL_DF, Recorded, failing_run, ndjson_line, passing_run_lines, run_started_record, summary_record};
use crate::daemon::verdict::{checkout_of, failures_of, reproduce_commands, traces_of};
use crate::worker::lease::{LeaseCommand, command_lease};
use crate::worker::run_marker::read_run_marker;
use avl_host_testkit::FakeProbe;

mod daemon;
mod lanes;
mod runs;
mod self_leased;
mod verdict;

/// `vm daemon`, as far as its own grammar goes.
#[derive(Parser, Debug)]
struct DaemonProbe {
    #[command(subcommand)]
    verb: DaemonVerb,
}

#[derive(Parser, Debug)]
struct RunProbe {
    #[command(flatten)]
    run: RunCommandArgs,
}

/// `run`'s whole command line, `--test-env` included, as `command_run` takes it.
fn run_command_args(argv: &[&str]) -> RunCommandArgs {
    RunProbe::try_parse_from(std::iter::once("run").chain(argv.iter().copied()))
        .unwrap()
        .run
}

// --- run's outcomes ----------------------------------------------------------------------------------------------

/// A warm daemon whose stream the test chooses, and the caller's receipt.
async fn run_outcome_fixture(lines: Vec<String>) -> (Fixture, PathBuf) {
    warm_run_fixture(Fixture::with_environment(&[("USER", "suite-user")]).await, lines).await
}

/// [`run_outcome_fixture`] over `fixture`, whose worker runs.
async fn warm_run_fixture(fixture: Fixture, lines: Vec<String>) -> (Fixture, PathBuf) {
    fixture.on("df", answer_text(PLENTIFUL_DF));
    let receipt = fixture.lease_receipt();
    let prep = fixture.prepared().await;
    fixture.seed_healthy_daemon(&prep);
    fixture.script_run(lines);
    (fixture, receipt)
}

/// One `run` of `argv` under `receipt` (or self-leased without one): its answer, and the verdict it published.
async fn run_for_verdict(fixture: &Fixture, argv: &[&str], receipt: Option<&Path>) -> (Result<Outcome, Refusal>, Option<Verdict>) {
    let recorded = Recorded::start(&fixture.host.reporter);
    let result = fixture.host.command_run(&Ctx::background(), &run_command_args(argv), receipt).await;
    (result, recorded.verdict())
}

/// The refusal of `result`, which must have `code` and `exit`.
fn refused_with(result: Result<Outcome, Refusal>, code: &str, exit: Exit) -> Refusal {
    let failure = refusal(result);
    assert_eq!((failure.code.as_ref(), failure.exit), (code, exit), "{}", failure.message);
    failure
}

fn run_data(value: &Value) -> RunData {
    serde_json::from_value(value.clone()).unwrap_or_else(|error| panic!("not run data ({error}): {value}"))
}

fn details(failure: &Refusal) -> Value {
    failure.details().expect("the refusal carries details")
}

// --- a run that takes its own lease ------------------------------------------------------------------------------

/// A warm daemon on the pool's first worker and every worker unleased, which is what a `run` with no receipt finds.
async fn self_leased_fixture(lines: Vec<String>) -> Fixture {
    let fixture = Fixture::with_environment(&[("USER", "suite-user")]).await;
    fixture.on("df", answer_text(PLENTIFUL_DF));
    let prep = fixture.prepared().await;
    fixture.seed_healthy_daemon(&prep);
    fixture.script_run(lines);
    fixture
}

fn require_unleased(fixture: &Fixture) {
    for worker in &fixture.settings.workers {
        assert!(!fixture.settings.lease_path(worker).exists(), "{worker} is still leased");
    }
}
