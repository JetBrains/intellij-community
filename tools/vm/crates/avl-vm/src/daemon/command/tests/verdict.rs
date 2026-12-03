//! The verdict of a run: its traces, its failures, its tree and its exit codes.

use pretty_assertions::assert_eq;

use super::*;

/// `run --lane ui` with the receipt of the caller, over a warm daemon that streams `lines`: the refusal, which must
/// have `code` and `exit`, and the verdict.
async fn refused_ui_run(lines: Vec<String>, code: &str, exit: Exit) -> (Refusal, Option<Verdict>) {
    let (fixture, receipt) = run_outcome_fixture(lines).await;
    let (result, verdict) = run_for_verdict(&fixture, &["--lane", "ui"], Some(&receipt)).await;
    (refused_with(result, code, exit), verdict)
}

/// A report with nothing in it, for the verdict helpers to be handed.
fn blank_report() -> RunReport {
    avl_report::report::build(avl_report::report::Input {
        iteration_id: "it".to_owned(),
        daemon_run_id: "run".to_owned(),
        daemon_boot_stamp: "boot".to_owned(),
        selection: "lane ui".to_owned(),
        started_at: "2026-08-23T12:00:00.000Z".to_owned(),
        completed_at: "2026-08-23T12:00:01.000Z".to_owned(),
        summary: None,
        events: Vec::new(),
        evidence: Vec::new(),
        protocol_diagnostic: None,
        notes: Vec::new(),
        traces: Vec::new(),
        traces_error: None,
        tree: None,
        tree_error: None,
    })
}

fn bundle(id: &str, scenario: &str, status: &str, has_video: bool) -> TraceBundle {
    TraceBundle {
        id: id.to_owned(),
        entry: format!("run/AirTest/{scenario}/"),
        test_class: "AirTest".to_owned(),
        scenario: scenario.to_owned(),
        flow: None,
        status: status.to_owned(),
        has_video,
    }
}

fn archive(path: &str, bundles: Vec<TraceBundle>) -> TraceArchive {
    TraceArchive {
        path: path.to_owned(),
        bytes: 9,
        bundles,
    }
}

// The verdict counts the traces, names the ones that did not pass, and says why a pull failed, so a run whose traces
// did not arrive does not read like one that recorded nothing. Two iterations are in the run's traces directory.
#[test]
fn the_verdict_names_the_traces_that_did_not_pass() {
    let mut pulled = blank_report();
    pulled.trace_archives = vec![
        archive("/host/runs/r/traces/it/001.zip", vec![bundle("a", "opens", "passed", true)]),
        archive("/host/runs/r/traces/it/002.zip", vec![bundle("b", "renames", "failed", true)]),
    ];
    assert_eq!(
        traces_of([&pulled]),
        Some(VerdictTraces {
            scenarios: 2,
            not_passed: vec![TraceRef {
                bundle_id: "b".to_owned(),
                test_class: "AirTest".to_owned(),
                scenario: "renames".to_owned(),
                status: "failed".to_owned(),
                has_video: true,
            }],
            with_video: 2,
            directory: Some("/host/runs/r/traces/it".to_owned()),
            error: None,
        })
    );
    let reason = "the guest agent's trace-pack-ready in air-docker-1 exited with 70";
    pulled.traces_error = Some(reason.to_owned());
    let failing = traces_of([&pulled]).unwrap();
    assert_eq!((failing.error.as_deref(), failing.scenarios), (Some(reason), 2));
    assert_eq!(traces_of([&blank_report()]), None);
    let mut other = blank_report();
    other.trace_archives = vec![archive(
        "/host/runs/r/traces/it2/001.zip",
        vec![bundle("c", "closes", "passed", false)],
    )];
    let merged = traces_of([&pulled, &other]).unwrap();
    assert_eq!(merged.scenarios, 3);
    assert_eq!(merged.directory.as_deref(), Some("/host/runs/r/traces"));
}

fn report_failure(class_name: Option<&str>, test_name: &str, message: &str) -> ReportFailure {
    ReportFailure {
        class_name: class_name.map(str::to_owned),
        test_name: test_name.to_owned(),
        kind: FailureKind::Test,
        r#type: None,
        message: message.to_owned(),
        detail: None,
        relevant_frames: Vec::new(),
        message_truncated: false,
        detail_truncated: false,
    }
}

/// The bundle id of the trace of each failure, in the order of the failures.
fn trace_ids(failures: &[Failure]) -> Vec<Option<&str>> {
    failures
        .iter()
        .map(|failure| failure.trace.as_ref().map(|trace| trace.bundle_id.as_str()))
        .collect()
}

