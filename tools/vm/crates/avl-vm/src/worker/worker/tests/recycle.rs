//! The recycle of a worker and of the pool.

use pretty_assertions::assert_eq;

use super::*;

// --- pool recycle ----------------------------------------------------------------------------------------------

/// A recycle is a stop that does not give the worker back, so it refuses another session's worker exactly as `pool
/// stop` does - and names the way past it. Nothing is deleted for a worker that was refused.
#[tokio::test]
async fn recycle_refuses_a_leased_worker_and_deletes_nothing() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0).to_owned();
    fixture.fake.answer(Answer::ListQuiet, format!("{worker}\n"));
    let lease = fixture.write_lease(&worker, "another-holders-token");

    let refusal = fixture
        .run_pool(PoolCommand::Recycle(PoolTarget::Worker(worker.clone())))
        .await
        .unwrap_err();
    assert_eq!(refusal.code, "worker_leased", "{refusal:?}");
    assert!(refusal.message.contains("lease release"), "{refusal}");
    assert!(refusal.message.contains(&format!("pool recycle {worker}")), "{refusal}");
    assert!(refusal.message.contains("`--lease-file FILE pool recycle"), "{refusal}");
    assert!(!refusal.message.contains(&lease.holder), "{refusal}");
    assert!(!fixture.fake.saw_call_containing("delete"));
    // The lease itself is untouched: a refused recycle leaves the slot exactly as it was found.
    assert_eq!(read_lease(&fixture.settings.lease_path(&worker)).unwrap(), Some(lease));
}

/// A pool whose boot build empties the quiet listing of the fake `tart`. The fake `tart delete` keeps a listed VM
/// listed, so without this a recycle finds the deleted clone again and refuses its missing provenance.
fn unlisting_pool(workers: usize) -> Fixture {
    let log: Arc<Mutex<Option<avl_testkit::tartfake::Fake>>> = Arc::default();
    let log_for_hook = Arc::clone(&log);
    let fixture = Fixture::builder(GuestOs::Macos)
        .env("AIR_VM_MAX_WORKERS", &workers.to_string())
        .build_boot(Arc::new(move |_ctx| {
            if let Some(fake) = log_for_hook.lock().unwrap().as_ref() {
                fake.answer(Answer::ListQuiet, "");
            }
            async { Ok(()) }.boxed()
        }))
        .build();
    *log.lock().unwrap() = Some(fixture.fake.clone());
    fixture.make_macos_bootable();
    fixture
}

/// The whole repair over a materialized slot: the VM is deleted, every host record that described its guest goes with
/// it, the worker is booted and provisioned again - and the lifecycle lock file this operation holds survives,
/// because a `flock` binds to an inode and unlinking it would let a contender lock a fresh file at the same path.
#[tokio::test]
async fn recycle_deletes_the_guests_records_and_keeps_the_lifecycle_lock() {
    let fixture = unlisting_pool(2);
    let worker = fixture.worker(0).to_owned();
    fixture.fake.answer(Answer::ListQuiet, format!("{worker}\n"));
    fixture.fake.answer(Answer::RunSleeps, "yes");
    let _reaper = fixture.kill_run_processes_on_drop();

    // Everything a used worker leaves behind, including a directory. The boot at the end of the recycle writes the
    // parity receipt again, so for it what is shown is that the deleted guest's copy is not the one left behind. A
    // macOS boot installs no agent: a lease or a run installs it.
    let directory = fixture.settings.worker_dir(&worker);
    let stale = ["daemon.json", "suspended.json", "guest-agent.json"];
    let rewritten = ["guest-init.json"];
    for name in stale.iter().chain(&rewritten) {
        std::fs::write(directory.join(name), "{}").unwrap();
    }
    std::fs::create_dir_all(directory.join("reports/run-1")).unwrap();

    let outcome = fixture
        .run_pool(PoolCommand::Recycle(PoolTarget::Worker(worker.clone())))
        .await
        .unwrap();
    let calls = fixture.fake.calls();
    let deleted = calls.iter().position(|call| *call == format!("delete {worker}"));
    let spawned = calls.iter().position(|call| call.starts_with("run "));
    assert!(
        matches!((deleted, spawned), (Some(deleted), Some(spawned)) if spawned > deleted),
        "the clone must be deleted and then booted again: {calls:#?}"
    );
    for name in stale.iter().chain(&["reports"]) {
        assert!(
            !directory.join(name).exists(),
            "{name} described the deleted guest and must not outlive it"
        );
    }
    for name in rewritten {
        let content =
            std::fs::read_to_string(directory.join(name)).unwrap_or_else(|error| panic!("a provisioned worker must carry {name}: {error}"));
        assert!(
            content != "{}" && content.contains(&format!("\"worker\":\"{worker}\"")),
            "{name} must be the new guest's, not the deleted one's: {content}"
        );
    }
    assert!(fixture.manager.lifecycle_lock_path(&worker).exists());
    // The worker is running again, not merely deleted: the pid receipt is the new run process's.
    assert!(tart(&fixture).read_process_identity(&worker).is_some());
    assert_eq!(outcome.data["recycled"], serde_json::json!([worker]));
    assert_eq!(outcome.data["refused"], serde_json::json!({}));
    assert_eq!(outcome.data["action"], "recycle");
}

