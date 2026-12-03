//! The daemon verbs: the grammar, warm, status, stop, log, start and the phase table.

use pretty_assertions::assert_eq;

use super::*;

// The grammar rejects an extra argument and an unknown verb before anything runs, and names the verbs: `daemon warm
// --backend docker` is a plausible mistake, and it must cost a message rather than a lane build.
#[test]
fn the_daemon_grammar_refuses_arguments_and_unknown_verbs() {
    let parse = |argv: &[&str]| DaemonProbe::try_parse_from(std::iter::once("daemon").chain(argv.iter().copied()));
    let extra = parse(&["warm", "--backend"]).unwrap_err().to_string();
    assert!(extra.contains("unexpected argument '--backend'"), "{extra}");
    let bogus = parse(&["bogus", "extra"]).unwrap_err().to_string();
    assert!(bogus.contains("unrecognized subcommand 'bogus'"), "{bogus}");
    for (word, verb) in [
        ("start", DaemonVerb::Start),
        ("restart", DaemonVerb::Restart),
        ("status", DaemonVerb::Status),
        ("stop", DaemonVerb::Stop),
        ("log", DaemonVerb::Log),
        ("warm", DaemonVerb::Warm),
    ] {
        assert_eq!(parse(&[word]).unwrap().verb, verb);
        assert_eq!(verb.as_str(), word);
    }
}

// --- daemon warm -------------------------------------------------------------------------------------------------

// The verb's reason for existing: warming touches no worker, so it is answered before the receipt is resolved. The
// second half is the contrast that makes that a decision rather than an accident - every other verb refuses
// without one.
#[tokio::test]
async fn daemon_warm_needs_no_lease_file() {
    let fixture = Fixture::new().await;
    let ctx = Ctx::background();
    let outcome = fixture.host.command_daemon(&ctx, DaemonVerb::Warm, None).await.unwrap();
    assert!(outcome.text.starts_with("warmed docker "), "{:?}", outcome.text);
    for verb in [
        DaemonVerb::Start,
        DaemonVerb::Restart,
        DaemonVerb::Status,
        DaemonVerb::Stop,
        DaemonVerb::Log,
    ] {
        let failure = refusal(fixture.host.command_daemon(&ctx, verb, None).await);
        assert_eq!(failure.code, "lease_file_required", "daemon {}", verb.as_str());
    }
}

// A warm is the host build and the stamp over its outputs, and nothing else: no guest call, one build, into the
// scope every worker of the pool reads rather than one worker's own.
#[tokio::test]
async fn daemon_warm_reports_the_build_identities_and_touches_no_guest() {
    let fixture = Fixture::new().await;
    let ctx = Ctx::background();
    let outcome = fixture.host.command_daemon(&ctx, DaemonVerb::Warm, None).await.unwrap();
    // An unrouted verb answers exit 0 rather than failing, so a warm that reached the guest would pass silently if
    // the channel were not asked what it was called with.
    assert!(fixture.channel().calls().is_empty(), "warming reached the guest");
    assert_eq!(fixture.bazel.build_calls(), 1, "a warm is one host build");
    assert_eq!(outcome.data["worker"], json!(null), "the payload names no worker, as null");
    assert_eq!(outcome.data["config"], "docker");
    assert_eq!(outcome.data["guestOs"], "linux");
    // The reference stamp, through the same call a `daemon start` makes.
    let built = fixture
        .host
        .prepare_build(&ctx, &BuildScope::pool(&fixture.settings).unwrap())
        .await
        .unwrap();
    for (key, digest) in [
        ("launchDigest", &built.launch_digest),
        ("productDigest", &built.product_digest),
        ("mountDigest", &built.mount_digest),
    ] {
        assert_eq!(outcome.data[key], json!(digest), "{key}");
    }
    assert_eq!(outcome.data.get("runtimeDigest"), None, "the payload names no runtime digest");
    assert!(
        outcome
            .text
            .starts_with(&format!("warmed docker {} in ", &built.launch_digest[..12]))
            && outcome.text.ends_with('s')
            && !outcome.text.contains('\n'),
        "one line naming the configuration, the digest and the cost: {:?}",
        outcome.text
    );
    // The shared scope, not the worker's: the digest cache this warmed is what the next worker's start reads.
    assert!(fixture.settings.runtime_root.join("shared-build/host-build.log").is_file());
    assert!(!fixture.settings.worker_dir(&fixture.worker).join("host-build.log").exists());
}

