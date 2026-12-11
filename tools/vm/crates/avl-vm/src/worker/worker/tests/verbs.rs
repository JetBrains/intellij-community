//! The pool verbs and the release gate: a foreign lease, a run in flight, the golden name and Parallels.

use pretty_assertions::assert_eq;

use super::*;

// --- the stop guard ------------------------------------------------------------------------------------------

/// `pool stop` passes no lease, so a leased worker is refused - and the refusal deliberately names no holder, because
/// `status` and `lease show` withhold it from an unauthorized caller too.
#[tokio::test]
async fn stop_refuses_a_worker_leased_by_another_holder() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    let lease = fixture.write_lease(worker, "another-holders-token");

    let refusal = fixture.manager.stop_without_lifecycle_lock(&ctx(), worker, None).await.unwrap_err();
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("worker_leased", Exit::TEMP_FAIL));
    assert!(!refusal.message.contains(&lease.holder), "{}", refusal.message);

    // A receipt for some other lease is not authorization either.
    let other = Lease {
        token: "not-the-same".to_owned(),
        ..lease
    };
    let refusal = fixture
        .manager
        .stop_without_lifecycle_lock(&ctx(), worker, Some(&other))
        .await
        .unwrap_err();
    assert_eq!(refusal.code, "worker_leased");
}

/// The holder's own lease *does* authorize a stop, which is what a checkout switch needs: the readiness gate restarts
/// the worker it is holding when the share set no longer describes the host.
#[tokio::test]
async fn stop_accepts_the_holders_own_lease() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    let lease = fixture.write_lease(worker, "the-holders-own-token");
    // No run process was ever recorded, so there is nothing to stop - which is the answer, not an error.
    assert_eq!(
        fixture
            .manager
            .stop_without_lifecycle_lock(&ctx(), worker, Some(&lease))
            .await
            .unwrap(),
        StopState::AlreadyStopped
    );
}

// --- the run guard -------------------------------------------------------------------------------------------

/// A Tart pool whose first worker the holder leased, with the run `suite-user-run-1` of another live process in
/// flight on it. Answers the fixture, the worker and the lease.
async fn a_worker_with_a_run_in_flight() -> (Fixture, String, Lease) {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0).to_owned();
    let lease = fixture.write_lease(&worker, "the-holders-token");
    fixture.write_run_marker(&lease, "suite-user-run-1", fixture.another_process().await);
    (fixture, worker, lease)
}

/// Asserts that the pool `command` refuses `lease_busy` and names the run in flight.
async fn assert_busy_with_the_run(fixture: &Fixture, command: PoolCommand) {
    let refusal = fixture.run_pool(command).await.unwrap_err();
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("lease_busy", Exit::TEMP_FAIL));
    assert!(refusal.message.contains("has run suite-user-run-1 in flight"), "{refusal}");
}

/// `pool start` and `pool stop` of a worker with a run of another live process in flight refuse `lease_busy` and name
/// the run. They touch nothing.
#[tokio::test]
async fn pool_start_and_stop_refuse_a_worker_with_a_run_in_flight() {
    let (fixture, worker, lease) = a_worker_with_a_run_in_flight().await;
    assert_busy_with_the_run(&fixture, PoolCommand::Start(PoolTarget::Worker(worker.clone()))).await;
    assert_eq!(fixture.fake.calls(), Vec::<String>::new());
    // `pool stop` meets the run guard before the lease guard, so it names the run too. A stop that the holder's own
    // lease authorizes refuses as well.
    assert_busy_with_the_run(&fixture, PoolCommand::Stop(PoolTarget::Worker(worker.clone()))).await;
    let refusal = fixture
        .manager
        .stop_without_lifecycle_lock(&ctx(), &worker, Some(&lease))
        .await
        .unwrap_err();
    assert_eq!(refusal.code, "lease_busy");
    assert_eq!(fixture.fake.calls(), Vec::<String>::new());
}

/// `pool gc` keeps the worker of a run as `leased`. A run holds a lease, and the gc needs no lock of the run to see it.
#[tokio::test]
async fn pool_gc_keeps_the_worker_of_a_run() {
    let (fixture, worker, _) = a_worker_with_a_run_in_flight().await;
    let outcome = fixture.run_pool(PoolCommand::Gc).await.unwrap();
    assert_eq!(outcome.data["kept"][&worker], "leased", "{}", outcome.data);
    assert!(fixture.settings.run_marker_path(&worker).exists());
}

/// The gate of a container-linux run forgets the guest of a new container. It keeps the lease and the run marker,
/// which are the run's, and the reports.
#[tokio::test]
async fn forgetting_a_guest_keeps_the_lease_and_the_run_marker() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    let lease = fixture.write_lease(worker, "the-holders-token");
    fixture.write_run_marker(&lease, "suite-user-run-1", fixture.another_process().await);
    let directory = fixture.settings.worker_dir(worker);
    std::fs::write(directory.join("daemon.json"), "{}").unwrap();
    std::fs::create_dir_all(directory.join("reports/run-1")).unwrap();
    fixture.manager.forget_guest(worker).unwrap();
    assert!(!directory.join("daemon.json").exists());
    for kept in [
        fixture.settings.lease_path(worker),
        fixture.settings.run_marker_path(worker),
        directory.join("reports"),
    ] {
        assert!(kept.exists(), "{} is gone", kept.display());
    }
}

