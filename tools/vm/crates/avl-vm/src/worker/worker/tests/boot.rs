//! The start and the boot of a worker, and the share refresh.

use pretty_assertions::assert_eq;

use super::*;

// --- starting --------------------------------------------------------------------------------------------------

/// A run process that dies while the worker is starting is reported with the tail of what it said: `tart run` reports
/// an unusable share, a missing image and the host's VM limit only on its own stderr.
///
/// The guest of a run process that dies never answers, so the start can only end at the exit it observes. A guest that
/// answered would end the start as `Started` whenever the fake `tart run` exits later than the first probe.
#[tokio::test]
async fn a_start_whose_run_process_dies_is_reported_with_its_log_tail() {
    let fixture = Fixture::macos();
    fixture.seal_macos_golden();
    fixture.fake.answer(Answer::RunOutput, "tart: the golden image is not there\n");
    fixture.fake.answer(Answer::RunExit, "1");
    fixture.guest.fail_everything();
    let refusal = fixture
        .manager
        .start_without_lifecycle_lock(&ctx(), fixture.worker(0))
        .await
        .unwrap_err();
    assert_eq!(refusal.code, "tart_exited", "{refusal:?}");
    assert!(refusal.message.contains("the golden image is not there"), "{}", refusal.message);
}

/// A macOS console with no session is polled rather than failed. The guest answers `tart exec` well before its window
/// server has a session, so `console_login_required` means "poll again".
#[tokio::test]
async fn a_console_with_no_session_is_polled_rather_than_failing_the_boot() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    // `who` with no console line is a booted guest nobody has logged into. Every other guest command answers with
    // silence, so nothing beyond the login gate can be what decides this.
    fixture
        .guest
        .answer(answer_guest(vec![("/usr/bin/who", said("admin    ttys000\n"))]));
    let ready = fixture.manager.finish_tart_start(&ctx(), tart(&fixture), worker).await.unwrap();
    assert!(!ready, "no Aqua session yet is not a finished boot either");
    // Nothing past the gate ran: the storage grow and the parity check both drive the guest.
    for argv in fixture.guest.lines() {
        assert!(argv.contains("/usr/bin/who"), "{argv}");
    }
}

/// A boot builds the outputs it installs into a guest **before the slot is cloned**. `pool start` and `pool recycle`
/// run no lane build, so they installed whatever the output base already held - and a cold clone answered a boot verb
/// with `exited with 64: Usage:`. The order is the assertion.
#[tokio::test]
async fn a_boot_builds_the_guest_outputs_before_it_clones_the_slot() {
    let calls_when_built: Arc<Mutex<Option<Vec<String>>>> = Arc::default();
    let recorded = Arc::clone(&calls_when_built);
    // The build hook reads the fake's call log, which lives beside the fake; the fixture is not built yet, so the
    // hook finds the log through a slot filled in below.
    let log: Arc<Mutex<Option<avl_testkit::tartfake::Fake>>> = Arc::default();
    let log_for_hook = Arc::clone(&log);
    let fixture = Fixture::builder(GuestOs::Macos)
        .build_boot(Arc::new(move |_ctx| {
            let calls = log_for_hook.lock().unwrap().as_ref().map(avl_testkit::tartfake::Fake::calls);
            *recorded.lock().unwrap() = calls;
            async { Ok(()) }.boxed()
        }))
        .build();
    *log.lock().unwrap() = Some(fixture.fake.clone());
    fixture.make_macos_bootable();
    fixture.fake.answer(Answer::RunSleeps, "yes");
    let _reaper = fixture.kill_run_processes_on_drop();

    fixture
        .manager
        .start_without_lifecycle_lock(&ctx(), fixture.worker(0))
        .await
        .unwrap();
    let before_build = calls_when_built
        .lock()
        .unwrap()
        .clone()
        .expect("a boot installed the guest agent without building it");
    // The version gate asks `tart --version` first, which is a probe rather than a change to a slot. What must not
    // have happened yet is a clone.
    assert!(!before_build.iter().any(|call| call.contains("clone")), "{before_build:?}");
    assert!(fixture.fake.saw_call_containing("clone"));
}

/// A boot build that failed stops the boot there, and nothing is cloned: a worker materialized against bytes this
/// checkout could not produce is a worker whose every verb is a guess.
#[tokio::test]
async fn a_boot_that_cannot_build_its_guest_outputs_clones_nothing() {
    let fixture = Fixture::builder(GuestOs::Macos)
        .build_boot(Arc::new(|_ctx| {
            async { Err(Refusal::new("host_build_failed", Exit::FAILURE, "bazel build exited with 1")) }.boxed()
        }))
        .build();
    let refusal = fixture
        .manager
        .start_without_lifecycle_lock(&ctx(), fixture.worker(0))
        .await
        .unwrap_err();
    assert_eq!(refusal.code, "host_build_failed");
    assert!(!fixture.fake.saw_call_containing("clone"));
}

