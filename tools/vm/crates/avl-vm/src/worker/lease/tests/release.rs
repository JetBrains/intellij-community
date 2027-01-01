//! The show and the release of a lease: a stopped worker, the idle stop, a missing VM and a warm daemon.

use pretty_assertions::assert_eq;

use super::*;
#[cfg(unix)]
use crate::daemon::state::HostState;

// --- show ------------------------------------------------------------------------------------------------------

/// `lease show` tells everyone which workers are busy and tells only the holder who is holding one. The occupancy is
/// not private; the holder's identity is.
#[tokio::test]
async fn show_names_the_holder_only_of_the_callers_own_lease() {
    let fixture = pool("air-macos-1,air-macos-2");
    let held = acquire(&fixture, "the-holder").await.unwrap();
    let worker = text(&held.data, "worker");

    let anonymous = command_lease(&ctx(), &fixture.manager, &LeaseCommand::Show, None, &FakeProbe::default())
        .await
        .unwrap();
    assert!(!anonymous.text.contains("the-holder"), "{}", anonymous.text);
    assert!(anonymous.text.contains(&format!("{worker}: leased")), "{}", anonymous.text);
    assert!(!anonymous.data.to_string().contains("the-holder"), "{}", anonymous.data);
    let authorized = command_lease(
        &ctx(),
        &fixture.manager,
        &LeaseCommand::Show,
        Some(&lease_file(&held)),
        &FakeProbe::default(),
    )
    .await
    .unwrap();
    assert!(authorized.text.contains("holder=the-holder"), "{}", authorized.text);
    let row = authorized.data["workers"]
        .as_array()
        .unwrap()
        .iter()
        .find(|row| row["worker"] == worker.as_str())
        .unwrap();
    assert_eq!(row["holder"], "the-holder");
    assert_eq!(authorized.data["backend"], serde_json::to_value(fixture.settings.backend).unwrap());
}

// --- release ---------------------------------------------------------------------------------------------------

/// A stopped Tart worker is released without being started. Requiring a start here is how a lease outlived its holder
/// on a worker that had crashed, leaving a slot that could be neither used nor freed.
#[cfg(unix)]
#[tokio::test]
async fn releasing_a_stopped_tart_worker_does_not_start_it() {
    let fixture = pool("air-macos-1");
    let held = acquire(&fixture, "agent").await.unwrap();
    let released = release(&fixture, &lease_file(&held), &FakeProbe::default()).await.unwrap();
    assert_eq!(
        released.data,
        serde_json::json!({ "worker": "air-macos-1", "released": true, "workerWasStopped": true })
    );
    assert_eq!(read_lease(&fixture.settings.lease_path("air-macos-1")).unwrap(), None);
    assert_eq!(receipt_files(&fixture.settings), Vec::<PathBuf>::new());
    assert!(!fixture.fake.saw_call_containing("run"));
    // The receipt no longer owns anything, so a second release refuses rather than repeating itself.
    assert_eq!(
        code(release(&fixture, &lease_file(&held), &FakeProbe::default()).await),
        "invalid_lease_file"
    );
}

/// Releases the lease of `held` while the container of air-docker-1 has exited, and asserts that the release names
/// the stopped worker.
async fn release_stopped_container(fixture: &Fixture, held: &Outcome) {
    fixture.fake.answer(avl_testkit::tartfake::Answer::ContainerState, "exited/1\n");
    let released = release(fixture, &lease_file(held), &FakeProbe::default()).await.unwrap();
    assert_eq!(
        released.data,
        serde_json::json!({ "worker": "air-docker-1", "released": true, "workerWasStopped": true })
    );
}

/// The Docker twin: a container that does not run is released without a start and without a guest call, for the
/// Tart reason. A container that crashed must not keep its slot held.
#[tokio::test]
async fn releasing_a_stopped_docker_worker_does_not_start_it() {
    let fixture = Fixture::docker();
    let worker = "air-docker-1";
    let held = acquire(&fixture, "agent").await.unwrap();
    release_stopped_container(&fixture, &held).await;
    assert_eq!(read_lease(&fixture.settings.lease_path(worker)).unwrap(), None);
    assert_eq!(receipt_files(&fixture.settings), Vec::<PathBuf>::new());
    let calls = fixture.fake.calls();
    assert!(
        !calls.iter().any(|call| call.starts_with("start ") || call.starts_with("exec ")),
        "{calls:?}"
    );
    assert_eq!(fixture.guest.lines(), Vec::<String>::new());
}