// A failure carries the trace of its scenario. The bundle names the class by the simple name and the report by the
// FQN, and the test name equals the scenario of the bundle.
#[test]
fn a_failure_carries_the_trace_of_its_scenario() {
    let class = Some("com.example.AirTest");
    let bundles = [bundle("a", "opens", "passed", false), bundle("b", "renames", "failed", false)];
    let failures = failures_of(
        &[
            report_failure(class, "renames", "boom\nstack"),
            report_failure(class, "[2] opens", ""),
            report_failure(class, "opens-twice", ""),
            report_failure(class, "closes", ""),
        ],
        &bundles,
    );
    assert_eq!(failures[0].message.as_deref(), Some("boom"));
    assert_eq!(failures[0].class, "com.example.AirTest");
    assert_eq!(
        trace_ids(&failures),
        [Some("b"), None, None, None],
        "only the name of the scenario itself finds its trace, not a name that holds it or starts with it"
    );
}

// A scenario name can hold the name of another scenario of the same class. Each failure gets the trace of its own
// scenario, also when the bundle of the shorter name comes first (IJAI-4146).
#[test]
fn a_failure_gets_its_own_trace_when_its_name_holds_another_scenario() {
    let class = Some("com.example.AirTest");
    let short = "subagents have the same v1 and v2 projection";
    let nested = "nested subagents have the same v1 and v2 projection";
    let bundles = [bundle("short", short, "passed", false), bundle("nested", nested, "failed", false)];
    let failures = failures_of(&[report_failure(class, nested, ""), report_failure(class, short, "")], &bundles);
    assert_eq!(trace_ids(&failures), [Some("nested"), Some("short")]);
}

// The verdict says whether the tree the build read was clean.
#[tokio::test]
async fn the_verdict_states_the_tree() {
    let with = |tree: Option<Tree>, error: Option<&str>| {
        let mut document = blank_report();
        document.tree = tree;
        document.tree_error = error.map(str::to_owned);
        checkout_of(&document)
    };
    let tree = |uncommitted: Vec<String>, count: usize| Tree {
        head: FAKE_HEAD.to_owned(),
        uncommitted,
        uncommitted_count: count,
    };
    assert_eq!(
        with(Some(tree(Vec::new(), 0)), None),
        Some(Checkout {
            head: Some(FAKE_HEAD.to_owned()),
            uncommitted: 0,
            error: None
        })
    );
    assert_eq!(
        with(Some(tree(vec!["a".to_owned()], 73)), None),
        Some(Checkout {
            head: Some(FAKE_HEAD.to_owned()),
            uncommitted: 73,
            error: None
        })
    );
    let reason = "fatal: not a git repository";
    assert_eq!(
        with(None, Some(reason)),
        Some(Checkout {
            head: None,
            uncommitted: 0,
            error: Some(reason.to_owned())
        })
    );
    assert_eq!(with(None, None), None);

    let (fixture, receipt) = run_outcome_fixture(passing_run_lines("it-27")).await;
    fixture.git().status(&[" M plugins/air/a.kt", "?? plugins/air/b.kt"]);
    let (result, verdict) = run_for_verdict(&fixture, &["--lane", "ui"], Some(&receipt)).await;
    result.unwrap();
    assert_eq!(
        verdict.and_then(|verdict| verdict.checkout).map(|checkout| checkout.uncommitted),
        Some(2)
    );
}

#[tokio::test]
async fn command_run_reports_failed_tests_at_six() {
    let (failure, verdict) = refused_ui_run(failing_run("it-21"), "tests_failed", Exit::TESTS_FAILED).await;
    // The message is the verdict's one line: it counts and names the first failure's first line.
    let want = "1 test(s) and 0 container(s) failed of 1 started (iteration it-21); first: com.example.MyTest — boom";
    assert_eq!(failure.message, want);
    let verdict = verdict.expect("a verdict is published");
    assert_eq!(verdict.summary, want);
    assert_eq!(verdict.code.as_deref(), Some("tests_failed"));
    // A red run hands back the command that re-runs just what failed, in the verdict and in the data both.
    assert_eq!(verdict.rerun, ["run com.example.MyTest"]);
    assert_eq!(verdict.failures[0].class, "com.example.MyTest");
    let data = run_data(&details(&failure));
    assert!(data.has_failures);
    assert_eq!(data.reproduce, ["run com.example.MyTest"]);
}

// One command per failed class, however many of its cases failed, and none for a failure that named no class - `run`
// takes a class or an FQN.
#[test]
fn the_reproduce_list_is_one_per_failed_class_and_skips_an_unnamed_one() {
    let commands = reproduce_commands(&[
        report_failure(Some("a.OneTest"), "first", ""),
        report_failure(Some("a.OneTest"), "second", ""),
        report_failure(None, "a container with no class", ""),
        report_failure(Some("b.TwoTest"), "third", ""),
    ]);
    assert_eq!(commands, ["run a.OneTest", "run b.TwoTest"]);
    assert_eq!(reproduce_commands(&[]), Vec::<String>::new());
}

