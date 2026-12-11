//! The boot poll and the health poll: the remount, the state file, the timeouts, the relay and the retire.

use pretty_assertions::assert_eq;

use super::*;

// The remount is skipped only when the previous launch digest and the previous mount digest both match; a missing
// record, like either mismatch, remounts - nothing can prove a mount is current, only a record of having made it
// can.
#[tokio::test]
async fn remount_is_skipped_only_when_both_digests_match() {
    let fixture = Fixture::tart_macos().await;
    let prep = fixture.prepared().await;
    let recorded = |launch: &str, mount: &str| {
        let mut state = fixture.daemon.host_state("run-1", launch);
        state.last_mount_digest = mount.to_owned();
        state
    };
    let cases = [
        ("both digests match", Some(recorded(&prep.launch_digest, &prep.mount_digest)), 0),
        ("the launch digest moved", Some(recorded("elsewhere", &prep.mount_digest)), 1),
        ("the mount digest moved", Some(recorded(&prep.launch_digest, "elsewhere")), 1),
        ("no prior state", None, 1),
    ];
    let ctx = Ctx::background();
    for (name, previous, expected) in cases {
        let before = remounts(&fixture);
        fixture
            .host
            .refresh_shares_if_host_bytes_moved(&ctx, &fixture.worker, previous.as_ref(), &prep)
            .await
            .unwrap();
        assert_eq!(remounts(&fixture) - before, expected, "{name}");
    }
}

// The boot poll's three failures stay three: a supervisor that finished, a state file that is not JSON, and JSON that
// is not an object each name themselves without spending the boot budget.
#[tokio::test]
async fn boot_poll_separates_its_three_failures() {
    // The daemon exited during boot.
    let (fixture, prep) = start_ready().await;
    fixture.on(
        "status",
        handler(|argv, _| {
            let mut state = run_state(argv_value(argv, "--run"), "finished");
            state["outcome"] = json!("failed");
            state["exitCode"] = json!(7);
            state["nativeExitCode"] = json!(7);
            state["signal"] = json!(null);
            Ok(agent_reply("status", &state))
        }),
    );
    // No record names the run, so `daemon log` could not read it later: the refusal carries the end of its log.
    fixture.on(
        "log",
        handler(|argv, _| {
            Ok(agent_reply(
                "log",
                &json!({"runId": argv_value(argv, "--run"), "logPath": "/vm/log",
                    "content": "boom\n", "truncated": false}),
            ))
        }),
    );
    let failure = refusal(start(&fixture, &prep).await);
    assert_eq!((failure.code.as_ref(), failure.exit), ("daemon_start_failed", Exit::SOFTWARE));
    assert!(
        failure.message.contains("exited during boot (failed, exit 7)") && failure.message.contains("logTail"),
        "the refusal names the outcome and where its log is, said {:?}",
        failure.message
    );
    let details = details_of(&failure);
    assert!(
        details["runId"].as_str().is_some_and(|run| run.starts_with("run-ui-daemon-")),
        "{details}"
    );
    assert_eq!(details["logTail"], json!("boom\n"));

    // A state file that is not JSON. The log is unrouted again, as in a fresh fixture.
    ready_again(&fixture, &prep);
    fixture.on("log", answer_exit(0));
    fixture.on("cat", answer_text("not json{"));
    let failure = refusal(start(&fixture, &prep).await);
    assert_eq!(failure.code, "daemon_state_file_unreadable");
    assert!(failure.message.contains("is not JSON: not json{"), "{}", failure.message);
    assert_retired_without_a_record(&fixture, &failure);

    // JSON that is not an object.
    ready_again(&fixture, &prep);
    fixture.on("cat", answer_text("42"));
    let failure = refusal(start(&fixture, &prep).await);
    assert_eq!(failure.code, "daemon_state_file_unreadable");
    assert!(failure.message.contains("is 42 rather than an object"), "{}", failure.message);
    assert_retired_without_a_record(&fixture, &failure);
}