/// A standalone `lease release` is the first command of its process, and the acquisition resolved no CLI. The release
/// reaches the engine itself, so its `docker inspect` spawns the pinned CLI instead of refusing `hypervisor_unresolved`.
#[cfg(unix)]
#[tokio::test]
async fn a_standalone_docker_release_resolves_the_pinned_cli() {
    let fixture = Fixture::docker_builder().pinned_docker().build();
    let worker = "air-docker-1";
    let held = acquire(&fixture, "agent").await.unwrap();
    let docker = fixture.manager.machine().docker().unwrap();
    assert_eq!(docker.program(), "", "the acquisition resolves no CLI");
    release_stopped_container(&fixture, &held).await;
    assert_ne!(docker.program(), "");
    assert!(fixture.fake.saw_call_containing("inspect --type container --format"));
    assert_eq!(read_lease(&fixture.settings.lease_path(worker)).unwrap(), None);
}

/// A container pool whose one worker runs and is leased, with `AIR_VM_IDLE_STOP` at `seconds`.
#[cfg(unix)]
async fn leased_container_worker(seconds: &str) -> (Fixture, Outcome) {
    let fixture = Fixture::docker_builder()
        .container_engine()
        .env("AIR_VM_IDLE_STOP", seconds)
        .build();
    let worker = fixture.worker(0).to_owned();
    fixture.manager.start_without_lifecycle_lock(&ctx(), &worker).await.unwrap();
    let held = acquire(&fixture, "agent").await.unwrap();
    // The run slot is empty: no daemon and no iteration.
    fixture.guest.answer(|argv, _| {
        Ok(if has(argv, "active") {
            active_reply(None)
        } else {
            Captured::default()
        })
    });
    fixture.fake.forget_calls();
    (fixture, held)
}

/// On the Apple `container` engine a release writes the idle stop record and asks for its detached process, with the
/// nonce of the record. The reply names the deadline. The warm daemon stays, so nothing stops the container yet.
#[cfg(unix)]
#[tokio::test]
async fn a_container_release_schedules_the_idle_stop() {
    let (fixture, held) = leased_container_worker("60").await;
    let worker = fixture.worker(0);
    let released = release(&fixture, &lease_file(&held), &FakeProbe::default()).await.unwrap();
    let record = read_idle_stop_record(&fixture.settings, worker).expect("the idle stop record");
    assert_eq!(released.data["idleStopAt"], Value::from(record.deadline.clone()), "{released:?}");
    assert_eq!(released.text, format!("released={worker}\nidle_stop_at={}", record.deadline));
    let requests = avl_base::sync::lock(&fixture.idle_stops).clone();
    assert_eq!(
        requests,
        [IdleStopRequest {
            worker: worker.to_owned(),
            nonce: record.nonce,
        }]
    );
    assert!(
        !fixture.fake.calls().iter().any(|call| call.starts_with("stop ")),
        "{:#?}",
        fixture.fake.calls()
    );
}

/// `AIR_VM_IDLE_STOP=off` writes no record and starts no process, and `0` stops the worker inside the release.
#[cfg(unix)]
#[tokio::test]
async fn a_container_release_without_a_grace_writes_no_record() {
    let (fixture, held) = leased_container_worker("off").await;
    let worker = fixture.worker(0);
    let released = release(&fixture, &lease_file(&held), &FakeProbe::default()).await.unwrap();
    assert_eq!(released.data, serde_json::json!({ "worker": worker, "released": true }));
    assert_eq!(read_idle_stop_record(&fixture.settings, worker), None);
    assert!(avl_base::sync::lock(&fixture.idle_stops).is_empty());

    let (fixture, held) = leased_container_worker("0").await;
    let worker = fixture.worker(0);
    let released = release(&fixture, &lease_file(&held), &FakeProbe::default()).await.unwrap();
    assert!(released.data["idleStopAt"].is_string(), "{released:?}");
    assert_eq!(read_idle_stop_record(&fixture.settings, worker), None);
    assert!(avl_base::sync::lock(&fixture.idle_stops).is_empty());
    let calls = fixture.fake.calls();
    assert!(calls.contains(&format!("stop -t 10 {worker}")), "{calls:#?}");
}

/// An acquisition removes the record of the last release, so the waiting process finds no record and the new holder
/// keeps a running worker.
#[cfg(unix)]
#[tokio::test]
async fn an_acquisition_removes_the_idle_stop_record() {
    let (fixture, held) = leased_container_worker("60").await;
    let worker = fixture.worker(0);
    release(&fixture, &lease_file(&held), &FakeProbe::default()).await.unwrap();
    assert!(read_idle_stop_record(&fixture.settings, worker).is_some());
    acquire(&fixture, "agent-2").await.unwrap();
    assert_eq!(read_idle_stop_record(&fixture.settings, worker), None);
}