// `daemon status` reports a healthy daemon's own account, and "no healthy daemon" otherwise. A record of an older
// controller can name the runner of its daemon, and the status reads past it.
#[tokio::test]
async fn command_daemon_status_reports_the_daemons_own_account() {
    let fixture = Fixture::new().await;
    let receipt = fixture.lease_receipt();
    let ctx = Ctx::background();
    let outcome = fixture.host.command_daemon(&ctx, DaemonVerb::Status, Some(&receipt)).await.unwrap();
    assert_eq!(outcome.text, "no healthy daemon");
    assert_eq!(outcome.data["reachable"], json!(false));
    let prep = fixture.prepared().await;
    let state = fixture.seed_healthy_daemon(&prep);
    let path = HostState::path(&fixture.settings, &fixture.worker);
    let mut record: Value = serde_json::from_str(&std::fs::read_to_string(&path).unwrap()).unwrap();
    record["runner"] = json!("jvm");
    std::fs::write(&path, record.to_string()).unwrap();
    fixture.daemon.script().iteration_count = 4;
    let outcome = fixture.host.command_daemon(&ctx, DaemonVerb::Status, Some(&receipt)).await.unwrap();
    assert_eq!(outcome.text, format!("daemon={}\nide=stopped\niterations=4", state.run_id));
    assert_eq!(outcome.data["reachable"], json!(true));
    assert_eq!(outcome.data["daemon"]["runId"], json!(state.run_id));
    assert_eq!(outcome.data["daemon"].get("runner"), None);
    assert_eq!(outcome.data["status"]["iterationCount"], json!(4));
}

/// `daemon stop` on the first worker, with the receipt of the lease of the suite.
async fn daemon_stop(fixture: &Fixture) -> Result<Outcome, Refusal> {
    let receipt = fixture.lease_receipt();
    fixture
        .host
        .command_daemon(&Ctx::background(), DaemonVerb::Stop, Some(&receipt))
        .await
}

/// A [`daemon_stop`] that must answer.
async fn daemon_stopped(fixture: &Fixture) -> Outcome {
    daemon_stop(fixture).await.unwrap_or_else(|refusal| panic!("{refusal:?}"))
}

/// A [`daemon_stop`] that stopped the recorded run `run_id` and removed its record.
async fn daemon_stopped_the_recorded_run(fixture: &Fixture, run_id: &str) -> Outcome {
    let outcome = daemon_stopped(fixture).await;
    assert_eq!(outcome.text, "stopped");
    assert_eq!(outcome.data["stopped"], json!(run_id));
    assert_eq!(HostState::read(&fixture.settings, &fixture.worker), None);
    outcome
}

/// A [`daemon_stop`] against a supervisor that never finishes the cancelled run: the refusal `daemon_retire_failed`.
async fn daemon_stop_with_a_cancel_that_never_finishes(fixture: &Fixture) -> Refusal {
    fixture.on(
        "cancel",
        handler(|argv, _| Ok(agent_reply("cancel", &run_state(argv_value(argv, "--run"), "running")))),
    );
    let failure = refused_with(daemon_stop(fixture).await, "daemon_retire_failed", Exit::SOFTWARE);
    assert!(failure.message.contains("`daemon stop`"), "{}", failure.message);
    failure
}

/// The answer of the guest when no run holds the slot.
fn answer_no_active_run(fixture: &Fixture) {
    fixture
        .tart
        .answer_exec_verb("active", agent_envelope("active", &json!({"active": null})));
}

