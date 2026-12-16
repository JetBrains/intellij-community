//! The execution of a run on the lane daemon: the request, the stream, the conflicts, the deadlines and the inputs of the lane daemon.

use pretty_assertions::assert_eq;

use super::*;

// --- the decisions of a run stream ----------------------------------------------------------------------------

// A decision of the lane daemon is published as a decision of the journal, and every other record as itself.
#[test]
fn a_decision_of_the_lane_daemon_is_published_as_a_decision() {
    let line = r#"{"event":"decision","subject":"ide","action":"reload","reason":"only the bridge plugin changed"}"#;
    let decision = wire::decode_run_event(line.as_bytes()).unwrap();
    let Event::Decision(record) = published(&decision) else {
        panic!("not a decision");
    };
    assert_eq!(record.line(), "ide reload: only the bridge plugin changed");
    assert_eq!(published(&RunEvent::output("a line")).kind(), avl_wire::progress::Kind::Run);
}

// A 409 answers by its reason: a stale daemon names both generations, and any other reason is busy.
#[test]
fn a_conflict_answers_by_its_reason() {
    let conflict = |reason: &str, launch_digest: Option<&str>| wire::Conflict {
        reason: reason.to_owned(),
        launch_digest: launch_digest.map(str::to_owned),
    };
    let stale = conflict_refusal(&conflict(conflict::STALE_DAEMON, Some("launch-0")), "launch-1");
    assert_eq!((stale.code.as_ref(), stale.exit), ("daemon_stale", Exit::TEMP_FAIL));
    assert!(
        stale.message.contains("(it serves launch-0, this run wants launch-1)"),
        "{}",
        stale.message
    );
    let stopping = conflict_refusal(&conflict(conflict::SHUTTING_DOWN, None), "launch-1");
    assert_eq!(stopping.code, "daemon_busy");
    let busy = conflict_refusal(&conflict("busy", None), "launch-1");
    assert_eq!(
        (busy.code.as_ref(), busy.message.as_str()),
        ("daemon_busy", "the daemon rejected the run: busy")
    );
}

// The stream's records fold into the execution: the iteration from `runStarted`, and every record as evidence; a
// failed stream names its iteration in the synthetic record when it has one.
#[test]
fn the_stream_folds_into_the_execution() {
    let mut execution = RunExecution::default();
    for line in [run_started_record("it-1"), summary_record("it-1", 1, 1, 0, 0, 0, false)] {
        let decoded = wire::NdjsonDecoder::default().push(format!("{}\n", ndjson_line(&line)).as_bytes());
        for event in decoded.events {
            execution.absorb(event);
        }
    }
    assert_eq!(execution.iteration_id.as_deref(), Some("it-1"));
    assert_eq!(execution.events.len(), 2);

    let failure = daemon_died("run-1", "connection reset");
    assert_eq!((failure.code.as_ref(), failure.exit), ("daemon_died", Exit::SOFTWARE));
    assert_eq!(
        protocol_failed_record(&failure, Some("it-1")),
        json!({"event": "protocolFailed", "code": "daemon_died", "message": failure.message, "iterationId": "it-1"})
    );
    assert_eq!(protocol_failed_record(&failure, None).get("iterationId"), None);
}

fn state_record(phase: &str, next_deadline_in_ms: Option<i64>) -> RunEvent {
    RunEvent::synthesized(RunEventKind::WatchdogState(WatchdogState {
        timestamp: "t".to_owned(),
        phase: phase.to_owned(),
        active_execution_timeout_ms: 1,
        progress_gap_timeout_ms: 1,
        phase_deadline: None,
        emergency_deadline: None,
        next_deadline_in_ms,
        active_execution: None,
    }))
}

