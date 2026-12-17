//! The evidence of an iteration: the failures, the traces, the hypervisor gate, the tree and the pushed files.

use pretty_assertions::assert_eq;

use super::*;

/// The pack verb, as the fake channel matches it in an argv.
const TRACE_PACK_READY_VERB: &str = AgentVerb::TracePackReady.as_str();

// Evidence file names join the last two guest path segments with `_` and sanitize the rest, so
// `001_heartbeat/dialog0.png` and `005_heartbeat/dialog0.png` stay distinct; a file that cannot be fetched is recorded
// with its reason, never dropped.
#[tokio::test]
async fn evidence_names_join_the_last_two_segments_and_failures_are_recorded() {
    let (fixture, _, state) = iteration_fixture("it-18").await;
    let events = vec![RunEvent::synthesized(RunEventKind::WatchdogExpired(WatchdogExpired {
        reason: "active_execution_timeout".to_owned(),
        deadline: "t".to_owned(),
        expired_at: "t".to_owned(),
        detail: None,
        active_execution: None,
        evidence: vec![
            "/vm/out/001_heartbeat/dialog0.png".to_owned(),
            "/vm/out/002 heartbeat/dial og.png".to_owned(),
        ],
    }))];
    assert_eq!(evidence_name("/vm/out/001_heartbeat/dialog0.png"), "001_heartbeat_dialog0.png");
    assert_eq!(evidence_name("/vm/out/002 heartbeat/dial og.png"), "002-heartbeat_dial-og.png");
    let ctx = Ctx::background();
    answer_pull(&fixture.tart, b"png-bytes");
    let artifacts = fixture
        .host
        .pull_run_evidence(&ctx, &fixture.worker, &state.run_id, "it-18", &events)
        .await
        .unwrap();
    let names: Vec<_> = artifacts
        .iter()
        .map(|artifact| {
            let path = artifact.artifact_path.as_deref().expect("a fetched artifact");
            Path::new(path).file_name().unwrap().to_string_lossy().into_owned()
        })
        .collect();
    assert_eq!(names, ["001_heartbeat_dialog0.png", "002-heartbeat_dial-og.png"]);

    fixture.tart.answer(Answer::ReadFileFails, "1");
    let failed = fixture
        .host
        .pull_run_evidence(&ctx, &fixture.worker, &state.run_id, "it-18b", &events)
        .await
        .unwrap();
    assert_eq!(failed.len(), 2, "a failed fetch is recorded, never dropped");
    assert!(failed[0].error.is_some() && failed[0].artifact_path.is_none(), "{failed:?}");
}

// --- the scenario traces -----------------------------------------------------------------------------------------

/// A zip that holds one bundle, found by its spans, the way the guest agent packs one.
fn bundle_zip(entry: &str) -> Vec<u8> {
    let mut writer = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
    for name in [SPANS_FILE, VIDEO_FILE] {
        writer
            .start_file(format!("{entry}{name}"), zip::write::SimpleFileOptions::default())
            .unwrap();
        writer.write_all(b"{}\n").unwrap();
    }
    writer.finish().unwrap().into_inner()
}

/// A warm iteration whose lane recorded traces, armed by [`arm_traces`].
async fn traces_fixture(iteration_id: &str) -> (Fixture, Arc<Mutex<Vec<Vec<String>>>>) {
    let (fixture, _, _) = iteration_fixture(iteration_id).await;
    let packed = arm_traces(&fixture, iteration_id);
    (fixture, packed)
}

