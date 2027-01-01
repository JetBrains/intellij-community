//! The warm iteration: the reuse of the daemon, the mounts, the Docker container, the restart and the refusals.

use pretty_assertions::assert_eq;

use super::*;

// The warm path: a healthy daemon whose digests match runs the iteration with no restart, no remount and no relaunch,
// and leaves a persisted report and the exact timing line behind.
#[tokio::test]
async fn a_warm_iteration_reuses_the_daemon() {
    let (fixture, prep, _) = iteration_fixture("it-10").await;
    fixture.daemon.script().ide_running = true;
    let attempt = run_warm_iteration(&fixture, false).await;
    let report = report_of(&attempt);
    assert_eq!(attempt.ide_action, IdeAction::Reuse);
    let timing = Regex::new(r"^build \d+\.\ds {2}stamp \d+\.\ds {2}push \d+ jar\(s\) \d+\.\ds {2}ide [a-z ]+ {2}tests \d+\.\ds$").unwrap();
    assert!(
        timing.is_match(&attempt.timing),
        "the timing line's spelling is contract, was {:?}",
        attempt.timing
    );
    assert!(
        attempt.timing.contains("  ide reuse  ") && attempt.timing.contains("push 0 jar(s)"),
        "{:?}",
        attempt.timing
    );
    assert_eq!(report.status, Status::Passed);
    let (_, path) = attempt.report.as_ref().unwrap();
    assert!(path.is_file(), "the report is persisted at {}", path.display());
    assert!(!fixture.daemon.saw_request("POST /ide/stop"));
    assert!(
        fixture.channel().calls_containing("vm-guest-agent start").is_empty(),
        "the warm path never starts a daemon"
    );
    // The state file carries the just-run build's product and mount digests forward.
    let recorded = HostState::read(&fixture.settings, &fixture.worker).unwrap();
    assert_eq!(recorded.last_product_digest, prep.product_digest);
    assert_eq!(recorded.last_mount_digest, prep.mount_digest);
}

/// The time between the lease and the run is the phase `worker`, and its progress names the time of each step.
#[tokio::test]
async fn a_warm_iteration_times_the_steps_before_the_run() {
    let (fixture, _, _) = iteration_fixture("it-10w").await;
    fixture.daemon.script().ide_running = true;
    let recorded = Recorded::start(&fixture.host.reporter);
    report_of(&run_warm_iteration(&fixture, false).await);
    let mut changes = recorded.data_of::<PhaseChange>(Kind::Phase);
    changes.retain(|change| matches!(change.phase, Phase::Worker | Phase::Iteration));
    let order: Vec<String> = changes.iter().map(|change| format!("{}:{}", change.phase, change.state)).collect();
    assert_eq!(
        order[..4],
        ["worker:started", "worker:progress", "worker:finished", "iteration:started"],
        "{order:?}"
    );
    let steps = Regex::new(r"^container \d+\.\ds {2}daemon status \d+\.\ds {2}agent \d+\.\ds {2}free space \d+\.\ds {2}push \d+\.\ds$");
    let detail = changes[1].detail.as_deref().unwrap_or_default();
    assert!(steps.unwrap().is_match(detail), "{detail:?}");
}

/// The remount script *executions* the scripted guest saw.
fn remounts(fixture: &Fixture) -> usize {
    fixture.channel().calls_containing("/bin/sh /vm/data/state/remount-shares.sh").len()
}

/// A warm iteration over `fixture` whose record names another mount digest. It stops the lane IDEs, reports
/// `ide remount`, starts no daemon, and records the mount digest of the run.
async fn moved_mount_iteration(fixture: Fixture, iteration_id: &str) -> Fixture {
    let (fixture, prep, mut state) = iteration_fixture_over(fixture, iteration_id).await;
    state.last_mount_digest = "something-else".to_owned();
    state.write(&fixture.settings, &fixture.worker).unwrap();
    let attempt = run_warm_iteration(&fixture, false).await;
    report_of(&attempt);
    assert_eq!(attempt.ide_action, IdeAction::Remount);
    assert!(attempt.timing.contains("  ide remount  "), "{:?}", attempt.timing);
    assert!(fixture.daemon.saw_request("POST /ide/stop"));
    assert!(
        fixture.channel().calls_containing("vm-guest-agent start").is_empty(),
        "a share-backed change never restarts the daemon"
    );
    // The persisted state carries the run's mount digest forward, so the next iteration skips the remount.
    let recorded = HostState::read(&fixture.settings, &fixture.worker).unwrap();
    assert_eq!(recorded.last_mount_digest, prep.mount_digest);
    fixture
}

