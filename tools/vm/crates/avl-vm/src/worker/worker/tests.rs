//! The worker lifecycle's suite. Hermetic: no VM, no network, no Bazel.
//!
//! The one thing here that spawns something long-lived is a start, and every test that starts a worker reaps it: a
//! detached `tart run` that outlived the suite would hold a VM slot on the developer's host until a reboot.

use std::os::unix::fs::PermissionsExt;
use std::path::Path;
use std::sync::{Arc, Mutex};

use avl_base::format::words;
use avl_base::{Backend, Exit, GuestOs, Refusal, SCHEMA_VERSION};
use avl_host_sys::interrupt::Interrupts;
use avl_host_sys::{Runner, SpawnOptions};
use avl_host_testkit::{answer_guest, load_settings, said};
use avl_testkit::tartfake::Answer;
use futures::FutureExt;
use pretty_assertions::assert_eq;

use super::tart::SuspendedState;
use super::*;
use crate::worker::tart::PidReceipt;
use crate::worker::testing::{CONSOLE_LOGIN, Fixture, StaleRun, ctx, find_step, manager_over, start_again};
use avl_base::RefusalExt;

mod boot;
mod channel;
mod interrupts;
mod records;
mod recycle;
mod stop_all;
mod verbs;

fn tart(fixture: &Fixture) -> &Tart {
    fixture.manager.tart().expect("a Tart pool")
}

/// Runs the pool-wide `command`, and asserts that it refuses `code` at the temporary exit, because a lease was in the
/// way. Answers the refusal.
async fn incomplete(fixture: &Fixture, command: PoolCommand, code: &str) -> Refusal {
    let refusal = fixture.run_pool(command).await.unwrap_err();
    assert_eq!((refusal.code.as_ref(), refusal.exit), (code, Exit::TEMP_FAIL), "{refusal:?}");
    refusal
}

/// Asserts that the per-worker outcome `details` of a pool-wide verb refused one worker, `leased`, as `worker_leased`.
fn assert_refused_only_the_leased(details: &serde_json::Value, leased: &str) {
    let refused = details["refused"].as_object().unwrap();
    assert_eq!(refused.len(), 1, "{details}");
    assert_eq!(refused[leased]["code"], "worker_leased");
}
