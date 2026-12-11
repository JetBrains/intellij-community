//! The pool-wide start and stop, and a stale run process.

use pretty_assertions::assert_eq;

use super::*;

// --- pool start all and pool stop all -------------------------------------------------------------------------

/// `pool stop all` stops the workers which it can and then refuses. It names each worker that it left alone, and why.
/// It exits temporary, because a lease was the one thing in its way. A named worker keeps its own refusal.
#[tokio::test]
async fn stop_all_stops_what_it_can_and_names_the_rest() {
    let fixture = Fixture::builder(GuestOs::Macos).env("AIR_VM_MAX_WORKERS", "3").build();
    let [leased, running, stopped] = [0, 1, 2].map(|index| fixture.worker(index).to_owned());
    fixture.write_lease(&leased, "another-holders-token");
    // Tart lists no VM for this run process, so the stop ends the process itself.
    let stale = fixture.run_stale_tart_process(&running).await;

    let refusal = incomplete(&fixture, PoolCommand::Stop(PoolTarget::All), "stop_incomplete").await;
    assert_eq!(
        refusal.message,
        format!("stopped {running},{stopped}; not stopped: {leased} (worker_leased)")
    );
    let details = refusal.details().expect("the per-worker outcome");
    assert_eq!(
        (&details["backend"], &details["action"], &details["target"]),
        (&serde_json::json!("tart"), &serde_json::json!("stop"), &serde_json::json!("all"))
    );
    assert_eq!(
        details["workers"],
        serde_json::json!({ running.as_str(): "stopped", stopped.as_str(): "already-stopped" })
    );
    assert_refused_only_the_leased(&details, &leased);
    assert!(!tart(&fixture).process_alive(&ctx(), Some(&stale.identity)).await.unwrap());
    assert!(fixture.settings.lease_path(&leased).exists());

    let refusal = fixture
        .run_pool(PoolCommand::Stop(PoolTarget::Worker(leased.clone())))
        .await
        .unwrap_err();
    assert_eq!(
        (refusal.code.as_ref(), refusal.exit),
        ("worker_leased", Exit::TEMP_FAIL),
        "{refusal:?}"
    );
    assert!(refusal.message.contains(&format!("pool stop {leased}")), "{refusal}");
}

/// A worker whose stop fails makes `stop_incomplete` a failure. A retry does not mend a broken worker, so a lease on
/// another worker does not make the answer temporary.
#[tokio::test]
async fn stop_all_that_cannot_stop_a_worker_fails() {
    let fixture = Fixture::macos();
    let [leased, broken] = [0, 1].map(|index| fixture.worker(index).to_owned());
    fixture.write_lease(&leased, "another-holders-token");
    // A live run process of the fake table for a VM that Tart lists, and a `tart` that refuses every verb but the
    // listings.
    fixture.fake.answer(Answer::ListQuiet, format!("{broken}\n"));
    fixture.run_as_fake_process(&broken).await;
    fixture.fake.answer(Answer::Exit, "1");

    let refusal = fixture.run_pool(PoolCommand::Stop(PoolTarget::All)).await.unwrap_err();
    assert_eq!(
        (refusal.code.as_ref(), refusal.exit),
        ("stop_incomplete", Exit::FAILURE),
        "{refusal:?}"
    );
    assert_eq!(
        refusal.message,
        format!("stopped (none); not stopped: {leased} (worker_leased), {broken} (subprocess_failed)")
    );
    let details = refusal.details().expect("the per-worker outcome");
    assert_eq!(details["workers"], serde_json::json!({}));
    assert_eq!(details["refused"][&broken]["code"], "subprocess_failed");
    assert!(fixture.settings.pid_path(&broken).exists());
}

/// A run of another live process on one worker, and another operation that holds the lifecycle lock of the other
/// worker, are both named `lease_busy`. Both go away without help, so `start_incomplete` and `stop_incomplete` exit
/// temporary. Neither verb reaches Tart.
#[tokio::test]
async fn start_all_and_stop_all_name_a_busy_worker_lease_busy() {
    let fixture = Fixture::macos();
    let [running, locked] = [0, 1].map(|index| fixture.worker(index).to_owned());
    let lease = fixture.write_lease(&running, "the-holders-token");
    fixture.write_run_marker(&lease, "suite-user-run-1", fixture.another_process().await);
    fixture.manager.prepare_runtime_dirs().unwrap();
    let _held = fixture
        .manager
        .locks()
        .acquire(&ctx(), &fixture.manager.lifecycle_lock_path(&locked), "pool-start", "busy")
        .await
        .unwrap();

    for (command, code, word) in [
        (PoolCommand::Start(PoolTarget::All), "start_incomplete", "started"),
        (PoolCommand::Stop(PoolTarget::All), "stop_incomplete", "stopped"),
    ] {
        let refusal = fixture.run_pool(command).await.unwrap_err();
        assert_eq!((refusal.code.as_ref(), refusal.exit), (code, Exit::TEMP_FAIL), "{refusal:?}");
        assert_eq!(
            refusal.message,
            format!("{word} (none); not {word}: {running} (lease_busy), {locked} (lease_busy)")
        );
        let details = refusal.details().expect("the per-worker outcome");
        let message = |worker: &str| details["refused"][worker]["message"].as_str().unwrap_or_default().to_owned();
        assert!(message(&running).contains("has run suite-user-run-1 in flight"), "{details}");
        assert!(message(&locked).contains("another lifecycle operation"), "{details}");
        assert_eq!(details["workers"], serde_json::json!({}));
    }
    assert_eq!(fixture.fake.calls(), Vec::<String>::new());
}