// `daemon stop` retires the state and says which run it stopped.
#[tokio::test]
async fn command_daemon_stop_retires_the_state() {
    let fixture = Fixture::new().await;
    let prep = fixture.prepared().await;
    let state = fixture.seed_healthy_daemon(&prep);
    fixture.install_slot_double(None);
    daemon_stopped_the_recorded_run(&fixture, &state.run_id).await;
    assert!(fixture.daemon.saw_request("POST /shutdown"));
    // A run whose controller died before its own removal left its secret files; the stop removes the directory.
    let removal = format!("/bin/rm -rf -- {}", fixture.settings.vm_run_secrets);
    assert!(fixture.channel().saw_call_containing(&removal), "{:#?}", fixture.channel().lines());
    // A lane IDE outlives the daemon run, so the stop asks the guest agent to stop every one.
    assert!(
        fixture
            .channel()
            .saw_call_containing("vm-guest-agent ide-gc --root /vm/data/ide --stop-all"),
        "{:#?}",
        fixture.channel().lines()
    );
}

// Without a record, `daemon stop` asks the supervisor what holds the slot: it retires a daemon run, says so when
// there is nothing to stop, and refuses any other run.
#[tokio::test]
async fn a_daemon_stop_without_a_record_retires_the_daemon_run_in_the_slot() {
    let cancels = |fixture: &Fixture| fixture.channel().calls_containing("vm-guest-agent cancel");

    let fixture = Fixture::new().await;
    let slot = fixture.install_slot_double(Some("run-ui-daemon-orphan"));
    let outcome = daemon_stopped(&fixture).await;
    assert_eq!(outcome.text, "stopped");
    assert_eq!(outcome.data["stopped"], json!("run-ui-daemon-orphan"));
    let sent = cancels(&fixture);
    assert!(sent.len() == 1 && sent[0].contains("--run run-ui-daemon-orphan"), "{sent:?}");
    assert_eq!(*slot.lock().unwrap(), None);

    let fixture = Fixture::new().await;
    fixture.install_slot_double(None);
    let outcome = daemon_stopped(&fixture).await;
    assert_eq!(outcome.text, "no daemon to stop");
    assert_eq!(outcome.data["stopped"], Value::Null);

    let fixture = Fixture::new().await;
    fixture.install_slot_double(Some("run-flow-1"));
    let failure = refusal(daemon_stop(&fixture).await);
    assert_eq!((failure.code.as_ref(), failure.exit), ("run_active", Exit::FAILURE));
    assert!(failure.message.contains("cannot stop the daemon"), "{}", failure.message);
    assert_eq!(cancels(&fixture), Vec::<String>::new());

    // A supervisor that does not finish the run is a refusal, never a "stopped".
    let fixture = Fixture::new().await;
    fixture.install_slot_double(Some("run-ui-daemon-orphan"));
    let failure = daemon_stop_with_a_cancel_that_never_finishes(&fixture).await;
    assert!(failure.message.contains("run-ui-daemon-orphan"), "{}", failure.message);
}

// A recorded run the supervisor will not finish refuses `daemon stop` and keeps the record: dropping it and then
// failing in the slot check is how a live daemon run became one no record names.
#[tokio::test]
async fn a_daemon_stop_that_cannot_retire_the_recorded_run_keeps_the_record() {
    let fixture = Fixture::new().await;
    let prep = fixture.prepared().await;
    let state = fixture.seed_healthy_daemon(&prep);
    fixture.install_slot_double(Some("run-ui-daemon-seeded"));
    let failure = daemon_stop_with_a_cancel_that_never_finishes(&fixture).await;
    assert_eq!(failure.details(), Some(json!({ "runId": state.run_id })));
    assert_eq!(HostState::read(&fixture.settings, &fixture.worker), Some(state));
    assert_eq!(
        fixture.channel().calls_containing("vm-guest-agent cancel").len(),
        1,
        "the unrecorded-run retire did not run a second cancel"
    );
}