// On Tart a moved mount digest stops the lane IDEs around the remount, without a restart of the daemon.
#[tokio::test]
async fn a_mount_digest_mismatch_stops_the_ides_and_remounts() {
    let fixture = moved_mount_iteration(Fixture::tart_macos().await, "it-11").await;
    assert!(
        !fixture.channel().calls_containing("vm-guest-agent ide-gc").is_empty(),
        "every IDE run of the worker is stopped"
    );
    assert!(
        !fixture
            .channel()
            .calls_containing("/usr/bin/tee /vm/data/state/remount-shares.sh")
            .is_empty(),
        "the remount script is written"
    );
    assert_eq!(remounts(&fixture), 1, "the shares are actually remounted");
}

// On Docker a moved mount digest still stops the lane IDEs and still reports `ide remount`, but the guest
// sees no remount script: the shares are bind mounts, and the refresh is a settle. The scripted guest is where every
// guest command lands, and the fake `docker` log shows the backend was Docker and ran no guest command of its own.
#[tokio::test]
async fn a_mount_digest_mismatch_on_docker_settles_without_a_remount_script() {
    let fixture = moved_mount_iteration(Fixture::docker().await, "it-11d").await;
    let scripted = fixture.channel().calls_containing("remount-shares.sh");
    assert!(scripted.is_empty(), "{scripted:#?}");
    let said = fixture.stdout.text() + &fixture.stderr.text();
    assert!(said.contains("bind mounts serve fresh bytes"), "{said}");
    let calls = fixture.tart.calls();
    assert!(calls.iter().any(|call| call.starts_with("version ")), "{calls:#?}");
    assert!(!calls.iter().any(|call| call.contains("remount-shares.sh")), "{calls:#?}");
}

// A warm iteration on Docker asks whether the container is current, because a new image tag (a new guest package),
// other shares or another display need a new container. A stale create record makes the iteration recreate the
// container under its own lease and start the daemon again; the record of the old daemon is not probed.
#[tokio::test]
async fn a_warm_iteration_on_docker_recreates_a_container_of_another_declaration() {
    let (fixture, prep, _state) = iteration_fixture_over(Fixture::docker().await, "it-12d").await;
    // The new container needs a daemon start: the guest and the daemon double answer one.
    fixture.install_happy_guest();
    fixture.daemon.script().launch_digest = prep.launch_digest.clone();
    let record_path = fixture.settings.docker_create_record_path(&fixture.worker);
    let mut record: serde_json::Value = serde_json::from_slice(&std::fs::read(&record_path).unwrap()).unwrap();
    let argv = record["argv"].as_array_mut().unwrap();
    *argv.last_mut().unwrap() = json!("air-ui-worker:000000000000");
    std::fs::write(&record_path, record.to_string()).unwrap();
    let before = fixture.tart.calls().len();

    let attempt = run_warm_iteration(&fixture, false).await;
    report_of(&attempt);
    assert_eq!(attempt.ide_action, IdeAction::DaemonRestart);
    let worker = fixture.worker.as_str();
    let after = fixture.tart.calls()[before..].to_vec();
    let position = |prefix: &str| {
        after
            .iter()
            .position(|call| call.starts_with(prefix))
            .unwrap_or_else(|| panic!("no {prefix:?} call in {after:#?}"))
    };
    assert!(position(&format!("rm {worker}")) < position("create "));
    assert!(position("create ") < position(&format!("start {worker}")));
    assert!(
        !fixture.channel().calls_containing("vm-guest-agent start").is_empty(),
        "the daemon starts again on the new container"
    );
    let said = fixture.stdout.text() + &fixture.stderr.text();
    assert!(said.contains("the container's declaration changed"), "{said}");
}