// The transport deadline is derived only from watchdog lifecycle records: an expiry re-arms at +90 s, a completed
// phase at +30 s, and a state record at its own next deadline plus the margin - guarded to a present, non-negative
// number, because a timer must never be armed from a record that named none.
#[test]
fn transport_deadline_arithmetic() {
    let expired = RunEvent::synthesized(RunEventKind::WatchdogExpired(WatchdogExpired {
        reason: "active_execution_timeout".to_owned(),
        deadline: "t".to_owned(),
        expired_at: "t".to_owned(),
        detail: None,
        active_execution: None,
        evidence: Vec::new(),
    }));
    let seconds = Duration::from_secs;
    assert_eq!(transport_deadline_after(&expired), Some(seconds(90)));
    assert_eq!(transport_deadline_after(&state_record("completed", None)), Some(seconds(30)));
    assert_eq!(
        transport_deadline_after(&state_record("active_execution", Some(5_000))),
        Some(seconds(95))
    );
    // A zero deadline is a deadline: it expires now.
    assert_eq!(
        transport_deadline_after(&state_record("active_execution", Some(0))),
        Some(seconds(90))
    );
    assert_eq!(transport_deadline_after(&state_record("active_execution", None)), None);
    assert_eq!(transport_deadline_after(&state_record("active_execution", Some(-1))), None);
    assert_eq!(transport_deadline_after(&RunEvent::output("text")), None);
}

const POLICY: WatchdogPolicy = WatchdogPolicy {
    active_execution: Duration::from_mins(30),
    progress_gap: Duration::from_secs(300),
};

/// A selection of the lane `ui`, the lane that the suite document of the fixture checkout names.
fn ui_selection() -> RunSelection {
    RunSelection {
        lane: Some("ui".to_owned()),
        ..RunSelection::default()
    }
}

async fn execute(fixture: &Fixture, prep: &PreparedBuild, state: &HostState, selection: &RunSelection) -> Result<RunExecution, Refusal> {
    fixture
        .host
        .execute_run(
            &Ctx::background(),
            &fixture.worker,
            state,
            prep,
            selection,
            POLICY,
            &[],
            None,
            &mut |_| {},
        )
        .await
}

// The `/run` body is the one the lane daemon decodes: every key present, and an empty selection an empty list rather
// than `null`. It names the lane, the digests of the lane inputs and the suites of the lane that the catalog names.
#[tokio::test]
async fn the_run_request_body_carries_every_key_and_empty_lists() {
    let (fixture, prep, state) = executing().await;
    fixture.daemon.script().run_lines = vec![
        ndjson_line(&run_started_record("it-1")),
        ndjson_line(&summary_record("it-1", 0, 0, 0, 0, 0, false)),
    ];
    let selection = RunSelection {
        selectors: vec!["com.example.MyTest#method".to_owned()],
        junit5_filters: Vec::new(),
        description: "selector".to_owned(),
        lane: Some("ui".to_owned()),
    };
    let execution = execute(&fixture, &prep, &state, &selection).await.unwrap();
    assert!(execution.protocol_failure.is_none());
    let body: Value = serde_json::from_slice(&fixture.daemon.script().run_body).unwrap();
    let digest = |field: &str| {
        prep.lane_inputs
            .iter()
            .find(|input| input.field == field)
            .unwrap()
            .host
            .sha256
            .clone()
    };
    assert_eq!(
        body,
        json!({
            "selectors": ["com.example.MyTest#method"],
            "junit5Filters": [],
            "productStamp": prep.product_digest,
            "launchDigest": prep.launch_digest,
            "activeExecutionTimeoutSec": 1_800,
            "progressGapTimeoutSec": 300,
            "idePlugins": [{"destination": "bridge/lib/bridge.jar", "sha256": prep.plugin_files[0].host.sha256}],
            "lane": "ui",
            "laneInputs": {
                "fakeAgent": digest("fakeAgent"),
                "genuiFixtureJar": digest("genuiFixtureJar"),
                "laneDocuments": digest("laneDocuments"),
                "suiteDocuments": digest("suiteDocuments"),
            },
            "laneClasses": [{"suite": "fixture-suite", "testClassName": "AirFixtureSuiteUiTest"}],
        })
    );
    assert_eq!(execution.iteration_id.as_deref(), Some("it-1"));
    assert!(execution.summary.is_some(), "the stream's facts are captured");
}

