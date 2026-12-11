//! An interrupt of a stop, a spend, a boot and a pool-wide verb.

use pretty_assertions::assert_eq;

use super::*;

// --- an interrupt --------------------------------------------------------------------------------------------

/// A manager over the fixture's pool whose children register with `interrupts`, the way `vm` main wires one.
///
/// No stop grace runs out in a test. A process of the fake table never exits, so only the interrupt ends the wait of
/// a stop for it, and a busy host cannot make the wait time out before the interrupt lands.
fn interruptible(fixture: &Fixture, interrupts: &Interrupts) -> Manager {
    let mut manager = manager_over(
        &fixture.settings,
        fixture.runner_with(interrupts),
        Some(fixture.guest.factory()),
        builds_nothing(),
    );
    manager.timings.stop_grace = Duration::from_hours(1);
    manager
}

/// An [`interruptible`] manager of `fixture`, the interrupt service of its children, and the task that delivers the
/// operator's Ctrl-C to that service once `ready` holds.
fn interrupted_when(fixture: &Fixture, ready: impl Fn() -> bool + Send + 'static) -> (Interrupts, Manager, tokio::task::JoinHandle<()>) {
    let interrupts = Interrupts::detached();
    let manager = interruptible(fixture, &interrupts);
    let service = interrupts.clone();
    let interrupter = tokio::spawn(async move {
        while !ready() {
            tokio::time::sleep(Duration::from_millis(5)).await;
        }
        service.deliver(avl_host_sys::interrupt::Signal::Interrupt);
    });
    (interrupts, manager, interrupter)
}

/// [`interrupted_when`] the fake hypervisor saw the first `tart stop`.
fn interrupted_at_the_stop(fixture: &Fixture) -> (Interrupts, Manager, tokio::task::JoinHandle<()>) {
    let fake = fixture.fake.clone();
    interrupted_when(fixture, move || fake.saw_call_containing("stop "))
}

/// [`interrupted_when`] the run process of `worker` recorded its pid.
fn interrupted_once_running(fixture: &Fixture, worker: &str) -> (Interrupts, Manager, tokio::task::JoinHandle<()>) {
    let pid_path = fixture.settings.pid_path(worker);
    interrupted_when(fixture, move || pid_path.exists())
}

/// Ctrl-C during a stop keeps the run process record. The run process lives in its own session, so the interrupt
/// does not reach it; a stop that removed the record after an interrupted wait would leave a running VM that the
/// next stop answers as already stopped and the next start boots a second time.
#[tokio::test]
async fn an_interrupted_stop_keeps_the_run_process_record() {
    // With the suspendable device set off, `pool stop` runs `tart stop` and not `tart suspend`.
    let fixture = Fixture::builder(GuestOs::Macos).env("AIR_VM_SUSPENDABLE", "0").build();
    let worker = fixture.worker(0);
    // A process of the fake table stands in for the run process, and `tart stop` does not end it: the wait is still
    // polling when the interrupt lands, or the interrupt reaches `tart stop` itself.
    let identity = fixture.run_as_fake_process(worker).await;
    let (interrupts, manager, interrupter) = interrupted_at_the_stop(&fixture);

    let ctx = interrupts.context();
    let refusal = manager.stop_without_lifecycle_lock(&ctx, worker, None).await.unwrap_err();
    interrupter.await.unwrap();
    assert_eq!(refusal.code, "worker_interrupted", "{refusal:?}");
    assert!(refusal.message.contains("SIGINT"), "{refusal}");
    let tart = manager.tart().expect("a Tart pool");
    assert_eq!(tart.read_process_identity(worker), Some(identity.clone()));
    // What the stop used to decide from: after the interrupt, a live process still reads as alive.
    assert!(tart.process_alive(&ctx, Some(&identity)).await.unwrap());
}

/// Ctrl-C while an incompatible suspended state is being spent keeps both records. The resumed run process is still
/// up, so removing the pid receipt would strand it, and the `tart stop` that would have ended it is not attempted.
#[tokio::test]
async fn an_interrupted_spend_of_a_suspended_state_keeps_its_records() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    fixture.fake.answer(Answer::RunSleeps, "yes");
    fixture.fake.answer(
        Answer::ListJson,
        format!(r#"[{{"Name":"{worker}","Disk":200,"State":"suspended"}}]"#),
    );
    // A guest that never answers keeps the spend polling until the interrupt.
    fixture.guest.fail_everything();
    let _reaper = fixture.kill_run_processes_on_drop();
    let argv = fixture.manager.tart_run_argv(worker).unwrap();
    let mut recorded = argv.clone();
    recorded.insert(2, "--suspendable-with-another-share".to_owned());
    let record = SuspendedState {
        schema_version: SCHEMA_VERSION,
        worker: worker.to_owned(),
        run_argv: recorded,
    };
    std::fs::write(fixture.settings.suspended_state_path(worker), serde_json::to_vec(&record).unwrap()).unwrap();
    let (interrupts, manager, interrupter) = interrupted_once_running(&fixture, worker);

    let refusal = manager
        .discard_incompatible_suspended_state(&interrupts.context(), manager.tart().expect("a Tart pool"), worker, &argv)
        .await
        .unwrap_err();
    interrupter.await.unwrap();
    assert_eq!(refusal.code, "worker_interrupted", "{refusal:?}");
    let identity = tart(&fixture)
        .read_process_identity(worker)
        .expect("the resumed run process is still recorded");
    assert!(
        tart(&fixture).process_alive(&ctx(), Some(&identity)).await.unwrap(),
        "the resumed run process is still running"
    );
    assert_eq!(fixture.manager.read_suspended_state(worker), Some(record));
    assert!(!fixture.fake.saw_call_containing("stop "), "{:?}", fixture.fake.calls());
}