/// Arms `fixture` for one iteration whose lane recorded traces: the daemon streams the iteration, the guest reports
/// the iteration's trace directory, the agent's pack verb packs one bundle on its first call and nothing after, and
/// the pull answers that bundle's zip. A test arms it again for each of its cases. Answers the argv of every pack.
fn arm_traces(fixture: &Fixture, iteration_id: &str) -> Arc<Mutex<Vec<Vec<String>>>> {
    fixture.script_run(passing_run_lines(iteration_id));
    fixture.on("test", answer_exit(0));
    let packed: Arc<Mutex<Vec<Vec<String>>>> = Arc::default();
    fixture.on(TRACE_PACK_READY_VERB, {
        let packed = Arc::clone(&packed);
        handler(move |argv, _| {
            let mut packed = packed.lock().unwrap();
            packed.push(argv.to_vec());
            // The whole pack report the agent writes, so a field the controller newly requires fails here.
            let report = if packed.len() == 1 {
                let all = argv.last().is_some_and(|last| last == "--all");
                let destination = &argv[argv.len() - if all { 4 } else { 3 }];
                Report {
                    destination: Some(destination.into()),
                    packed: vec!["run-1/AirTest/opens".to_owned()],
                    ..Report::default()
                }
            } else {
                Report::default()
            };
            let data = serde_json::to_value(report).unwrap();
            Ok(agent_reply(TRACE_PACK_READY_VERB, &data))
        })
    });
    fixture.tart.forget(Answer::ReadFileFails);
    answer_pull(&fixture.tart, &bundle_zip("run-1/AirTest/opens/"));
    packed
}

// An iteration's finished traces are packed where the daemon put them, pulled into the run's directory as they
// arrive, named on the report with their bundles, and published as `traceReady` with the viewer's id.
#[tokio::test]
async fn an_iteration_pulls_its_traces_into_the_run() {
    let (fixture, packed) = traces_fixture("it-30").await;
    let recorded = Recorded::start(&fixture.host.reporter);
    let attempt = run_warm_iteration(&fixture, false).await;
    let report = report_of(&attempt);
    let guest_directory = format!("/vm/data/daemon/iterations/it-30/{ROOT_DIR_NAME}");
    let packed = packed.lock().unwrap().clone();
    assert!(
        packed[0].join(" ").contains(&format!(
            "{TRACE_PACK_READY_VERB} {guest_directory} {guest_directory}-001.zip {guest_directory}.ledger"
        )),
        "the pack verb was asked {packed:?}"
    );
    assert_eq!(
        packed.last().unwrap().last().map(String::as_str),
        Some("--all"),
        "the last pull takes the unfinished bundles"
    );
    assert_eq!(
        fixture
            .channel()
            .options_for_call_containing(TRACE_PACK_READY_VERB)
            .map(|options| options.timeout),
        Some(TRACE_PACK_TIMEOUT),
        "the pack is bounded by its own timeout"
    );
    let want = fscopy::resolve_links(&fixture.settings.runtime_root.join("runs/suite-run-1/traces/it-30"))
        .unwrap()
        .join("001.zip")
        .to_string_lossy()
        .into_owned();
    assert_eq!(report.trace_archives.len(), 1, "{:?}", report.trace_archives);
    assert_eq!(report.trace_archives[0].path, want);
    let bundles = &report.trace_archives[0].bundles;
    assert_eq!(bundles.len(), 1, "{bundles:?}");
    assert_eq!(bundles[0].id, bundle_id(SourceKind::Zip, &want, "run-1/AirTest/opens/"));
    assert_eq!(
        (bundles[0].test_class.as_str(), bundles[0].scenario.as_str(), bundles[0].has_video),
        ("AirTest", "opens", true)
    );
    assert_eq!(report.traces_error, None);
    let ready: Vec<avl_wire::progress::TraceReady> = recorded.data_of(Kind::TraceReady);
    assert_eq!(ready.len(), 1, "one traceReady per bundle: {ready:?}");
    assert_eq!(
        (ready[0].bundle_id.as_str(), ready[0].zip.as_str(), ready[0].iteration_id.as_str()),
        (bundles[0].id.as_str(), want.as_str(), "it-30")
    );
    assert!(
        fixture.tart.saw_call_containing(&format!("{guest_directory}-001.zip")),
        "the zip the agent wrote is the file that was pulled"
    );
    let (_, path) = attempt.report.as_ref().unwrap();
    let persisted = decode_run_report(&std::fs::read(path).unwrap()).unwrap();
    assert_eq!(persisted.trace_archives[0].path, want);
    assert_eq!(report.status, Status::Passed, "the run's verdict is its own");
}