// A 409 is triaged into the two refusals a caller answers differently, both at 75: a stale daemon names both
// generations and the recovery, and everything else is busy.
#[tokio::test]
async fn a_409_is_triaged_into_stale_and_busy_at_75() {
    let (fixture, prep, state) = executing().await;
    for (name, conflict, code, fragment) in [
        (
            "a stale daemon",
            json!({"reason": "stale-daemon", "launchDigest": "other"}),
            "daemon_stale",
            "recover with: daemon restart",
        ),
        (
            "a stale daemon naming no generation",
            json!({"reason": "stale-daemon"}),
            "daemon_stale",
            "an unnamed generation",
        ),
        (
            "anything else",
            json!({"reason": "busy"}),
            "daemon_busy",
            "the daemon rejected the run: busy",
        ),
    ] {
        fixture.daemon.script().conflict = Some(conflict);
        let failure = refusal(execute(&fixture, &prep, &state, &ui_selection()).await);
        assert_eq!((failure.code.as_ref(), failure.exit), (code, Exit::TEMP_FAIL), "{name}");
        assert!(failure.message.contains(fragment), "{name}: said {:?}", failure.message);
    }
}

// A protocol break mid-stream is answered, never raised: the events read before the break are the only evidence the
// run left, and a synthetic `protocolFailed` record marks the spot in the progress stream.
#[tokio::test]
async fn a_protocol_break_is_returned_as_a_value_not_an_error() {
    let (fixture, prep, state) = executing().await;
    fixture.daemon.script().run_lines = vec![
        ndjson_line(&run_started_record("it-2")),
        r#"{"event":"somethingNobodyDeclared"}"#.to_owned(),
    ];
    let execution = execute(&fixture, &prep, &state, &ui_selection())
        .await
        .expect("a protocol failure is a value");
    let failure = execution.protocol_failure.as_ref().unwrap();
    assert_eq!(failure.code, "daemon_protocol_unknown_event");
    assert_eq!(execution.iteration_id.as_deref(), Some("it-2"));
    assert_eq!(execution.events.len(), 1, "the events before the break are kept");
    let progress = fixture.stderr.text();
    assert!(
        progress.contains(r#""event":"protocolFailed""#)
            && progress.contains(r#""iterationId":"it-2""#)
            && progress.contains("daemon_protocol_unknown_event"),
        "a synthetic protocolFailed record marks the break, the stream was\n{progress}"
    );
}

// A connection that dies mid-stream is explained as the daemon dying, with the tail-reading next step - and still as
// a value.
#[tokio::test]
async fn a_mid_stream_death_is_explained_as_daemon_died() {
    let (fixture, prep, state) = executing().await;
    {
        let mut script = fixture.daemon.script();
        script.run_lines = vec![ndjson_line(&run_started_record("it-3"))];
        script.close_mid_stream = true;
    }
    let execution = execute(&fixture, &prep, &state, &ui_selection())
        .await
        .expect("a death mid-stream is a value");
    let failure = execution.protocol_failure.as_ref().unwrap();
    assert_eq!((failure.code.as_ref(), failure.exit), ("daemon_died", Exit::SOFTWARE));
    assert!(
        failure.message.contains(&state.run_id)
            && failure.message.contains("daemon log")
            && failure.message.contains("starts a new daemon by itself"),
        "the death names the run and the recovery, said {:?}",
        failure.message
    );
    assert_eq!(execution.iteration_id.as_deref(), Some("it-3"));
}

// Output lines that are not records are kept as output events and republished.
#[tokio::test]
async fn non_record_lines_are_kept_as_output() {
    let (fixture, prep, state) = executing().await;
    fixture.daemon.script().run_lines = vec![
        "WARNING: something the JVM printed".to_owned(),
        ndjson_line(&run_started_record("it-4")),
        ndjson_line(&summary_record("it-4", 0, 0, 0, 0, 0, false)),
    ];
    let execution = execute(&fixture, &prep, &state, &ui_selection()).await.unwrap();
    assert!(execution.protocol_failure.is_none(), "stdout noise is no failure");
    assert_eq!(execution.events.len(), 3);
    assert_eq!(
        execution.events[0].event(),
        avl_wire::daemon::Event::Output,
        "the non-record line is kept first"
    );
    assert!(
        fixture.stderr.text().contains(r#""text":"WARNING: something the JVM printed""#),
        "the output record is republished"
    );
}

// The lane daemon gets the lane of the selection and the digests of the three lane inputs, and a selection of no lane
// is refused before the request goes out.
#[tokio::test]
async fn the_lane_daemon_gets_the_lane_and_the_digests_of_the_lane_inputs() {
    let (fixture, prep, _) = executing().await;
    let policy = fixture.host.watchdog_policy(None, None);
    let selection = RunSelection {
        lane: Some("ui".to_owned()),
        ..RunSelection::default()
    };
    let verb = run_request(&prep, &selection, policy, Vec::new(), &[], None).unwrap();
    assert_eq!(verb.lane.as_deref(), Some("ui"));
    let digest = |field: &str| {
        prep.lane_inputs
            .iter()
            .find(|input| input.field == field)
            .unwrap()
            .host
            .sha256
            .clone()
    };
    assert_eq!(
        verb.lane_inputs,
        Some(LaneInputs {
            fake_agent: digest("fakeAgent"),
            genui_fixture_jar: digest("genuiFixtureJar"),
            lane_documents: digest("laneDocuments"),
            suite_documents: digest("suiteDocuments"),
        })
    );
    let refused = run_request(&prep, &RunSelection::default(), policy, Vec::new(), &[], None).unwrap_err();
    assert_eq!((refused.code.as_ref(), refused.exit), ("lane_daemon_lane_unknown", Exit::USAGE));
}

// The lane daemon gets the recorded sessions that the push stored, and a run without one sends no field.
#[tokio::test]
async fn the_lane_daemon_gets_the_recorded_sessions() {
    let (fixture, prep, _) = executing().await;
    let policy = fixture.host.watchdog_policy(None, None);
    let selection = RunSelection {
        lane: Some("ui-perf".to_owned()),
        ..RunSelection::default()
    };
    let logs = [SessionLog {
        label: "thread-7".to_owned(),
        sha256: "z".to_owned(),
    }];
    let verb = run_request(&prep, &selection, policy, Vec::new(), &logs, None).unwrap();
    assert_eq!(verb.session_logs, logs);
    let without = run_request(&prep, &selection, policy, Vec::new(), &[], None).unwrap();
    assert!(!serde_json::to_string(&without).unwrap().contains("sessionLogs"));
}

// The lane daemon gets the access to the remote container of the run, and a run without one sends no field. So the
// guest agent takes the remote container of an earlier run out of the context of the IDE.
#[tokio::test]
async fn the_lane_daemon_gets_the_access_to_the_remote_container() {
    let (fixture, prep, _) = executing().await;
    let policy = fixture.host.watchdog_policy(None, None);
    let access = RemoteAccess {
        user: "agent".to_owned(),
        host: "172.17.0.3".to_owned(),
        host_name: "air-docker-1-remote".to_owned(),
        host_key: "ssh-ed25519 AAAA".to_owned(),
        client_key: "key".to_owned(),
    };
    let verb = run_request(&prep, &ui_selection(), policy, Vec::new(), &[], Some(&access)).unwrap();
    assert_eq!(verb.remote_container.as_ref(), Some(&access));
    let without = run_request(&prep, &ui_selection(), policy, Vec::new(), &[], None).unwrap();
    assert!(!serde_json::to_string(&without).unwrap().contains("remoteContainer"));
}

// The lane field selects the documents of the lane, and the class filters of a suite go to the lane daemon as they are.
#[tokio::test]
async fn the_lane_daemon_gets_the_class_filters_of_a_suite() {
    let (fixture, prep, _) = executing().await;
    let policy = fixture.host.watchdog_policy(None, None);
    let class = r"include-classname=(^|.*\.)AirRenameSessionGeneratedFlowUiTest$".to_owned();
    let selection = RunSelection {
        lane: Some("ui".to_owned()),
        junit5_filters: vec![class.clone()],
        ..RunSelection::default()
    };
    let verb = run_request(&prep, &selection, policy, Vec::new(), &[], None).unwrap();
    assert_eq!(verb.junit5_filters, [class]);
}