// --- pool commands ---------------------------------------------------------------------------------------------

/// `pool init` is pool-wide, so one leased worker refuses the whole operation rather than initializing the rest.
#[tokio::test]
async fn pool_init_refuses_a_leased_worker() {
    let fixture = Fixture::macos();
    fixture.write_lease(fixture.worker(0), "held");
    let refusal = fixture.run_pool(PoolCommand::Init { golden: None }).await.unwrap_err();
    assert_eq!(refusal.code, "worker_leased");
    assert!(!fixture.fake.saw_call_containing("clone"));
}

/// A named golden is only accepted if it is a name a guest command line can carry unquoted, and the refusal arrives
/// before any hypervisor call.
#[tokio::test]
async fn pool_init_refuses_an_unsafe_golden_name() {
    let fixture = Fixture::macos();
    let refusal = fixture
        .manager
        .pool_init_without_lifecycle_lock(&ctx(), Some("golden; rm -rf /"))
        .await
        .unwrap_err();
    assert_eq!(refusal.code, "unsafe_name");
    assert_eq!(fixture.fake.calls(), Vec::<String>::new());
}

/// `pool gc` removes Tart worker clones and `pool recycle` deletes one to clone it again; a Parallels worker is a VM
/// the operator made, and neither is this controller's business. Both refusals keep their code because a caller
/// branches on it.
#[tokio::test]
async fn pool_gc_and_recycle_are_refused_on_parallels() {
    let root = tempfile::tempdir().unwrap();
    let environment: Vec<(String, String)> = [
        ("HOME", root.path().to_string_lossy().into_owned()),
        ("PATH", std::env::var("PATH").unwrap_or_default()),
        ("AIR_VM_RUNTIME_ROOT", root.path().join("runtime").to_string_lossy().into_owned()),
    ]
    .into_iter()
    .map(|(name, value)| (name.to_owned(), value))
    .collect();
    let settings = load_settings(Backend::Parallels, GuestOs::Macos, &environment, root.path());
    let manager = manager_over(&settings, Runner::new(Vec::new(), Interrupts::detached()), None, builds_nothing());
    // No fake hypervisor and no runtime directories, deliberately: the backend check is the first line of both, so
    // a refusal that needed either would be a refusal arriving too late. `all` is the one target that would otherwise
    // expand to a pool-wide delete.
    for command in [PoolCommand::Gc, PoolCommand::Recycle(PoolTarget::All)] {
        let refusal = manager.pool(&ctx(), command.clone(), None).await.unwrap_err();
        assert_eq!(refusal.code, crate::worker::hypervisor::UNSUPPORTED_CODE, "{command:?}");
    }
    assert!(!root.path().join("runtime").exists());
}

// --- the readiness gates ---------------------------------------------------------------------------------------

/// A stopped Tart worker is refused rather than started: `lease release` handles that case itself, and every other
/// caller of this gate wants a running worker or a refusal naming the repair.
#[tokio::test]
async fn require_release_ready_refuses_a_stopped_tart_worker() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    let refusal = fixture.manager.require_release_ready(&ctx(), worker).await.unwrap_err();
    assert_eq!(refusal.code, "worker_stopped");
    assert!(refusal.message.contains(&format!("pool start {worker}")), "{}", refusal.message);
}

/// A running worker whose guest does not answer is a different refusal, and the code is what a caller uses to tell
/// "the machine is off" from "the machine is up and its agent is not".
#[tokio::test]
async fn require_release_ready_refuses_a_guest_that_does_not_answer() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    fixture.run_as_fake_process(worker).await;
    fixture.guest.fail_everything();
    let refusal = fixture.manager.require_release_ready(&ctx(), worker).await.unwrap_err();
    assert_eq!(refusal.code, "guest_agent_unavailable");
}

/// The release gate resolves the host paths, and the caller is why: `lease release` installs the guest agent next,
/// and an install that has to resolve the host binary asks Bazel about it under the repository path, which the
/// settings refuse to answer before the paths are resolved. The gap stayed invisible until a receipt started
/// recording the checkout that wrote it - and then every release on the host refused `host_paths_unresolved`.
#[tokio::test]
async fn require_release_ready_resolves_the_host_paths() {
    let checkout = tempfile::tempdir().unwrap();
    let repo = avl_host_sys::fs::real_path(checkout.path()).unwrap();
    let git_directory = tempfile::tempdir().unwrap();
    // A fake `git`, so resolving the host paths does not depend on the checkout this suite runs from.
    let git = avl_testkit::fake_executable(
        git_directory.path(),
        "git",
        &format!(
            "case \"$*\" in\n*--show-toplevel*) echo '{}';;\n*--is-inside-work-tree*) echo true;;\nesac\n",
            repo.display()
        ),
    )
    .unwrap();
    let fixture = Fixture::builder(GuestOs::Macos)
        .unresolved_host_paths()
        .env("AIR_VM_HOST_REPO", "")
        .env("AIR_VM_HOST_GIT", &git.to_string_lossy())
        .build();
    fixture.guest.answer(answer_guest(vec![("/usr/bin/who", said(CONSOLE_LOGIN))]));
    let worker = fixture.worker(0);
    fixture.run_as_fake_process(worker).await;
    fixture.settings.host_repo().unwrap_err();

    fixture.manager.require_release_ready(&ctx(), worker).await.unwrap();
    assert_eq!(fixture.settings.host_repo().unwrap(), repo);
}