// A current container is kept by a warm iteration: nothing is removed, created or started, and the daemon is reused.
#[tokio::test]
async fn a_warm_iteration_on_docker_keeps_a_current_container() {
    let (fixture, _prep, _state) = iteration_fixture_over(Fixture::docker().await, "it-13d").await;
    fixture.daemon.script().ide_running = true;
    let before = fixture.tart.calls().len();
    let attempt = run_warm_iteration(&fixture, false).await;
    report_of(&attempt);
    assert_eq!(attempt.ide_action, IdeAction::Reuse);
    let worker = fixture.worker.as_str();
    let after = fixture.tart.calls()[before..].to_vec();
    assert!(
        !after
            .iter()
            .any(|call| call.starts_with("rm ") || call.starts_with("create ") || call.starts_with(&format!("start {worker}"))),
        "{after:#?}"
    );
    assert!(
        fixture.channel().calls_containing("vm-guest-agent start").is_empty(),
        "a current container keeps its warm daemon"
    );
}

// A healthy daemon that holds no running IDE, as after an exit of the IDE, launches the IDE again: the timing line says
// `relaunch`, the decision names the reason, and no stop is sent.
#[tokio::test]
async fn a_daemon_without_a_running_ide_relaunches_it() {
    let (fixture, _, _) = iteration_fixture("it-12r").await;
    let recorded = Recorded::start(&fixture.host.reporter);
    let attempt = run_warm_iteration(&fixture, false).await;
    report_of(&attempt);
    assert_eq!(attempt.ide_action, IdeAction::Relaunch);
    assert!(attempt.timing.contains("  ide relaunch  "), "{:?}", attempt.timing);
    assert!(!fixture.daemon.saw_request("POST /ide/stop"));
    assert!(
        fixture.channel().calls_containing("vm-guest-agent start").is_empty(),
        "a relaunch keeps the daemon"
    );
    let decisions: Vec<serde_json::Value> = recorded.data_of(Kind::Decision);
    assert!(
        decisions.contains(&json!({"subject": "ide", "action": "relaunch", "reason": "the daemon holds no running IDE"})),
        "{decisions:?}"
    );
    assert!(!decisions.iter().any(|decision| decision["action"] == "reuse"), "{decisions:?}");
}

// Each iteration names the digest of each lane input in the journal, after the push that offered them.
#[tokio::test]
async fn an_iteration_names_the_digests_of_the_lane_inputs() {
    let (fixture, prep, _) = iteration_fixture("it-12l").await;
    let recorded = Recorded::start(&fixture.host.reporter);
    let attempt = run_warm_iteration(&fixture, false).await;
    report_of(&attempt);
    let digest = |index: usize| prep.lane_inputs[index].host.sha256[..12].to_owned();
    let expected = format!(
        "lane inputs by digest: fakeAgent {}, laneDocuments {}, suiteDocuments {}",
        digest(0),
        digest(1),
        digest(2)
    );
    let notes = recorded.messages_of(Kind::Note);
    assert!(notes.contains(&expected), "{notes:?}");
}

// A change of the context plugins alone leaves the IDE to the lane daemon, which compares the digest of each plugin
// directory itself: no remount, no stop, no daemon start and no IDE decision of the controller. The state records the
// plugin identity the iteration ran with.
#[tokio::test]
async fn a_change_of_the_context_plugins_alone_leaves_the_ide_to_the_lane_daemon() {
    let (fixture, prep, mut state) = iteration_fixture("it-12p").await;
    fixture.daemon.script().ide_running = true;
    state.last_plugins_digest = "plugins-before".to_owned();
    state.write(&fixture.settings, &fixture.worker).unwrap();
    let recorded = Recorded::start(&fixture.host.reporter);
    let attempt = run_warm_iteration(&fixture, false).await;
    report_of(&attempt);
    assert_eq!(attempt.ide_action, IdeAction::Reuse);
    assert!(!fixture.daemon.saw_request("POST /ide/stop"));
    assert!(
        fixture.channel().calls_containing("vm-guest-agent start").is_empty(),
        "a change of the plugins keeps the daemon"
    );
    let decisions: Vec<serde_json::Value> = recorded.data_of(Kind::Decision);
    assert!(!decisions.iter().any(|decision| decision["subject"] == "ide"), "{decisions:?}");
    assert!(!decisions.iter().any(|decision| decision["subject"] == "shares"), "{decisions:?}");
    let written = HostState::read(&fixture.settings, &fixture.worker).expect("the state is kept");
    assert_eq!(written.last_plugins_digest, prep.plugins_digest);
}