// Every way the traces can fail to arrive is the report's `tracesError`, and none of them is a failed iteration or a
// different verdict: a trace explains a run, and an explanation that did not arrive does not change what the run did.
#[tokio::test]
async fn a_traces_failure_is_recorded_and_never_the_verdict() {
    type Arrange = fn(&Fixture);
    let cases: [(&str, Arrange, &str); 4] = [
        (
            "the probe cannot reach the guest",
            |fixture| {
                fixture.on("test", handler(|_, _| Err(Refusal::internal("deadline exceeded"))));
            },
            "cannot ask whether",
        ),
        (
            "the probe answers neither yes nor no",
            |fixture| fixture.on("test", answer_exit(2)),
            "exited with 2",
        ),
        (
            "the agent refuses to pack",
            |fixture| {
                fixture.on(
                    TRACE_PACK_READY_VERB,
                    handler(|_, _| {
                        Ok(avl_host_sys::Captured {
                            exit_code: 70,
                            stderr: "no space left on device".to_owned(),
                            ..avl_host_sys::Captured::default()
                        })
                    }),
                );
            },
            TRACE_PACK_READY_VERB,
        ),
        (
            "the pull fails",
            |fixture| fixture.tart.answer(Answer::ReadFileFails, "1"),
            "-001.zip",
        ),
    ];
    let (fixture, _, _) = iteration_fixture("it-40").await;
    for (index, (what, arrange, says)) in cases.into_iter().enumerate() {
        arm_traces(&fixture, &format!("it-4{index}"));
        arrange(&fixture);
        let attempt = run_warm_iteration(&fixture, false).await;
        let report = report_of(&attempt);
        assert!(
            report.traces_error.as_deref().is_some_and(|error| error.contains(says)),
            "{what}: the report says {:?} / {:?}",
            report.trace_archives,
            report.traces_error
        );
        assert_eq!(report.status, Status::Passed, "{what}");
        assert_eq!(report.verdict_diagnostic, None, "{what}");
    }
}

// An iteration whose lane recorded nothing - tracing off, or a lane from before the recorder - has nothing to report
// either way, and asks the agent for nothing.
#[tokio::test]
async fn an_iteration_without_traces_reports_neither() {
    let (fixture, _, _) = iteration_fixture("it-31").await;
    let attempt = run_warm_iteration(&fixture, false).await;
    let report = report_of(&attempt);
    assert_eq!(report.trace_archives, []);
    assert_eq!(report.traces_error, None);
    assert!(
        fixture.channel().calls_containing(TRACE_PACK_READY_VERB).is_empty(),
        "nothing is packed when nothing was recorded"
    );
}

// A lane daemon whose recorder recorded nothing says why with `traceFailed`. With no trace directory to pull, that
// reason is the report's `tracesError`, the verdict stays, and the agent is asked for no pack.
#[tokio::test]
async fn a_trace_failure_of_the_daemon_is_the_traces_error_of_an_iteration_without_traces() {
    let (fixture, _, _) = iteration_fixture("it-33").await;
    let reason = "the recorder refused the scenario 'works': a command line is not a JSON object";
    let mut lines = passing_run_lines("it-33");
    lines.insert(
        1,
        ndjson_line(&json!({"event": "traceFailed", "timestamp": "2026-08-23T12:00:00.500Z", "reason": reason})),
    );
    lines.insert(
        2,
        ndjson_line(&json!({"event": "traceFailed", "timestamp": "2026-08-23T12:00:00.600Z", "reason": "a later one"})),
    );
    fixture.script_run(lines);
    let attempt = run_warm_iteration(&fixture, false).await;
    let report = report_of(&attempt);
    assert_eq!(report.trace_archives, []);
    assert_eq!(report.traces_error.as_deref(), Some(reason));
    assert_eq!(report.status, Status::Passed);
    assert_eq!(fixture.channel().calls_containing(TRACE_PACK_READY_VERB), Vec::<String>::new());
}