/// Asserts that `pool recycle` of `worker` refuses `subprocess_failed`, the refusal of a `tart` verb that failed.
async fn assert_recycle_fails_in_tart(fixture: &Fixture, worker: &str) {
    let refusal = fixture
        .run_pool(PoolCommand::Recycle(PoolTarget::Worker(worker.to_owned())))
        .await
        .unwrap_err();
    assert_eq!(refusal.code, "subprocess_failed", "{refusal:?}");
}

/// A stop that fails ends the recycle before anything is destroyed: a worker whose run process cannot be brought down
/// still has a VM and its records when the refusal arrives.
#[tokio::test]
async fn recycle_that_cannot_stop_the_worker_deletes_nothing() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0).to_owned();
    fixture.fake.answer(Answer::ListQuiet, format!("{worker}\n"));
    // A live run process of the fake table, and a `tart` that refuses every verb but the listings.
    fixture.run_as_fake_process(&worker).await;
    fixture.fake.answer(Answer::Exit, "1");

    assert_recycle_fails_in_tart(&fixture, &worker).await;
    assert!(!fixture.fake.saw_call_containing("delete"));
    assert!(fixture.settings.pid_path(&worker).exists());
}

/// A clone that fails leaves the slot with no VM and no records rather than half of either, and the refusal is the
/// hypervisor's own - which is what carries what `tart` said.
#[tokio::test]
async fn recycle_leaves_no_half_state_when_the_clone_fails() {
    let fixture = Fixture::macos();
    fixture.seal_macos_golden();
    let worker = fixture.worker(0).to_owned();
    // The slot has no VM, so the delete is a no-op and the clone is the first verb that can fail.
    fixture.fake.answer(Answer::Exit, "1");
    assert_recycle_fails_in_tart(&fixture, &worker).await;
    assert!(fixture.fake.saw_call_containing(&format!("clone {}", fixture.settings.golden_vm)));
    assert!(!fixture.fake.calls().iter().any(|call| call.starts_with("run ")));
    assert!(!fixture.settings.pid_path(&worker).exists());
}

/// `recycle all` repairs what it can and then refuses, naming every worker it left alone and why: its job is a usable
/// pool. It exits temporary here because the one thing in its way - a lease - goes away on its own; a worker that is
/// actually broken makes it a failure.
#[tokio::test]
async fn recycle_all_recycles_what_it_can_and_names_the_rest() {
    let fixture = unlisting_pool(3);
    let [leased, materialized, virgin] = [0, 1, 2].map(|index| fixture.worker(index).to_owned());
    fixture.fake.answer(Answer::ListQuiet, format!("{materialized}\n"));
    fixture.fake.answer(Answer::RunSleeps, "yes");
    let _reaper = fixture.kill_run_processes_on_drop();
    fixture.write_lease(&leased, "another-holders-token");

    let refusal = incomplete(&fixture, PoolCommand::Recycle(PoolTarget::All), "recycle_incomplete").await;
    let details = refusal.details().expect("the per-worker outcome");
    assert_eq!(details["recycled"], serde_json::json!([materialized, virgin]));
    assert_refused_only_the_leased(&details, &leased);
    assert!(
        refusal.message.contains(&format!("not recycled: {leased} (worker_leased)")),
        "{}",
        refusal.message
    );
    // The leased worker keeps its VM; the materialized one loses it; the never-cloned one gets one.
    assert!(!fixture.fake.saw_call_containing(&format!("delete {leased}")));
    assert!(fixture.fake.saw_call_containing(&format!("delete {materialized}")));
    assert!(
        fixture
            .fake
            .saw_call_containing(&format!("clone {} {virgin}", fixture.settings.golden_vm))
    );

    // A refusal that does not go away on its own makes the aggregate a failure.
    let broken = Fixture::builder(GuestOs::Macos).build();
    broken.fake.answer(Answer::Exit, "1");
    let refusal = broken.run_pool(PoolCommand::Recycle(PoolTarget::All)).await.unwrap_err();
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("recycle_incomplete", Exit::FAILURE));
}

/// A name this pool does not contain is refused before anything reaches for that worker's directory: the lifecycle
/// lock lives in it, and opening a lock path under a name nobody owns is how a recycle would operate on another
/// pool's VM.
#[tokio::test]
async fn recycle_refuses_a_worker_this_pool_does_not_contain() {
    let fixture = Fixture::macos();
    let refusal = fixture
        .run_pool(PoolCommand::Recycle(PoolTarget::Worker("air-docker-1".to_owned())))
        .await
        .unwrap_err();
    assert_eq!(refusal.code, "unknown_worker", "{refusal:?}");
    assert_eq!(fixture.fake.calls(), ["--version"]);
    assert!(!Path::new(&fixture.settings.worker_dir("air-docker-1")).exists());
}