// --- a run process whose VM is gone ---------------------------------------------------------------------------

/// `tart stop` finds a VM by name, so it cannot reach a `tart run` whose VM directory is gone: the stop signals the
/// recorded process itself, and removes its record. Seen live on 2026-09-27, a peer checkout's run on unlinked disks.
#[tokio::test]
async fn stop_ends_a_run_process_whose_vm_tart_no_longer_lists() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    // The quiet listing stays unseeded: Tart lists no VM named `worker`.
    let stale = fixture.run_stale_tart_process(worker).await;
    let before = fixture.fake.calls().len();
    assert_eq!(
        fixture.manager.stop_without_lifecycle_lock(&ctx(), worker, None).await.unwrap(),
        StopState::Stopped
    );
    assert!(!tart(&fixture).process_alive(&ctx(), Some(&stale.identity)).await.unwrap());
    assert!(!fixture.settings.pid_path(worker).exists());
    let calls = &fixture.fake.calls()[before..];
    assert!(!calls.iter().any(|call| call.starts_with("stop ")), "{calls:?}");
}

/// Asserts that `calls` clone the slot and spawn a run process after the clone, and that the recorded run process of
/// `worker` is not the `stale` one.
fn assert_a_new_run_after_the_clone(fixture: &Fixture, worker: &str, calls: &[String], stale: &StaleRun) {
    let cloned = calls.iter().position(|call| call.starts_with("clone "));
    // The last `run`: the stale one records itself whenever its process gets to it.
    let spawned = calls.iter().rposition(|call| call.starts_with("run "));
    assert!(
        matches!((cloned, spawned), (Some(cloned), Some(spawned)) if spawned > cloned),
        "{calls:#?}"
    );
    let identity = tart(fixture).read_process_identity(worker).unwrap();
    assert_ne!(identity.process.pid, stale.identity.process.pid);
}

/// A start over such a process ends it before the clone and boots a new one, rather than cloning a VM nobody boots
/// and waiting out the boot budget.
#[tokio::test]
async fn a_lazy_start_ends_a_stale_run_process_before_cloning() {
    let fixture = Fixture::macos();
    fixture.make_macos_bootable();
    let worker = fixture.worker(0);
    let _reaper = fixture.kill_run_processes_on_drop();
    let stale = fixture.run_stale_tart_process(worker).await;
    let before = fixture.fake.calls().len();
    assert_eq!(
        fixture.manager.start_without_lifecycle_lock(&ctx(), worker).await.unwrap(),
        StartState::Started
    );
    assert!(!tart(&fixture).process_alive(&ctx(), Some(&stale.identity)).await.unwrap());
    let calls = &fixture.fake.calls()[before..];
    assert_a_new_run_after_the_clone(&fixture, worker, calls, &stale);
}

/// The repair after a missing-VM release: `pool recycle` ends the stale process, deletes nothing Tart does not list,
/// clones the slot again and boots it.
#[tokio::test]
async fn recycle_after_a_missing_vm_release_stops_the_stale_run_process_and_clones_again() {
    let fixture = Fixture::macos();
    fixture.make_macos_bootable();
    let worker = fixture.worker(0).to_owned();
    let _reaper = fixture.kill_run_processes_on_drop();
    let stale = fixture.run_stale_tart_process(&worker).await;
    fixture
        .run_pool(PoolCommand::Recycle(PoolTarget::Worker(worker.clone())))
        .await
        .unwrap();
    assert!(!tart(&fixture).process_alive(&ctx(), Some(&stale.identity)).await.unwrap());
    let calls = fixture.fake.calls();
    assert!(!calls.iter().any(|call| call.starts_with("stop ")), "{calls:#?}");
    assert!(!calls.iter().any(|call| call.starts_with("delete ")), "{calls:#?}");
    assert_a_new_run_after_the_clone(&fixture, &worker, &calls, &stale);
}