/// Ctrl-C during the boot poll is the interrupt, not `tart_exited`: the run process is still running, and the old
/// answer sent the operator to a Tart log that says nothing went wrong.
#[tokio::test]
async fn an_interrupted_boot_is_not_reported_as_tart_exiting() {
    let fixture = Fixture::macos();
    fixture.seal_macos_golden();
    let worker = fixture.worker(0);
    fixture.fake.answer(Answer::RunSleeps, "yes");
    fixture.guest.fail_everything();
    let _reaper = fixture.kill_run_processes_on_drop();
    let (interrupts, manager, interrupter) = interrupted_once_running(&fixture, worker);

    let refusal = manager
        .start_without_lifecycle_lock(&interrupts.context(), worker)
        .await
        .unwrap_err();
    interrupter.await.unwrap();
    assert_eq!(refusal.code, "worker_interrupted", "{refusal:?}");
    assert!(tart(&fixture).read_process_identity(worker).is_some());
}

/// Ctrl-C ends `pool stop all` and `pool recycle all` at once, and the refusal of the interrupt is the answer. The
/// verb leaves the next worker as it is, because the runner would ask each new child of that worker to stop at once.
#[tokio::test]
async fn an_interrupt_ends_a_pool_wide_verb_at_once() {
    for command in [PoolCommand::Stop(PoolTarget::All), PoolCommand::Recycle(PoolTarget::All)] {
        // With the suspendable device set off, a stop runs `tart stop` and not `tart suspend`.
        let fixture = Fixture::builder(GuestOs::Macos).env("AIR_VM_SUSPENDABLE", "0").build();
        let [first, second] = [0, 1].map(|index| fixture.worker(index).to_owned());
        // Processes of the fake table stand in for the run processes, and `tart stop` ends neither of them. The wait
        // for the first one is still polling when the interrupt lands.
        fixture.run_as_fake_process(&first).await;
        let untouched = fixture.run_as_fake_process(&second).await;
        let (interrupts, manager, interrupter) = interrupted_at_the_stop(&fixture);

        let refusal = manager.pool(&interrupts.context(), command.clone(), None).await.unwrap_err();
        interrupter.await.unwrap();
        assert_eq!(refusal.code, "worker_interrupted", "{command:?}: {refusal:?}");
        assert!(refusal.message.contains(&first), "{refusal}");
        let calls = fixture.fake.calls();
        assert!(!calls.iter().any(|call| call.ends_with(second.as_str())), "{command:?}: {calls:#?}");
        assert_eq!(tart(&fixture).read_process_identity(&second), Some(untouched));
    }
}

/// Ctrl-C during the boot of the first worker ends `pool start all` at once. The next worker gets no clone and no run
/// process.
#[tokio::test]
async fn an_interrupt_ends_a_pool_wide_start_at_once() {
    let fixture = Fixture::macos();
    fixture.seal_macos_golden();
    let [first, second] = [0, 1].map(|index| fixture.worker(index).to_owned());
    fixture.fake.answer(Answer::RunSleeps, "yes");
    // A guest that never answers keeps the boot of the first worker polling until the interrupt.
    fixture.guest.fail_everything();
    let _reaper = fixture.kill_run_processes_on_drop();
    let (interrupts, manager, interrupter) = interrupted_once_running(&fixture, &first);

    let refusal = manager
        .pool(&interrupts.context(), PoolCommand::Start(PoolTarget::All), None)
        .await
        .unwrap_err();
    interrupter.await.unwrap();
    assert_eq!(refusal.code, "worker_interrupted", "{refusal:?}");
    assert!(refusal.message.contains(&first), "{refusal}");
    let calls = fixture.fake.calls();
    assert!(!calls.iter().any(|call| call.ends_with(second.as_str())), "{calls:#?}");
    assert!(!fixture.settings.pid_path(&second).exists());
}