// A warm iteration passes the hypervisor's gate before its first guest command, as every worker operation must: the
// gate resolves the pinned Tart on demand, so an iteration that skipped it ran `tart exec` with no executable. A Tart
// the gate cannot use is the gate's own refusal, and no guest was asked anything.
#[tokio::test]
async fn a_warm_iteration_passes_the_hypervisor_gate_first() {
    let (fixture, _, _) = iteration_fixture_over(Fixture::tart_macos().await, "it-32").await;
    fixture.tart.answer(Answer::VersionExit, "1");
    let attempt = run_warm_iteration(&fixture, false).await;
    let error = error_of(&attempt);
    assert_eq!(error.code, "tart_missing", "{:?}", error.message);
    assert!(fixture.channel().calls().is_empty(), "a guest call ran before the gate");
}

// The build reads the tree, and the persisted report names it.
#[tokio::test]
async fn the_run_report_names_the_tree_the_build_read() {
    let (fixture, _, _) = iteration_fixture("it-50").await;
    fixture.git().status(&[" M plugins/air/a.kt"]);
    let attempt = run_warm_iteration(&fixture, false).await;
    report_of(&attempt);
    let (_, path) = attempt.report.as_ref().unwrap();
    let persisted = decode_run_report(&std::fs::read(path).unwrap()).unwrap();
    let tree = persisted.tree.expect("the report names the tree");
    assert_eq!(tree.head, FAKE_HEAD);
    assert_eq!(tree.uncommitted_count, 1);
    assert_eq!(tree.uncommitted, ["plugins/air/a.kt"]);
    assert_eq!(persisted.tree_error, None);
}

// A `git` that fails is the report's `treeError`. It never fails the iteration and never moves the verdict.
#[tokio::test]
async fn a_tree_failure_is_recorded_and_never_the_verdict() {
    let (fixture, _, _) = iteration_fixture("it-51").await;
    fixture.git().fail();
    let attempt = run_warm_iteration(&fixture, false).await;
    let report = report_of(&attempt);
    assert_eq!(report.tree, None);
    assert!(
        report
            .tree_error
            .as_deref()
            .is_some_and(|error| error.contains("not a git repository")),
        "{:?}",
        report.tree_error
    );
    assert_eq!(report.status, Status::Passed);
    assert_eq!(report.verdict_diagnostic, None);
}

// A pushed file that the host rebuilds while the iteration runs is a note. The terminal shows it, the report carries it,
// and the status still follows the counts.
#[tokio::test]
async fn a_rebuilt_pushed_file_is_a_note_and_never_the_verdict() {
    let (fixture, _, _) = iteration_fixture("it-52").await;
    let built = fixture.prepared().await;
    let jar = Path::new(&built.plugin_files[0].host.path);
    let name = jar.file_name().unwrap().to_string_lossy().into_owned();
    std::fs::write(jar, b"rebuilt on the host").unwrap();
    let attempt = fixture
        .host
        .run_one_iteration(
            &Ctx::background().with_run_id("suite-run-1"),
            &fixture.lease(),
            &built,
            &lane_ui(),
            POLICY,
            false,
            false,
            &RunSecrets::default(),
        )
        .await;
    let report = report_of(&attempt);
    assert_eq!(report.status, Status::Passed, "{:?}", report.verdict_diagnostic);
    assert_eq!(report.verdict_diagnostic, None);
    assert_eq!(report.notes.len(), 1, "{:?}", report.notes);
    assert!(
        report.notes[0].contains("were rebuilt on the host") && report.notes[0].contains(&name),
        "{:?}",
        report.notes
    );
    let said = fixture.stdout.text() + &fixture.stderr.text();
    assert!(said.contains(&report.notes[0]), "{said}");
}