/// A CLI that no `DOCKER_BIN` names and no Bazel resolves is still `docker_missing`, which a caller retries against.
/// The release refuses before it spawns anything, and the lease stays.
#[cfg(unix)]
#[tokio::test]
async fn a_docker_release_without_a_cli_is_docker_missing() {
    let fixture = Fixture::docker_builder().unresolvable_docker().build();
    let worker = "air-docker-1";
    let held = acquire(&fixture, "agent").await.unwrap();
    let refusal = release(&fixture, &lease_file(&held), &FakeProbe::default()).await.unwrap_err();
    assert_eq!(
        (refusal.code.as_ref(), refusal.exit),
        ("docker_missing", Exit::UNAVAILABLE),
        "{refusal:?}"
    );
    assert!(fixture.fake.calls().is_empty(), "{:?}", fixture.fake.calls());
    assert!(read_lease(&fixture.settings.lease_path(worker)).unwrap().is_some());
    assert!(lease_file(&held).exists());
}

/// A release that cannot be completed leaves the lease in place. The worker stays held rather than becoming free while
/// a run may still be using it, which is the whole reason release is a gate and not a delete.
#[cfg(unix)]
#[tokio::test]
async fn a_refused_release_leaves_the_lease_in_place() {
    let fixture = pool("air-macos-1");
    let held = acquire(&fixture, "agent").await.unwrap();
    // A running worker, so the release takes the guest path - and a guest that does not answer, so the gate refuses
    // before anything is unlinked.
    fixture.run_as_fake_process("air-macos-1").await;
    fixture.guest.fail_everything();
    assert_eq!(
        code(release(&fixture, &lease_file(&held), &FakeProbe::default()).await),
        "guest_agent_unavailable"
    );
    assert!(read_lease(&fixture.settings.lease_path("air-macos-1")).unwrap().is_some());
    assert!(lease_file(&held).exists());
}

/// A live `tart run` whose VM Tart does not list holds no guest, so its lease is released without the guest check
/// that could only refuse `guest_agent_unavailable`. The data names the stale process for `pool recycle`.
#[cfg(unix)]
#[tokio::test]
async fn a_release_of_a_worker_whose_vm_is_missing_skips_the_guest() {
    let fixture = pool("air-macos-1");
    let held = acquire(&fixture, "agent").await.unwrap();
    // The quiet listing stays unseeded: Tart lists no `air-macos-1`.
    let stale = fixture.run_stale_tart_process("air-macos-1").await;
    fixture.guest.fail_everything();
    let outcome = release(&fixture, &lease_file(&held), &FakeProbe::default()).await.unwrap();
    assert_eq!(outcome.text, "released=air-macos-1");
    assert_eq!(outcome.data["workerVmMissing"], Value::Bool(true));
    assert_eq!(outcome.data["staleRunProcess"], Value::from(stale.identity.process.pid));
    assert!(read_lease(&fixture.settings.lease_path("air-macos-1")).unwrap().is_none());
    assert!(!lease_file(&held).exists());
    assert!(fixture.guest.lines().is_empty(), "{:?}", fixture.guest.lines());
    // The release ends nothing: the stale process is `pool recycle`'s.
    assert!(
        fixture
            .manager
            .tart()
            .unwrap()
            .process_alive(&ctx(), Some(&stale.identity))
            .await
            .unwrap()
    );
}

/// A VM Tart does list keeps the guest path: the shortcut is for a missing VM only.
#[cfg(unix)]
#[tokio::test]
async fn a_release_of_a_listed_worker_still_asks_the_guest() {
    let fixture = pool("air-macos-1");
    let held = acquire(&fixture, "agent").await.unwrap();
    fixture.fake.answer(avl_testkit::tartfake::Answer::ListQuiet, "air-macos-1\n");
    let _stale = fixture.run_stale_tart_process("air-macos-1").await;
    fixture.guest.fail_everything();
    assert_eq!(
        code(release(&fixture, &lease_file(&held), &FakeProbe::default()).await),
        "guest_agent_unavailable"
    );
    assert!(lease_file(&held).exists());
}

/// A Tart pool of one running worker that the holder `agent` leased, and whose guest supervisor names the run
/// `run-ui-daemon-1` in its slot. Answers the fixture and the outcome of the acquisition.
#[cfg(unix)]
async fn held_with_a_warm_daemon() -> (Fixture, Outcome) {
    let fixture = pool("air-macos-1");
    let held = acquire(&fixture, "agent").await.unwrap();
    fixture.run_as_fake_process("air-macos-1").await;
    live_guest(&fixture, "run-ui-daemon-1");
    (fixture, held)
}