#[tokio::test]
async fn command_run_reports_all_skipped_with_the_reasons() {
    let lines = vec![
        ndjson_line(&run_started_record("it-22")),
        ndjson_line(
            &json!({"event": "containerSkipped", "timestamp": "t", "displayName": "MyTest", "id": "c1",
            "className": "com.example.MyTest", "reason": "codex is not installed on air-docker-1 (docker linux guest)"}),
        ),
        ndjson_line(&summary_record("it-22", 0, 0, 0, 1, 0, false)),
    ];
    let (failure, verdict) = refused_ui_run(lines, "all_tests_skipped", Exit::TESTS_FAILED).await;
    assert_eq!(failure.message, "lane ui ran nothing: every class was skipped (iteration it-22)");
    let verdict = verdict.expect("a verdict is published");
    assert_eq!(verdict.status, Status::AllSkipped);
    assert_eq!(verdict.skipped.len(), 1);
    assert_eq!(verdict.skipped[0].name, "com.example.MyTest");
    assert!(verdict.skipped[0].reason.starts_with("codex is not installed"));
}

#[tokio::test]
async fn command_run_reports_no_tests_discovered_at_six() {
    let lines = vec![
        ndjson_line(&run_started_record("it-23")),
        ndjson_line(&summary_record("it-23", 0, 0, 0, 0, 0, false)),
    ];
    let (failure, verdict) = refused_ui_run(lines, "no_tests_discovered", Exit::TESTS_FAILED).await;
    assert!(
        failure.message.contains("matched no tests (iteration it-23)"),
        "{:?}",
        failure.message
    );
    let verdict = verdict.expect("a verdict is published");
    assert_eq!(verdict.code.as_deref(), Some("no_tests_discovered"));
    assert_eq!(verdict.summary, failure.message);
}

// A run that lost its IDE names every suite it never reached, in the verdict every human form renders: the verdict
// diagnostic names the first few and counts the rest, which is right for one line and wrong for the reader's next
// move - re-running exactly the suites that were dropped.
#[tokio::test]
async fn command_run_names_the_suites_it_never_reached() {
    let lines = vec![
        ndjson_line(&run_started_record("it-25")),
        ndjson_line(&json!({"event": "planStarted", "timestamp": "t", "discoveredExecutions": 3,
            "classNames": ["a.AlphaTest", "a.BetaTest", "a.GammaTest"]})),
        ndjson_line(&json!({"event": "testStarted", "timestamp": "t", "displayName": "one", "id": "1",
            "className": "a.AlphaTest"})),
        ndjson_line(&json!({"event": "watchdogExpired", "reason": "ide_intrusion",
            "deadline": "2026-08-27T12:30:00.000Z", "expiredAt": "2026-08-27T12:30:01.000Z"})),
    ];
    let (fixture, receipt) = run_outcome_fixture(lines).await;
    let (result, verdict) = run_for_verdict(&fixture, &["--lane", "ui"], Some(&receipt)).await;
    let failure = refusal(result);
    assert!(
        failure.message.contains("2 class(es) were selected and never reported"),
        "{:?}",
        failure.message
    );
    // The suite the run did reach is not in the list: it started, so the watchdog's own line names it.
    let verdict = verdict.expect("a verdict is published");
    assert_eq!(verdict.status, Status::InfrastructureError);
    assert_eq!(verdict.unreported, ["a.BetaTest", "a.GammaTest"]);
}

#[tokio::test]
async fn command_run_reports_a_watchdog_expiry_as_infrastructure() {
    let lines = vec![
        ndjson_line(&run_started_record("it-24")),
        ndjson_line(&json!({"event": "watchdogExpired", "reason": "active_execution_timeout",
            "deadline": "2026-08-23T12:30:00.000Z", "expiredAt": "2026-08-23T12:30:01.000Z"})),
        ndjson_line(&summary_record("it-24", 1, 0, 0, 0, 0, false)),
    ];
    let (failure, verdict) = refused_ui_run(lines, "daemon_watchdog_expired", Exit::SOFTWARE).await;
    assert_eq!(
        verdict.and_then(|verdict| verdict.code).as_deref(),
        Some("daemon_watchdog_expired"),
        "a run with a report publishes its verdict"
    );
    assert!(
        failure.message.contains("daemon watchdog expired: active_execution_timeout"),
        "{:?}",
        failure.message
    );
    assert_eq!(run_data(&details(&failure)).report.status, Status::InfrastructureError);
}