// A state file that is not written yet keeps the loop going, and the protocol gate runs immediately after the boot
// poll - before this controller has made a single HTTP request.
#[tokio::test]
async fn an_unwritten_state_file_loops_and_the_protocol_gate_runs_before_any_http() {
    let (fixture, prep) = start_ready().await;
    // The version this controller speaks, spelled from the constant: a bump would otherwise make the replacement a
    // no-op, and the test would pass a state file it never made stale.
    let stale = fixture.daemon.state_file_json().replacen(
        &format!(r#""protocolVersion":{}"#, wire::PROTOCOL_VERSION),
        r#""protocolVersion":99"#,
        1,
    );
    assert!(stale.contains(r#""protocolVersion":99"#));
    let reads = Arc::new(AtomicUsize::new(0));
    let counted = Arc::clone(&reads);
    fixture.on(
        "cat",
        handler(move |_, _| {
            if counted.fetch_add(1, Ordering::SeqCst) == 0 {
                // not written yet
                return Ok(Captured {
                    exit_code: 1,
                    ..Captured::default()
                });
            }
            Ok(Captured {
                stdout: stale.clone(),
                ..Captured::default()
            })
        }),
    );
    let requests_before = fixture.daemon.request_count();
    let failure = refusal(start(&fixture, &prep).await);
    assert_eq!(
        (failure.code.as_ref(), failure.exit),
        ("daemon_protocol_unsupported", Exit::SOFTWARE)
    );
    assert!(
        failure.message.contains("speaks run protocol 99") && failure.message.contains("daemon stop"),
        "the refusal names both versions and the retirement, said {:?}",
        failure.message
    );
    assert_eq!(reads.load(Ordering::SeqCst), 2, "the unwritten file keeps the loop going once");
    assert_eq!(
        fixture.daemon.request_count(),
        requests_before,
        "the protocol gate fires before the first HTTP request, and the retire sends no /shutdown"
    );
    assert_retired_without_a_record(&fixture, &failure);
}

// A boot that never publishes a state file times out with its own code once the deadline passes.
#[tokio::test]
async fn a_boot_that_never_publishes_times_out() {
    let (fixture, prep) = start_ready().await;
    fixture.on("cat", answer_exit(1));
    let failure = refusal(start(&fixture, &prep).await);
    assert_eq!(
        (failure.code.as_ref(), failure.exit),
        ("daemon_boot_timeout", Exit::SOFTWARE),
        "{}",
        failure.message
    );
    // 1200 s of budget at 3 s a turn, and one probe more at the end of the budget: the fake clock paid it without the
    // suite waiting.
    assert_eq!(fixture.channel().calls_containing("/bin/cat").len(), 401);
    assert_retired_without_a_record(&fixture, &failure);
}

/// Asserts a failed health poll's refusal: `daemon_unreachable` at 69, its reason, the run it retired, and the record
/// it kept so `daemon log` can read the boot.
fn assert_unreachable_and_recorded(fixture: &Fixture, failure: &Refusal, reason: &str) {
    assert_eq!(
        (failure.code.as_ref(), failure.exit),
        ("daemon_unreachable", Exit::UNAVAILABLE),
        "{}",
        failure.message
    );
    let details = details_of(failure);
    assert_eq!(details["reason"], json!(reason), "{details}");
    let run = details["runId"].as_str().expect("the refusal names its run");
    let recorded = HostState::read(&fixture.settings, &fixture.worker).expect("a start that read the state file keeps its record");
    assert_eq!(recorded.run_id, run);
    assert_eq!(details["retired"], json!(true), "{details}");
    assert!(failure.message.contains("was retired"), "{}", failure.message);
    assert!(
        details.get("logTail").is_none(),
        "a record names the run, so `daemon log` reads it: {details}"
    );
}

// A daemon that publishes its state file and answers its status endpoint with a 500 is `daemon_unreachable` at 69,
// and the refusal says what it answered rather than blaming the relay. The start cancels the run it launched and
// keeps the record, so `daemon log` still reads the boot.
#[tokio::test]
async fn a_daemon_that_answers_500_is_retired_and_its_record_kept() {
    let (fixture, prep) = start_ready().await;
    let slot = fixture.install_slot_double(None);
    fixture.daemon.script().status_code = Some(500);
    let failure = refusal(start(&fixture, &prep).await);
    assert_unreachable_and_recorded(&fixture, &failure, "not_a_status");
    assert!(
        failure.message.contains("HTTP 500") && !failure.message.contains("no relay"),
        "{}",
        failure.message
    );
    // The default budget, 180 s at 2 s a probe and one probe more at its end, paid by the fake clock.
    assert_eq!(details_of(&failure)["probes"], json!(91));
    let run = details_of(&failure)["runId"].as_str().unwrap().to_owned();
    let sent = cancels(&fixture);
    assert!(sent.len() == 1 && sent[0].contains(&format!("--run {run}")), "{sent:?}");
    assert_eq!(*slot.lock().unwrap(), None, "the retired run left the slot");
}

// Only a relay that never opened blames the path to the daemon, and the poll spends its whole budget first.
#[tokio::test]
async fn a_health_poll_whose_relay_never_opens_names_the_relay() {
    let (fixture, prep) = start_ready_with(&[("AIR_VM_DAEMON_HEALTH_TIMEOUT", "10")]).await;
    publish_on_port_one(&fixture);
    let failure = refusal(start(&fixture, &prep).await);
    assert_unreachable_and_recorded(&fixture, &failure, "no_connection");
    // 10 s at 2 s a probe, and one probe more at the end of the budget.
    assert_eq!(details_of(&failure)["probes"], json!(6));
    assert!(
        details_of(&failure)["lastProbe"]
            .as_str()
            .is_some_and(|probe| probe.contains("could not connect") && probe.contains("nothing listens on 127.0.0.1:1")),
        "{:?}",
        failure.details()
    );
    assert!(
        failure
            .message
            .contains(&format!("no relay to 127.0.0.1:1 inside {} opened in 10 s", fixture.worker))
            && failure.message.contains("read `daemon log`"),
        "{}",
        failure.message
    );
}

/// The daemon address the state file names, moved to port 1, where nothing listens: every `/status` probe is
/// `NoConnection`.
fn publish_on_port_one(fixture: &Fixture) {
    let published = fixture
        .daemon
        .state_file_json()
        .replacen(&format!(r#""port":{}"#, fixture.daemon.port()), r#""port":1"#, 1);
    assert!(published.contains(r#""port":1,"#) || published.contains(r#""port":1}"#));
    fixture.on("cat", answer_text(published));
}

// A status from another boot or another launch names both values, and is not blamed on the relay.
#[tokio::test]
async fn a_status_from_another_daemon_is_named_not_blamed_on_the_relay() {
    let (fixture, prep) = start_ready().await;
    let expected = fixture.daemon.script().boot_stamp.clone();
    fixture.daemon.script().boot_stamp = "elsewhere".to_owned();
    let failure = refusal(start(&fixture, &prep).await);
    assert_unreachable_and_recorded(&fixture, &failure, "other_daemon");
    assert!(
        failure.message.contains("boot stamp elsewhere") && failure.message.contains(&expected) && !failure.message.contains("no relay"),
        "{}",
        failure.message
    );

    // The double answers its own boot stamp again, and the guest's state file names it.
    fixture.daemon.script().boot_stamp = expected;
    ready_again(&fixture, &prep);
    fixture.daemon.script().launch_digest = "elsewhere".to_owned();
    let failure = refusal(start(&fixture, &prep).await);
    assert_unreachable_and_recorded(&fixture, &failure, "other_daemon");
    assert!(
        failure.message.contains("launch digest elsewhere")
            && failure.message.contains(&prep.launch_digest)
            && !failure.message.contains("no relay"),
        "{}",
        failure.message
    );
}

// A cancel that fails keeps the record, and the refusal names the verb that finishes the retirement.
#[tokio::test]
async fn a_retire_that_fails_keeps_the_record_and_names_daemon_stop() {
    let (fixture, prep) = start_ready().await;
    fixture.daemon.script().status_code = Some(500);
    fixture.on("cancel", answer_exit(1));
    let failure = refusal(start(&fixture, &prep).await);
    assert_eq!(failure.code, "daemon_unreachable");
    assert_eq!(details_of(&failure)["retired"], json!(false));
    assert!(failure.message.contains("`daemon stop` retires it"), "{}", failure.message);
    assert!(HostState::read(&fixture.settings, &fixture.worker).is_some());
}

// The health budget is `AIR_VM_DAEMON_HEALTH_TIMEOUT`. A malformed one refuses at `Config::load`, before any command.
#[tokio::test]
async fn the_health_budget_comes_from_the_environment() {
    let (fixture, prep) = start_ready_with(&[("AIR_VM_DAEMON_HEALTH_TIMEOUT", "10")]).await;
    fixture.daemon.script().status_code = Some(500);
    let failure = refusal(start(&fixture, &prep).await);
    let details = details_of(&failure);
    assert_eq!(
        (&details["probes"], &details["budgetSeconds"]),
        (&json!(6), &json!(10)),
        "{details}"
    );
    let probes = fixture
        .daemon
        .script()
        .requests
        .iter()
        .filter(|request| request.as_str() == "GET /status")
        .count();
    assert_eq!(probes, 6);
}

// A start finds a daemon run no record names, retires it, and takes the slot; any other holder still refuses.
#[tokio::test]
async fn a_start_retires_a_daemon_run_no_record_names() {
    let (fixture, prep) = start_ready().await;
    fixture.install_slot_double(Some("run-ui-daemon-orphan"));
    let timeline = Timeline::collecting();
    let ctx = Ctx::background().with_timeline(timeline.clone());
    let state = fixture.host.start_daemon(&ctx, &fixture.worker, &prep).await.unwrap();
    let calls: Vec<String> = fixture.channel().calls().into_iter().map(|call| call.argv.join(" ")).collect();
    let cancel = calls
        .iter()
        .position(|call| call.contains("vm-guest-agent cancel") && call.contains("--run run-ui-daemon-orphan"))
        .expect("the orphan is cancelled");
    let launch = calls
        .iter()
        .position(|call| call.contains("vm-guest-agent start"))
        .expect("the daemon is launched");
    assert!(cancel < launch, "the orphan is retired before the launch");
    assert_eq!(cancels(&fixture).len(), 1);
    assert_ne!(state.run_id, "run-ui-daemon-orphan");
    assert_eq!(
        HostState::read(&fixture.settings, &fixture.worker).map(|recorded| recorded.run_id),
        Some(state.run_id)
    );
    let names: Vec<String> = timeline.take().into_iter().map(|timing| timing.name).collect();
    assert_eq!(names, PHASES);

    ready_again(&fixture, &prep);
    fixture.install_slot_double(Some("run-flow-1"));
    let failure = refusal(start(&fixture, &prep).await);
    assert_eq!(failure.code, "run_active");
    assert!(failure.message.contains("cannot start the daemon"), "{}", failure.message);
    assert!(cancels(&fixture).is_empty(), "another run is never cancelled");
}
