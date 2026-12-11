//! The stop of the daemon and its record.

use pretty_assertions::assert_eq;

use super::*;

// With no state a stop is a no-op: no HTTP and no guest command.
#[tokio::test]
async fn stop_daemon_without_a_record_touches_nothing() {
    let fixture = Fixture::new().await;
    fixture.host.stop_daemon(&Ctx::background(), &fixture.worker, None).await.unwrap();
    assert_eq!(fixture.daemon.request_count(), 0);
    assert!(fixture.channel().calls().is_empty());
}

// With a record a stop shuts down over HTTP, cancels through the supervisor, and removes the record once the
// supervisor answered the run finished. The shutdown's failure is swallowed: an unreachable daemon is cancelled.
#[tokio::test]
async fn stop_daemon_removes_the_record_once_the_supervisor_finished_the_run() {
    let fixture = Fixture::new().await;
    let ctx = Ctx::background();
    let prep = fixture.prepared().await;
    fixture.install_slot_double(Some("run-ui-daemon-seeded"));
    let state = fixture.seed_healthy_daemon(&prep);
    fixture.daemon.script().status_code = Some(500);
    fixture.host.stop_daemon(&ctx, &fixture.worker, Some(&state)).await.unwrap();
    assert_eq!(HostState::read(&fixture.settings, &fixture.worker), None);
    assert!(fixture.daemon.saw_request("POST /shutdown"), "the polite shutdown comes first");
    assert_eq!(
        fixture.channel().calls_containing("vm-guest-agent cancel").len(),
        1,
        "the supervisor cancel is attempted"
    );

    // A daemon that does not answer at all is the same.
    let mut unreachable = fixture.seed_healthy_daemon(&prep);
    unreachable.port = 1;
    fixture.host.stop_daemon(&ctx, &fixture.worker, Some(&unreachable)).await.unwrap();
    assert_eq!(HostState::read(&fixture.settings, &fixture.worker), None);
}

// A cancel that fails while the recorded run still holds the slot refuses and keeps the record: removing it would
// leave a live daemon run no record names.
#[tokio::test]
async fn a_stop_whose_cancel_fails_keeps_the_record_while_the_run_holds_the_slot() {
    let fixture = Fixture::new().await;
    let prep = fixture.prepared().await;
    fixture.install_slot_double(Some("run-ui-daemon-seeded"));
    fixture.on("cancel", answer_exit(1));
    let state = fixture.seed_healthy_daemon(&prep);
    let failure = refusal(fixture.host.stop_daemon(&Ctx::background(), &fixture.worker, Some(&state)).await);
    assert_eq!((failure.code.as_ref(), failure.exit), ("daemon_retire_failed", Exit::SOFTWARE));
    assert_eq!(failure.details(), Some(json!({ "runId": state.run_id })));
    assert_eq!(HostState::read(&fixture.settings, &fixture.worker), Some(state));
}

// A cancel that fails for a run that no longer holds the slot forgets the record: a recycled guest answers
// `invalid_state` to a cancel for a run it never had, and that record would otherwise block `daemon stop` forever.
#[tokio::test]
async fn a_stop_whose_cancel_fails_forgets_a_run_that_no_longer_holds_the_slot() {
    let fixture = Fixture::new().await;
    let prep = fixture.prepared().await;
    for holder in [None, Some("run-flow-1")] {
        fixture.stderr.clear();
        fixture.install_slot_double(holder);
        fixture.on(
            "cancel",
            handler(|_, _| {
                Ok(Captured {
                    exit_code: 1,
                    stdout: json!({"schemaVersion": 1, "ok": false, "command": "cancel",
                        "error": {"code": "invalid_state", "message": "no state for the run"}})
                    .to_string(),
                    ..Captured::default()
                })
            }),
        );
        let state = fixture.seed_healthy_daemon(&prep);
        fixture
            .host
            .stop_daemon(&Ctx::background(), &fixture.worker, Some(&state))
            .await
            .unwrap_or_else(|refusal| panic!("{holder:?}: {refusal:?}"));
        assert_eq!(HostState::read(&fixture.settings, &fixture.worker), None, "{holder:?}");
        assert!(
            fixture.stderr.text().contains("daemon run run-ui-daemon-seeded no longer holds"),
            "{holder:?}: {}",
            fixture.stderr.text()
        );
    }
}

// A cancel that fails while the slot cannot be read keeps the record: an unreadable slot may still hold the run.
#[tokio::test]
async fn a_stop_that_cannot_read_the_slot_keeps_the_record() {
    let fixture = Fixture::new().await;
    let prep = fixture.prepared().await;
    // `active` answers exit 0 with no output, which the supervisor decoder refuses.
    fixture.on("active", answer_exit(0));
    fixture.on("cancel", answer_exit(1));
    let state = fixture.seed_healthy_daemon(&prep);
    let failure = refusal(fixture.host.stop_daemon(&Ctx::background(), &fixture.worker, Some(&state)).await);
    assert_eq!(failure.code, "daemon_retire_failed");
    assert_eq!(
        fixture.channel().calls_containing("vm-guest-agent active").len(),
        1,
        "the slot was asked"
    );
    assert_eq!(HostState::read(&fixture.settings, &fixture.worker), Some(state));
}

// A start over a record whose run will not finish refuses from its stop-daemon phase, keeps the record, and
// launches nothing: before, the record was dropped and the start failed later with the run orphaned.
#[tokio::test]
async fn a_start_over_a_record_whose_run_will_not_finish_refuses_and_launches_nothing() {
    let (fixture, prep) = start_ready().await;
    fixture.install_slot_double(Some("run-ui-daemon-seeded"));
    fixture.on(
        "cancel",
        handler(|argv, _| Ok(agent_reply("cancel", &run_state(argv_value(argv, "--run"), "running")))),
    );
    let state = fixture.seed_healthy_daemon(&prep);
    let failure = refusal(start(&fixture, &prep).await);
    assert_eq!((failure.code.as_ref(), failure.exit), ("daemon_retire_failed", Exit::SOFTWARE));
    assert_eq!(HostState::read(&fixture.settings, &fixture.worker), Some(state));
    assert!(
        fixture.channel().calls_containing("vm-guest-agent start").is_empty(),
        "nothing may be launched over a live recorded run"
    );
}