// `--fresh-ide` stops a running IDE and reports the relaunch.
#[tokio::test]
async fn fresh_ide_stops_a_running_ide() {
    let (fixture, _, _) = iteration_fixture("it-12").await;
    fixture.daemon.script().ide_running = true;
    let attempt = run_warm_iteration(&fixture, true).await;
    report_of(&attempt);
    assert_eq!(attempt.ide_action, IdeAction::Relaunch);
    assert!(fixture.daemon.saw_request("POST /ide/stop"));
}

// No healthy daemon starts one: the worker is brought to readiness first, the daemon is started, and the action says
// what happened.
#[tokio::test]
async fn no_healthy_daemon_restarts_the_daemon() {
    let fixture = Fixture::new().await;
    let prep = fixture.prepared().await;
    fixture.install_happy_guest();
    fixture.daemon.script().launch_digest = prep.launch_digest.clone();
    fixture.script_run(passing_run_lines("it-13"));
    // Readiness needs a live run process and a provisioned layout; both are the suite's to arrange.
    fixture.mark_ready().await;
    let recorded = Recorded::start(&fixture.host.reporter);
    let attempt = run_warm_iteration(&fixture, false).await;
    report_of(&attempt);
    assert_eq!(attempt.ide_action, IdeAction::DaemonRestart);
    assert_eq!(
        fixture.channel().calls_containing("vm-guest-agent start").len(),
        1,
        "the daemon is actually started"
    );
    assert!(attempt.timing.contains("ide daemon restart"), "{:?}", attempt.timing);
    let decisions: Vec<serde_json::Value> = recorded.data_of(Kind::Decision);
    assert!(
        decisions.contains(&json!({"subject": "daemon", "action": "start", "reason": "no healthy daemon"})),
        "the decision names why the daemon started: {decisions:?}"
    );
}

// A guest can still hold the JVM daemon of an older controller, whose record names its runner. A run retires that
// daemon and starts the lane daemon, and it does not refuse `daemon_protocol_unsupported`.
#[tokio::test]
async fn a_leftover_jvm_daemon_is_retired_and_the_lane_daemon_started() {
    let fixture = Fixture::new().await;
    let prep = fixture.prepared().await;
    fixture.install_happy_guest();
    let state = fixture.seed_healthy_daemon(&prep);
    let path = HostState::path(&fixture.settings, &fixture.worker);
    let mut record: serde_json::Value = serde_json::from_str(&std::fs::read_to_string(&path).unwrap()).unwrap();
    record["runner"] = json!("jvm");
    std::fs::write(&path, record.to_string()).unwrap();
    assert_eq!(HostState::read(&fixture.settings, &fixture.worker), Some(state));
    {
        let mut script = fixture.daemon.script();
        script.protocol_version = RETIRED_JVM_PROTOCOL_VERSION;
        script.protocol_after_shutdown = Some(wire::PROTOCOL_VERSION);
    }
    fixture.script_run(passing_run_lines("it-13r"));
    fixture.mark_ready().await;
    let attempt = run_warm_iteration(&fixture, false).await;
    report_of(&attempt);
    assert_eq!(attempt.ide_action, IdeAction::DaemonRestart);
    assert!(fixture.daemon.saw_request("POST /shutdown"), "the JVM daemon is retired");
    assert_eq!(
        fixture.channel().calls_containing("vm-guest-agent start").len(),
        1,
        "the lane daemon is started"
    );
}

