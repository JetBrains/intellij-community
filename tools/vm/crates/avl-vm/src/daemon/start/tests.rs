use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

use avl_base::phase::Timeline;
use avl_base::sync::lock;
use avl_host_sys::{Captured, Signal};
use avl_host_testkit::agent::{agent_reply, argv_value, run_state};
use avl_host_testkit::{Call, answer_exit, answer_text, failed, handler, has, refusal, said};
use pretty_assertions::assert_eq;
use serde_json::json;

use super::*;
use crate::daemon::fixture::Fixture;
use crate::daemon::testing::{DAEMON_PID, daemon_run_state, df_with_free_kib};

mod boot;
mod launch;
mod starts;
mod stop;

/// The index of the first of `calls` whose line contains `fragment`.
fn position_of(calls: &[Call], fragment: &str) -> usize {
    calls
        .iter()
        .position(|call| call.line().contains(fragment))
        .unwrap_or_else(|| panic!("no call contains {fragment:?}"))
}

/// The remount script *executions* the scripted guest saw: writing and chmodding the script name it too, and they
/// are not remounts.
fn remounts(fixture: &Fixture) -> usize {
    fixture.channel().calls_containing("/bin/sh /vm/data/state/remount-shares.sh").len()
}

/// A fixture scripted to the point where a start reaches its boot poll.
async fn start_ready() -> (Fixture, PreparedBuild) {
    start_ready_with(&[]).await
}

/// [`start_ready`] under more environment variables.
async fn start_ready_with(extra: &[(&str, &str)]) -> (Fixture, PreparedBuild) {
    ready(Fixture::with_environment(extra).await).await
}

/// Scripts `fixture` to the point where a start reaches its boot poll.
async fn ready(fixture: Fixture) -> (Fixture, PreparedBuild) {
    let prep = fixture.prepared().await;
    fixture.install_happy_guest();
    fixture.daemon.script().launch_digest = prep.launch_digest.clone();
    (fixture, prep)
}

/// Puts a fixture that [`ready`] scripted back to that state for the next case of its test: the calls are forgotten,
/// the worker has no host records, and the guest answers what a start that reaches its boot poll needs again.
fn ready_again(fixture: &Fixture, prep: &PreparedBuild) {
    fixture.forget_calls();
    fixture.forget_worker_records();
    fixture.install_happy_guest();
    fixture.daemon.script().launch_digest = prep.launch_digest.clone();
}

/// Every supervisor cancel the first worker's guest was sent.
fn cancels(fixture: &Fixture) -> Vec<String> {
    fixture.channel().calls_containing("vm-guest-agent cancel")
}

/// The refusal's details, which every refusal of a start past its supervisor start carries.
fn details_of(failure: &Refusal) -> Value {
    failure.details().expect("the refusal carries details")
}

async fn start(fixture: &Fixture, prep: &PreparedBuild) -> Result<HostState, Refusal> {
    fixture.host.start_daemon(&Ctx::background(), &fixture.worker, prep).await
}

/// A start that failed before it could write a record cancelled the run it launched, once, and recorded nothing.
fn assert_retired_without_a_record(fixture: &Fixture, failure: &Refusal) {
    let details = details_of(failure);
    let run = details["runId"].as_str().expect("the refusal names its run");
    let sent = cancels(fixture);
    assert!(
        sent.len() == 1 && sent[0].contains(&format!("--run {run}")),
        "one cancel of {run}: {sent:?}"
    );
    assert_eq!(details["retired"], json!(true), "{details}");
    assert!(failure.message.contains("was retired"), "{}", failure.message);
    assert_eq!(HostState::read(&fixture.settings, &fixture.worker), None);
}

/// The phase table of a green start, in order.
const PHASES: [&str; 10] = [
    "install-agent",
    "stop-daemon",
    "ide-gc",
    "reject-active-run",
    "remount",
    "parity-probe",
    "free-space",
    "supervisor-start",
    "boot-poll",
    "health-poll",
];