// A worker that runs nothing holds no daemon, because the stop of a container ends every process of its guest. So
// `daemon stop` forgets the record and sends no guest command, as a release of such a worker does. Before, the cancel
// went into the stopped container, which answered exit 1 in plain text, and the stop refused `daemon_retire_failed`.
#[tokio::test]
async fn a_daemon_stop_of_a_stopped_worker_forgets_the_record_and_sends_no_guest_command() {
    let fixture = Fixture::docker().await;
    let prep = fixture.prepared().await;
    let state = fixture.seed_healthy_daemon(&prep);
    let outcome = daemon_stopped_the_recorded_run(&fixture, &state.run_id).await;
    assert_eq!(outcome.data["workerWasStopped"], json!(true));
    assert!(fixture.channel().lines().is_empty(), "{:#?}", fixture.channel().lines());
    assert!(!fixture.daemon.saw_request("POST /shutdown"));

    // Without a record, nothing is left to forget.
    let outcome = daemon_stopped(&fixture).await;
    assert_eq!(outcome.text, "no daemon to stop");
    assert_eq!(outcome.data["stopped"], Value::Null);
    assert!(fixture.channel().lines().is_empty(), "{:#?}", fixture.channel().lines());
}

/// The fake's recorded `tart exec` calls into the first worker, joined by spaces.
fn guest_execs(fixture: &Fixture) -> Vec<String> {
    fixture
        .tart
        .calls()
        .into_iter()
        .filter(|call| call.starts_with(&format!("exec {} ", fixture.worker)))
        .collect()
}

/// The fake the Tart backend resolved, as the gate would have: through Bazel, to its real path.
fn assert_resolved_the_fake(fixture: &Fixture) {
    let fake = avl_host_sys::fs::real_path(fixture.tart.executable()).unwrap();
    assert_eq!(fixture.manager.tart_executable(), Some(fake.as_path()));
}

// `daemon stop` never passes the Tart gate, and live it spawned `["", "exec", ...]`: an argv with no executable. Over
// the production guest channel with no `TART_BIN`, its slot check reaches the guest of a running worker through the
// pinned Tart.
#[tokio::test]
async fn a_daemon_stop_reaches_the_guest_through_the_pinned_tart_without_a_record() {
    let fixture = Fixture::over_hypervisor().await;
    fixture.read_as_running(&fixture.worker).await;
    answer_no_active_run(&fixture);
    let outcome = daemon_stopped(&fixture).await;
    assert_eq!(outcome.text, "no daemon to stop");
    assert_eq!(outcome.data["stopped"], Value::Null);
    let execs = guest_execs(&fixture);
    assert!(execs.iter().any(|call| call.contains("vm-guest-agent active --root")), "{execs:?}");
    assert_resolved_the_fake(&fixture);
}

// The recorded case of the same trap: the cancel went out with no executable, its failure was swallowed, the record
// was deleted, and the verb exited 1. Through the pinned Tart the cancel reaches the guest and the verb stops it.
#[tokio::test]
async fn a_daemon_stop_retires_a_recorded_daemon_through_the_pinned_tart() {
    let fixture = Fixture::over_hypervisor().await;
    fixture.read_as_running(&fixture.worker).await;
    let prep = fixture.prepared().await;
    let state = fixture.seed_healthy_daemon(&prep);
    fixture
        .tart
        .answer_exec_verb("cancel", agent_envelope("cancel", &run_state(&state.run_id, "finished")));
    answer_no_active_run(&fixture);
    daemon_stopped_the_recorded_run(&fixture, &state.run_id).await;
    // The stop swallows a failed `/shutdown`, so the double's requests are the only trace of one.
    assert!(
        fixture.daemon.saw_request("POST /shutdown"),
        "the daemon double saw {:?}",
        fixture.daemon.script().requests
    );
    let execs = guest_execs(&fixture);
    let cancel = execs
        .iter()
        .position(|call| call.contains("vm-guest-agent cancel") && call.contains(&format!("--run {}", state.run_id)))
        .unwrap_or_else(|| panic!("no cancel: {execs:?}"));
    let active = execs
        .iter()
        .position(|call| call.contains("vm-guest-agent active"))
        .unwrap_or_else(|| panic!("no slot check: {execs:?}"));
    assert!(cancel < active, "{execs:?}");
    assert_resolved_the_fake(&fixture);
}