// A restart for a moved launch keeps the IDE of the product on a worker whose refresh unmounts nothing: the gc keeps
// the product, the timing line says `keep`, and the decision names the kept IDE.
#[tokio::test]
async fn a_restart_keeps_the_ide_of_the_product_on_docker() {
    let (fixture, prep, _) = iteration_fixture_over(Fixture::docker().await, "it-16d").await;
    fixture.install_happy_guest();
    // The recorded daemon answers for another launch of the same product, so the iteration restarts it.
    let mut recorded_state = fixture.daemon.host_state("run-ui-daemon-stale", "launch-stale");
    recorded_state.last_product_digest = prep.product_digest.clone();
    recorded_state.last_mount_digest = prep.mount_digest.clone();
    recorded_state.write(&fixture.settings, &fixture.worker).unwrap();
    // The new daemon answers for this launch from its supervisor start on.
    let daemon = Arc::clone(&fixture.daemon);
    let launch = prep.launch_digest.clone();
    fixture.on(
        "start",
        handler(move |argv, _| {
            daemon.script().launch_digest.clone_from(&launch);
            Ok(agent_reply("start", &run_state(argv_value(argv, "--run"), "running")))
        }),
    );
    fixture.on(
        "ide-gc",
        answer_text(r#"{"stopped":[],"kept":[{"launchKey":"launch-key-1","runId":"run-ide-launch-key-1"}],"removed":[]}"#),
    );
    let recorded = Recorded::start(&fixture.host.reporter);

    let attempt = run_warm_iteration(&fixture, false).await;
    report_of(&attempt);
    assert_eq!(attempt.ide_action, IdeAction::Keep);
    assert!(attempt.timing.contains("  ide keep  "), "{:?}", attempt.timing);
    fixture.assert_one_ide_gc(&format!("--keep-product {}", prep.product_digest));
    let decisions: Vec<serde_json::Value> = recorded.data_of(Kind::Decision);
    assert!(
        decisions.contains(&json!({"subject": "ide", "action": "keep", "reason": "the product did not change"})),
        "{decisions:?}"
    );
}

// The daemon quits its IDE, the guest agent stops every other one and owns each process: the share refresh waits for
// the supervisor to report every IDE run finished, and the iteration refuses while one still runs.
#[tokio::test]
async fn a_remount_refuses_while_a_lane_ide_still_runs() {
    let (fixture, _prep, mut state) = iteration_fixture("it-17").await;
    state.last_mount_digest = "something-else".to_owned();
    state.write(&fixture.settings, &fixture.worker).unwrap();
    fixture.on("sh", answer_text("/vm/data/ide/launch-key-1\n"));
    fixture.on(
        "active",
        handler(|argv, _| {
            let holder = (argv_value(argv, "--root") == "/vm/data/ide/launch-key-1").then_some("run-ide-lane");
            Ok(active_reply(holder))
        }),
    );
    let attempt = run_warm_iteration(&fixture, false).await;
    let error = error_of(&attempt);
    assert_eq!((error.code.as_ref(), error.exit), (REMOUNT_IDE_RUNNING, Exit::SOFTWARE));
    assert!(
        error.message.contains("run-ide-lane in /vm/data/ide/launch-key-1"),
        "{}",
        error.message
    );
    assert!(fixture.daemon.saw_request("POST /ide/stop"));
    assert_eq!(remounts(&fixture), 0, "nothing is unmounted under a live IDE");
}

// A stream that ends before `runStarted` is a refusal carrying the report-unavailable detail: no iteration id means
// no result can be addressed safely.
#[tokio::test]
async fn a_stream_without_an_iteration_id_refuses_with_report_unavailable() {
    let (fixture, _, _) = iteration_fixture("unused").await;
    fixture.daemon.script().run_lines = vec!["nothing but stdout noise".to_owned()];
    let attempt = run_warm_iteration(&fixture, false).await;
    let error = error_of(&attempt);
    assert_eq!(error.code, "daemon_run_failed");
    assert!(
        error.message.contains("ended before identifying its iteration"),
        "{:?}",
        error.message
    );
    assert!(error.message.contains("\nbuild "), "the refusal still ends with the timing line");
    let details = error.details().unwrap();
    assert!(details["report"].is_null());
    assert!(
        details["reportUnavailable"]
            .as_str()
            .unwrap()
            .contains("runStarted was not received")
    );
    assert!(
        attempt.execution.is_some(),
        "the events read are the attempt's evidence even when it failed"
    );
    assert!(attempt.report.is_none());
}

// A failure anywhere inside becomes the attempt's error, as a value: the attempt is an answer, not an unwound stack.
#[tokio::test]
async fn an_unclassified_failure_becomes_internal_error() {
    let (fixture, _, _) = iteration_fixture("it-14").await;
    fixture.on("df", handler(|_, _| Err(Refusal::internal("deadline exceeded"))));
    let attempt = run_warm_iteration(&fixture, false).await;
    let error = error_of(&attempt);
    assert_eq!((error.code.as_ref(), error.exit), ("internal_error", Exit::FAILURE));
    assert!(attempt.report.is_none());
}
