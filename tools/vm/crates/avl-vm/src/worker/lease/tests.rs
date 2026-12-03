//! The lease policy's suite. Hermetic: no VM, no hypervisor call beyond the fake's version, no network.
//!
//! The subject is a race, so most of this suite is about what two callers can do to one worker at the same time, and
//! the concurrency tests use real threads and tasks against a real filesystem: the mutual exclusion here is a
//! no-clobber move and a `flock`, and neither of them can be modelled.

#[cfg(unix)]
use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};

use avl_base::{Backend, Exit, GuestOs, Outcome, Refusal};
#[cfg(unix)]
use avl_host_sys::Captured;
use avl_host_sys::Ctx;
use avl_host_testkit::FakeProbe;
#[cfg(unix)]
use avl_host_testkit::{agent::active_reply, has};
#[cfg(unix)]
use pretty_assertions::assert_eq;
use serde_json::Value;

use super::receipt::receipt_files;
use super::*;
use crate::worker::testing::Fixture;
#[cfg(unix)]
use crate::worker::testing::Notes;
#[cfg(unix)]
use crate::worker::worker::{IdleStopRequest, StopState, read_idle_stop_record};
#[cfg(unix)]
use avl_host_sys::interrupt::{Interrupts, Signal};

mod acquire;
mod release;
#[cfg(unix)]
mod runs;

pub(super) fn ctx() -> Ctx {
    Ctx::background()
}

/// A Tart pool of the named workers, or of the default slots when `workers` is empty. `TART_BIN` points at the fake,
/// seeded with its version: `lease release` runs the version gate before it touches a worker.
///
/// A Windows host has the Docker backend only. There a Docker pool of the two Tart slot names stands in, and the
/// tests that need a Tart worker or a file mode are Unix only.
pub(super) fn pool(workers: &str) -> Fixture {
    #[cfg(unix)]
    let builder = Fixture::builder(GuestOs::Macos);
    #[cfg(windows)]
    let (builder, workers) = (
        Fixture::docker_builder(),
        if workers.is_empty() { "air-macos-1,air-macos-2" } else { workers },
    );
    if workers.is_empty() {
        builder.build()
    } else {
        builder.env("AIR_VM_WORKERS", workers).build()
    }
}

pub(super) fn request(holder: &str, count: u8, exact: bool) -> AcquireRequest {
    AcquireRequest::new(holder, count, exact).expect("a valid request")
}

pub(super) async fn acquire(fixture: &Fixture, holder: &str) -> Result<Outcome, Refusal> {
    command_lease_acquire(&ctx(), &fixture.manager, &request(holder, 1, false)).await
}

fn text(data: &Value, key: &str) -> String {
    data[key].as_str().unwrap_or_else(|| panic!("{key} in {data}")).to_owned()
}

fn lease_file(outcome: &Outcome) -> PathBuf {
    PathBuf::from(text(&outcome.data, "leaseFile"))
}

pub(super) async fn release(fixture: &Fixture, receipt: &Path, probe: &dyn ParkedDaemonProbe) -> Result<Outcome, Refusal> {
    command_lease(&ctx(), &fixture.manager, &LeaseCommand::Release, Some(receipt), probe).await
}

fn code(result: Result<impl std::fmt::Debug, Refusal>) -> String {
    result.expect_err("a refusal").code.into_owned()
}

/// Every guest command exits 0, the console is logged in, and the supervisor's `active` verb answers `run_id` in the
/// slot.
#[cfg(unix)]
fn live_guest(fixture: &Fixture, run_id: &'static str) {
    fixture.guest.answer(move |argv, _| {
        Ok(if has(argv, "active") {
            active_reply(Some(run_id))
        } else if has(argv, "/usr/bin/who") {
            avl_host_testkit::said(crate::worker::testing::CONSOLE_LOGIN)
        } else {
            Captured::default()
        })
    });
}

/// A receipt is written at mode 0600 whatever the umask is: a creation mode is masked, so without the explicit mode a
/// caller under an odd umask would acquire a lease and immediately be unable to use it.
///
/// The umask is process-wide and this suite's tests run on parallel threads, so the test re-runs itself alone in a
/// child process and changes the umask only there.
#[test]
#[cfg(unix)]
fn a_receipt_is_private_whatever_the_umask_is() {
    const CHILD: &str = "AVL_WORKER_UMASK_CHILD";
    if std::env::var_os(CHILD).is_none() {
        let child = std::process::Command::new(std::env::current_exe().unwrap())
            .args([
                "worker::lease::tests::a_receipt_is_private_whatever_the_umask_is",
                "--exact",
                "--test-threads=1",
            ])
            .env(CHILD, "1")
            .output()
            .unwrap();
        let said = String::from_utf8_lossy(&child.stdout);
        assert!(child.status.success(), "the isolated run failed: {said}");
        // A filter that matched nothing would pass too; the child must have run this very test.
        assert!(said.contains("1 passed"), "{said}");
        return;
    }
    let fixture = pool("");
    let lease = fixture.new_lease(fixture.worker(0), "token", "holder");
    for mask in [0o000, 0o077, 0o277] {
        let previous = nix::sys::stat::umask(nix::sys::stat::Mode::from_bits_truncate(mask));
        let written = write_lease_receipt(&fixture.settings, &lease);
        nix::sys::stat::umask(previous);
        let mode = std::fs::metadata(written.unwrap()).unwrap().permissions().mode();
        assert_eq!(mode & 0o7777, 0o600, "umask {mask:03o}");
    }
}