// `daemon log` is the other verb that never passes the gate; it reads the supervisor's tail through the pinned Tart.
#[tokio::test]
async fn daemon_log_reaches_the_guest_through_the_pinned_tart() {
    let fixture = Fixture::over_hypervisor().await;
    let receipt = fixture.lease_receipt();
    let prep = fixture.prepared().await;
    let state = fixture.seed_healthy_daemon(&prep);
    fixture.tart.answer_exec_verb(
        "log",
        agent_envelope(
            "log",
            &json!({"runId": state.run_id, "logPath": "/vm/log", "content": "line\n", "truncated": false}),
        ),
    );
    let outcome = fixture
        .host
        .command_daemon(&Ctx::background(), DaemonVerb::Log, Some(&receipt))
        .await
        .unwrap_or_else(|refusal| panic!("{refusal:?}"));
    assert_eq!(outcome.text, "line");
    assert!(
        guest_execs(&fixture).iter().any(|call| call.contains("vm-guest-agent log")),
        "{:?}",
        fixture.tart.calls()
    );
    assert_resolved_the_fake(&fixture);
}

// An interrupted `daemon stop` keeps the record and does not say "stopped": the interrupt fails both stops before
// either happened, and without the record the next `run` cannot recognise the daemon run still in the slot.
#[tokio::test]
async fn an_interrupted_daemon_stop_keeps_the_state() {
    let fixture = Fixture::new().await;
    let receipt = fixture.lease_receipt();
    let prep = fixture.prepared().await;
    let state = fixture.seed_healthy_daemon(&prep);
    // The Ctrl-C lands while the supervisor cancel is in flight, which it then fails, as a signalled exec does.
    let interrupts = fixture.interrupts.clone();
    fixture.on(
        "cancel",
        handler(move |_, _| {
            interrupts.deliver(Signal::Interrupt);
            Ok(avl_host_sys::Captured {
                exit_code: 130,
                ..avl_host_sys::Captured::default()
            })
        }),
    );
    let failure = refusal(
        fixture
            .host
            .command_daemon(&fixture.interrupts.context(), DaemonVerb::Stop, Some(&receipt))
            .await,
    );
    assert_eq!((failure.code.as_ref(), failure.exit), ("daemon_stop_interrupted", Exit::SOFTWARE));
    assert!(failure.message.contains("SIGINT"), "{}", failure.message);
    assert_eq!(HostState::read(&fixture.settings, &fixture.worker), Some(state));
}

// `daemon log` refuses without a daemon, and otherwise trims exactly one trailing newline from the supervisor's tail.
#[tokio::test]
async fn command_daemon_log_trims_exactly_one_trailing_newline() {
    let fixture = Fixture::new().await;
    let receipt = fixture.lease_receipt();
    let ctx = Ctx::background();
    let failure = refusal(fixture.host.command_daemon(&ctx, DaemonVerb::Log, Some(&receipt)).await);
    assert_eq!((failure.code.as_ref(), failure.exit), ("daemon_missing", Exit::USAGE));
    let prep = fixture.prepared().await;
    fixture.seed_healthy_daemon(&prep);
    fixture.on(
        "log",
        handler(|argv, _| {
            Ok(agent_reply(
                "log",
                &json!({"runId": argv_value(argv, "--run"), "logPath": "/vm/log",
                    "content": "line1\nline2\n\n", "truncated": false}),
            ))
        }),
    );
    let outcome = fixture.host.command_daemon(&ctx, DaemonVerb::Log, Some(&receipt)).await.unwrap();
    assert_eq!(outcome.text, "line1\nline2\n");
    assert_eq!(fixture.channel().calls_containing("--tail 200").len(), 1);
}