/// The contract a warm lane depends on: the daemon holds the supervisor's run slot for its whole life, so a release
/// that consulted the slot alone could never free a worker with a warm daemon on it. A slot held by this controller's
/// own idle daemon is not an execution, and the worker goes back.
#[cfg(unix)]
#[tokio::test]
async fn a_release_succeeds_while_a_warm_daemon_holds_the_slot() {
    let (fixture, held) = held_with_a_warm_daemon().await;
    let probe = FakeProbe::new(Some("run-ui-daemon-1"), Some("run-ui-daemon-1"));
    let released = release(&fixture, &lease_file(&held), &probe).await.unwrap();
    assert_eq!(released.text, "released=air-macos-1");
    assert_eq!(released.data["released"], true);
    assert!(released.data.get("workerWasStopped").is_none());
    assert_eq!(read_lease(&fixture.settings.lease_path("air-macos-1")).unwrap(), None);
    assert_eq!(receipt_files(&fixture.settings), Vec::<PathBuf>::new());
    // The next holder gets no secret file of this one's runs.
    let removal = format!("/bin/rm -rf -- {}", fixture.settings.vm_run_secrets);
    assert!(
        fixture.guest.lines().iter().any(|line| line.contains(&removal)),
        "{:#?}",
        fixture.guest.lines()
    );
    // The worker has no daemon record, so no later run can take a lane IDE of it.
    assert_ide_gc(&fixture, "--stop-all");
}

/// The next run of the same product takes the live IDE, so a release stops only the IDEs of other products. A record
/// without a product names no IDE to keep.
#[cfg(unix)]
#[tokio::test]
async fn a_release_keeps_the_ide_of_the_product_of_the_last_iteration() {
    for (product, retention) in [("product-1", "--keep-product product-1"), ("", "--stop-all")] {
        let (fixture, held) = held_with_a_warm_daemon().await;
        let daemon = HostState {
            run_id: "run-ui-daemon-1".to_owned(),
            port: 1,
            token: "token".to_owned(),
            worker: "air-macos-1".to_owned(),
            daemon_boot_stamp: "boot".to_owned(),
            launch_digest: "launch".to_owned(),
            last_product_digest: product.to_owned(),
            last_mount_digest: String::new(),
            last_plugins_digest: String::new(),
            agent_digest: String::new(),
        };
        daemon.write(&fixture.settings, "air-macos-1").unwrap();
        let probe = FakeProbe::new(Some("run-ui-daemon-1"), Some("run-ui-daemon-1"));
        release(&fixture, &lease_file(&held), &probe).await.unwrap();
        assert_ide_gc(&fixture, retention);
    }
}

/// Checks that the guest got one `ide-gc`, and that `retention` ends it.
#[cfg(unix)]
fn assert_ide_gc(fixture: &Fixture, retention: &str) {
    let lines = fixture.guest.lines();
    let gcs: Vec<&String> = lines.iter().filter(|line| line.contains("vm-guest-agent ide-gc")).collect();
    assert_eq!(gcs.len(), 1, "{lines:#?}");
    assert!(
        gcs[0].ends_with(&format!("ide-gc --root {}/ide {retention}", fixture.settings.vm_data)),
        "{}",
        gcs[0]
    );
}

/// What the slot still exists to catch. The run marker excludes every run of a live process. The residue is a run of
/// a controller that crashed and left it behind, and the probe answers nothing for it.
#[cfg(unix)]
#[tokio::test]
async fn a_release_is_refused_while_an_iteration_is_in_flight() {
    let (fixture, held) = held_with_a_warm_daemon().await;
    let probe = FakeProbe::new(None, Some("run-ui-daemon-1"));
    let refusal = release(&fixture, &lease_file(&held), &probe).await.unwrap_err();
    assert_eq!(refusal.code, "run_active", "{refusal:?}");
    assert!(refusal.message.contains("run-ui-daemon-1"), "{refusal}");
    assert!(read_lease(&fixture.settings.lease_path("air-macos-1")).unwrap().is_some());
    assert_eq!(receipt_files(&fixture.settings).len(), 1);
}

// --- receipt housekeeping --------------------------------------------------------------------------------------

/// The sweep is token-checked, so it removes the handles to one lease and nothing else - including nothing belonging
/// to another lease, and nothing the user happens to keep in that directory.
#[test]
fn removing_receipts_takes_only_the_ones_for_that_lease() {
    let fixture = pool("air-macos-1,air-macos-2");
    let mine = fixture.new_lease(fixture.worker(0), "my-token", "me");
    let yours = fixture.new_lease(fixture.worker(1), "your-token", "you");
    let same_worker = fixture.new_lease(fixture.worker(0), "an-older-token", "me");
    let mine_path = write_lease_receipt(&fixture.settings, &mine).unwrap();
    let yours_path = write_lease_receipt(&fixture.settings, &yours).unwrap();
    let older_path = write_lease_receipt(&fixture.settings, &same_worker).unwrap();
    let foreign = receipt::receipt_directory(&fixture.settings).join("lease-notes.json");
    std::fs::write(&foreign, "not a receipt").unwrap();

    remove_lease_receipts(&fixture.settings, &mine);
    assert!(!mine_path.exists());
    assert!(yours_path.exists() && older_path.exists() && foreign.exists());
}