/// The whole start sequence over a live run process: the slot is cloned, the process is spawned detached and
/// identified, the guest is provisioned, and the worker is reported as started rather than as already running.
#[tokio::test]
async fn a_start_spawns_identifies_and_provisions() {
    let fixture = Fixture::macos();
    fixture.make_macos_bootable();
    let worker = fixture.worker(0);
    fixture.fake.answer(Answer::RunSleeps, "yes");
    let _reaper = fixture.kill_run_processes_on_drop();

    assert_eq!(
        fixture.manager.start_without_lifecycle_lock(&ctx(), worker).await.unwrap(),
        StartState::Started
    );
    let identity = tart(&fixture)
        .read_process_identity(worker)
        .expect("a started worker leaves an identifiable run process behind");
    assert!(
        identity.process.process_command.contains("run"),
        "{}",
        identity.process.process_command
    );
    // Its own session, so the terminal's Ctrl-C and the controller's exit leave it running.
    assert_eq!(
        nix::unistd::getsid(Some(nix::unistd::Pid::from_raw(identity.process.pid))).ok(),
        Some(nix::unistd::Pid::from_raw(identity.process.pid))
    );
    let calls = fixture.fake.calls();
    let run = calls
        .iter()
        .find(|call| call.starts_with("run "))
        .expect("the run process was spawned");
    assert!(run.contains("--no-graphics") && run.ends_with(worker), "{run}");

    // Every step is asserted, and **the order**, not the set: the console login, the TCC check, the worker storage,
    // the parity script, and then the SSH host key of the readiness.
    let argvs = fixture.guest.lines();
    let mut at = 0;
    for step in [
        "/usr/bin/who",
        "/usr/bin/sqlite3",
        "air-init-worker-storage",
        "/bin/sh ",
        "air-ensure-ssh-host-keys",
    ] {
        at = find_step(&argvs, step, at);
    }

    // A second start over the same live process is `already-running`, and spawns nothing. Tart lists the VM the first
    // start cloned; a run process whose VM is not listed is an orphan the start ends first.
    fixture.fake.answer(Answer::ListQuiet, format!("{worker}\n"));
    let after = start_again(&fixture, worker).await;
    assert!(
        !after.iter().any(|call| call.starts_with("run ")),
        "a live worker must not be spawned a second time"
    );
}

/// A boot whose guest never answered says so by name, and does not say `boot_timeout`: `tart exec` *is* the guest
/// agent, so this is the only place a missing `tart-guest-agent` can be named.
#[tokio::test]
async fn a_boot_whose_guest_never_answered_names_the_guest_agent() {
    let fixture = Fixture::builder(GuestOs::Macos).env("AIR_VM_BOOT_TIMEOUT", "1").build();
    fixture.seal_macos_golden();
    let worker = fixture.worker(0);
    fixture.fake.answer(Answer::RunSleeps, "yes");
    let _reaper = fixture.kill_run_processes_on_drop();
    // What an image with no guest agent looks like from the host: the run process is alive and `tart exec` never
    // lands anywhere.
    fixture.guest.fail_everything();

    let refusal = fixture.manager.start_without_lifecycle_lock(&ctx(), worker).await.unwrap_err();
    assert_eq!(refusal.code, "guest_agent_never_answered", "{refusal:?}");
    // The requirement, the service that supplies it, and the knob that raises the budget: sixty seconds of silence
    // does not *prove* an image has no agent.
    for fragment in [worker, "tart-guest-agent", "tart exec", "AIR_VM_BOOT_TIMEOUT"] {
        assert!(refusal.message.contains(fragment), "{fragment}: {refusal}");
    }
}

/// `boot_timeout` keeps its name for the boot that ran out of budget *after* its guest had spoken, and the two refusals
/// are one function's two arms.
#[test]
fn the_two_boot_timeouts_are_the_one_discriminator() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    let stalled = fixture.manager.boot_timed_out(worker, true);
    assert_eq!(stalled.code, "boot_timeout");
    assert!(!stalled.message.contains("tart-guest-agent"), "{stalled}");
    let silent = fixture.manager.boot_timed_out(worker, false);
    assert_eq!(silent.code, "guest_agent_never_answered");
}

/// The share refresh remounts on Tart. The Docker twin, which only settles, is in the Docker lifecycle suite.
#[tokio::test]
async fn the_share_refresh_remounts_on_tart() {
    let tart = Fixture::macos();
    tart.manager.refresh_shares(&ctx(), tart.worker(0)).await.unwrap();
    assert!(
        tart.guest.lines().iter().any(|line| line.contains("remount-shares.sh")),
        "{:#?}",
        tart.guest.lines()
    );
}