// `daemon start` runs the whole boot under one phase table and reports the endpoint plus the table.
#[tokio::test]
async fn command_daemon_start_reports_the_endpoint_and_phases() {
    let fixture = Fixture::new().await;
    let receipt = fixture.lease_receipt();
    let prep = fixture.prepared().await;
    fixture.install_happy_guest();
    fixture.daemon.script().launch_digest = prep.launch_digest.clone();
    fixture.mark_ready().await;
    let outcome = fixture
        .host
        .command_daemon(&Ctx::background(), DaemonVerb::Start, Some(&receipt))
        .await
        .unwrap();
    assert!(
        outcome.text.starts_with("daemon=run-ui-daemon-")
            && outcome
                .text
                .contains(&format!("\nendpoint={}:{}\n", fixture.worker, fixture.daemon.port()))
            && outcome.text.contains("phases ("),
        "{}",
        outcome.text
    );
    for name in ["host-paths", "worker-ready", "prepare-build", "boot-poll"] {
        assert!(outcome.text.contains(name), "the table names {name}:\n{}", outcome.text);
    }
    assert_eq!(
        (&outcome.data["worker"], &outcome.data["port"]),
        (&json!(fixture.worker), &json!(fixture.daemon.port()))
    );
    assert_eq!(outcome.data.get("runtimeDigest"), None, "the payload names no runtime digest");
    assert_eq!(outcome.data["productDigest"], json!(prep.product_digest));
    assert_ne!(outcome.data["phases"].as_array().unwrap().as_slice(), Vec::<Value>::new());
    assert!(
        fixture.stderr.text().contains(r#""event":"daemonPhases""#),
        "the structured mirror of the table is published as progress"
    );
}

// The table: the total, one row per phase with its name and elapsed aligned, and each column only when the phase has
// something to say in it.
#[test]
fn the_phase_table_aligns_its_rows_and_rounds_to_a_tenth() {
    let table = render_phase_table(&[
        Timing {
            name: "boot-poll".to_owned(),
            elapsed_ms: 30_250,
            guest_calls: 20,
            guest_ms: 1_234,
            poll_iterations: Some(10),
            last_unsuccessful_probe_ms: Some(27_250),
            ..Timing::default()
        },
        Timing {
            name: "x".to_owned(),
            elapsed_ms: 940,
            host_calls: 1,
            host_ms: 940,
            ..Timing::default()
        },
    ]);
    assert_eq!(
        table,
        [
            "phases (31.2s total)",
            "  boot-poll            30.2s  guest 20x 1.2s  poll 10x  slept 3.0s  other 29.0s",
            "  x                     0.9s  host 1x 0.9s",
        ]
        .join("\n")
    );
}

// The slowest guest call is rendered beside the guest column it breaks down, and only when the phase made one.
#[test]
fn the_phase_table_names_the_slowest_guest_call_beside_the_guest_column() {
    let skeleton = "tart exec … /vm/agent ide-gc";
    let table = render_phase_table(&[
        Timing {
            name: "ide-gc".to_owned(),
            elapsed_ms: 11_000,
            guest_calls: 2,
            guest_ms: 10_900,
            slowest_guest_call_ms: Some(10_600),
            slowest_guest_call: Some(skeleton.to_owned()),
            ..Timing::default()
        },
        Timing {
            name: "host-paths".to_owned(),
            elapsed_ms: 100,
            host_calls: 1,
            host_ms: 100,
            ..Timing::default()
        },
    ]);
    assert!(table.contains(&format!("guest 2x 10.9s  slowest {skeleton} 10.6s")), "{table}");
    assert!(
        table
            .lines()
            .filter(|line| line.contains("host-paths"))
            .all(|line| !line.contains("slowest")),
        "{table}"
    );
}
