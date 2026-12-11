//! The runs of the controller from their journals: the list, the run route, an exported run and an appended line.

use pretty_assertions::assert_eq;

use super::*;

fn daemon_record(event: &str, status: &str) -> Progress {
    Progress::Structured {
        data: json!({"event": event, "status": status, "displayName": "scenario"}),
        line: String::new(),
    }
}

fn trace_ready(iteration: &str, scenario: &str) -> Progress {
    Progress::TraceReady(TraceReady {
        iteration_id: iteration.to_owned(),
        bundle_id: "b1".to_owned(),
        test_class: String::new(),
        scenario: scenario.to_owned(),
        flow: None,
        status: "failed".to_owned(),
        has_video: false,
        zip: String::new(),
        entry: String::new(),
    })
}

/// The runs directory is spelled here and by the controller's journal; the two must name the same directory.
#[test]
fn the_runs_directory_is_the_journals_directory() {
    let root = Path::new("/runtime");
    assert_eq!(
        run_dir(root, "run-1").expect("a valid run id"),
        root.join(VM_RUNS_DIR).join("run-1")
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn controller_runs_are_listed_from_their_journals() {
    let scratch = Scratch::default();
    let runs_dir = scratch.dir();
    write_journal(
        &runs_dir,
        "run-finished",
        &[
            run_started("run-finished", "run", &["flow-new-session", "--lane", "ui"]),
            Progress::Phase(PhaseChange {
                phase: Phase::Iteration,
                state: PhaseState::Started,
                detail: None,
                elapsed_ms: 0,
                error: None,
            }),
            daemon_record("testStarted", ""),
            daemon_record("testFinished", "SUCCESSFUL"),
            daemon_record("testStarted", ""),
            daemon_record("testFinished", "FAILED"),
            trace_ready("iter-1", "one"),
            Progress::IterationReported(IterationReported {
                iteration_id: "iter-1".to_owned(),
                daemon_run_id: "run-ui-daemon-1".to_owned(),
                selection: "lane ui".to_owned(),
                status: avl_wire::report::Status::Failed,
                report_path: "/r.json".to_owned(),
                tests_failed: 1,
                tests_started: 2,
            }),
            Progress::RunFinished(RunFinished {
                exit_code: 1,
                code: Some("tests_failed".to_owned()),
                message: None,
            }),
        ],
    );
    write_journal(&runs_dir, "run-live", &[run_started("run-live", "shard", &[])]);
    let silent = write_journal(&runs_dir, "run-killed", &[run_started("run-killed", "run", &[])]);
    set_modified(&silent, SystemTime::now() - 2 * STOPPED_AFTER);
    // Not a run: a file, and a directory without a journal.
    write_file(&runs_dir.join("stray.txt"), b"");
    fs::create_dir_all(runs_dir.join("run-empty")).expect("create a directory");

    let served = start_server(runs_settings(&scratch, &runs_dir)).await;
    let runs = served.list_runs().await;
    let controller_runs = runs["controllerRuns"].as_array().expect("controllerRuns is a list");
    assert_eq!(controller_runs.len(), 3, "the three with a journal: {runs}");
    let by_id = |run_id: &str| {
        controller_runs
            .iter()
            .find(|run| run["runId"] == run_id)
            .cloned()
            .unwrap_or_else(|| panic!("no run {run_id}"))
    };
    let finished = by_id("run-finished");
    assert_eq!(finished["status"], "failed");
    assert_eq!(finished["finished"]["code"], "tests_failed");
    assert_eq!(finished["command"], "run");
    assert_eq!(finished["args"], json!(["flow-new-session", "--lane", "ui"]));
    assert_eq!(
        [
            &finished["testsStarted"],
            &finished["testsPassed"],
            &finished["testsFailed"],
            &finished["traces"],
            &finished["iterations"]
        ],
        [&json!(2), &json!(1), &json!(1), &json!(1), &json!(1)]
    );
    assert_eq!(finished["startedAt"], "2026-09-24T10:00:00.000Z");
    assert_eq!(finished["updatedAt"], "2026-09-24T10:00:08.000Z");
    assert_eq!(finished["url"], "/__air/run/run-finished");
    assert_eq!(by_id("run-live")["status"], "running");
    assert_eq!(by_id("run-killed")["status"], "stopped");
}

#[tokio::test(flavor = "multi_thread")]
async fn the_run_route_answers_the_journal_from_an_offset() {
    let scratch = Scratch::default();
    let runs_dir = scratch.dir();
    let journal = write_journal(
        &runs_dir,
        "run-1",
        &[run_started("run-1", "run", &[]), Progress::Note("leasing".to_owned())],
    );
    let served = start_server(runs_settings(&scratch, &runs_dir)).await;

    let answer = served.get("/__air/run/run-1", &[]).await;
    assert_eq!(answer.status, StatusCode::OK, "{}", answer.text());
    let first = answer.json();
    let size = fs::metadata(&journal).expect("the journal").len();
    assert_eq!(first["records"].as_array().map(Vec::len), Some(2), "{first}");
    assert_eq!((&first["from"], &first["next"]), (&json!(0), &json!(size)));
    assert_eq!(first["run"]["command"], "run");
    assert_eq!(first["records"][0]["event"], "runStarted");
    assert_eq!(first["records"][0]["data"]["runId"], "run-1");

    // A new record and half of the next one: only the whole record is answered.
    let next = journal_line(&Progress::Note("booted".to_owned()), jiff::Timestamp::now());
    append(&journal, format!("{next}{{\"event\":\"prog").as_bytes());
    let second = served.get(&format!("/__air/run/run-1?from={size}"), &[]).await.json();
    assert_eq!(second["records"].as_array().map(Vec::len), Some(1), "{second}");
    assert_eq!((&second["from"], &second["next"]), (&json!(size), &json!(size + next.len() as u64)));
    let reset = served.get("/__air/run/run-1?from=999999", &[]).await.json();
    assert_eq!((&reset["reset"], &reset["from"]), (&json!(true), &json!(0)), "{reset}");
    assert_eq!(
        reset["records"].as_array().map(Vec::len),
        Some(3),
        "past the end, every record again"
    );

    let outside = scratch.dir().join(JOURNAL_FILE);
    write_file(
        &outside,
        journal_line(&Progress::Note("secret".to_owned()), jiff::Timestamp::now()).as_bytes(),
    );
    fs::create_dir_all(runs_dir.join("linked")).expect("create the linked run");
    #[cfg(unix)]
    std::os::unix::fs::symlink(&outside, runs_dir.join("linked").join(JOURNAL_FILE)).expect("link a journal");
    let mut routes = vec![
        ("/__air/run/missing", StatusCode::NOT_FOUND),
        ("/__air/run/..", StatusCode::FORBIDDEN),
        ("/__air/run/a/b", StatusCode::FORBIDDEN),
        ("/__air/run/run-1?from=-1", StatusCode::BAD_REQUEST),
        ("/__air/run/run-1?from=one", StatusCode::BAD_REQUEST),
    ];
    if cfg!(unix) {
        routes.push(("/__air/run/linked", StatusCode::FORBIDDEN));
    }
    for (route, want) in routes {
        let answer = served.get(route, &[]).await;
        assert_eq!(answer.status, want, "{route} answered {}", answer.text());
    }
}

/// A run of the VM export comes from another host. The listing shows it, and the run route answers the copies of its
/// trace zip and its report in the export, with the bundle id that the scan of the export gives the zip. A local run
/// wins over an exported run with the same id.
#[tokio::test(flavor = "multi_thread")]
async fn an_exported_run_answers_the_copies_in_the_export() {
    let scratch = Scratch::default();
    let local = scratch.dir();
    let export = scratch.dir();
    let manifest = example_manifest();
    let run_dir = export.join("run-studio");
    let zip = run_dir.join("traces").join("iter-1").join("1.zip");
    fs::create_dir_all(zip.parent().expect("a traces directory")).expect("create the traces directory");
    pack_golden_bundle(&scratch, &manifest, &zip);
    let report = run_dir.join("reports").join("iter-1.json");
    write_file(&report, b"{}");
    let entry = format!(
        "{ROOT_DIR_NAME}/{}/",
        bundle_path(&manifest.run_id, &manifest.test_class, &manifest.scenario)
    );
    let studio = "/Users/studio/.air/runtime/runs/run-studio";
    write_journal(
        &export,
        "run-studio",
        &[
            run_started("run-studio", "run", &[]),
            Progress::TraceReady(TraceReady {
                zip: format!("{studio}/traces/iter-1/1.zip"),
                entry,
                ..match trace_ready("iter-1", &manifest.scenario) {
                    Progress::TraceReady(trace) => trace,
                    _ => unreachable!("trace_ready makes a traceReady"),
                }
            }),
            Progress::IterationReported(IterationReported {
                iteration_id: "iter-1".to_owned(),
                daemon_run_id: "run-ui-daemon-1".to_owned(),
                selection: "lane ui".to_owned(),
                status: avl_wire::report::Status::Failed,
                report_path: format!("{studio}/reports/iter-1.json"),
                tests_failed: 1,
                tests_started: 1,
            }),
            Progress::Note("done".to_owned()),
        ],
    );
    write_journal(&local, "run-both", &[run_started("run-both", "local", &[])]);
    write_journal(&export, "run-both", &[run_started("run-both", "exported", &[])]);

    let mut settings = test_settings(&scratch, vec![Root::new(RootKind::VmExport, &export)]);
    settings.runs_dirs = vec![
        local_runs(&local),
        RunsDir {
            path: export.clone(),
            exported: true,
        },
    ];
    let served = start_server(settings).await;
    let runs = served.list_runs().await;
    let controller_runs = runs["controllerRuns"].as_array().expect("controllerRuns is a list");
    let by_id = |run_id: &str| {
        controller_runs
            .iter()
            .find(|run| run["runId"] == run_id)
            .cloned()
            .unwrap_or_else(|| panic!("no run {run_id}: {runs}"))
    };
    assert_eq!(controller_runs.len(), 2, "{runs}");
    assert_eq!(by_id("run-studio")["exported"], true);
    let both = by_id("run-both");
    assert_eq!((&both["command"], &both["exported"]), (&json!("local"), &Value::Null));

    let listed = scenario_by(&runs, is_zip);
    let answer = served.get("/__air/run/run-studio", &[]).await;
    assert_eq!(answer.status, StatusCode::OK, "{}", answer.text());
    let records = answer.json()["records"].clone();
    let record = |event: &str| {
        records
            .as_array()
            .into_iter()
            .flatten()
            .find(|record| record["event"] == event)
            .cloned()
            .unwrap_or_else(|| panic!("no {event}: {records}"))
    };
    let trace = record("traceReady");
    assert_eq!(trace["data"]["bundleId"], listed["id"], "the id of the listed copy: {trace}");
    assert_eq!(trace["data"]["zip"], json!(real(&zip).to_string_lossy()));
    assert_eq!(
        record("iterationReported")["data"]["reportPath"],
        json!(real(&report).to_string_lossy())
    );
    assert_eq!(record("progress")["message"], "done", "another record stays as it is");

    let local_run = served.get("/__air/run/run-both", &[]).await.json();
    assert_eq!(local_run["records"][0]["data"]["command"], "local");
}

/// The watcher alone announces a record appended to a running run's journal, and a run that appears under the runs
/// directory. The poll is off, so a lost event fails the test. The new run arrives as one directory entry, its
/// directory moved in with its journal: [a_run_directory_seen_before_its_journal_is_watched] covers the order of a
/// directory and its journal.
#[tokio::test(flavor = "multi_thread")]
async fn run_appended_is_sent_when_a_journal_grows() {
    let scratch = Scratch::default();
    let runs_dir = scratch.dir();
    let journal = write_journal(&runs_dir, "run-1", &[run_started("run-1", "run", &[])]);
    let driven = DrivenWatch::default();
    let served = start_server(driven_settings(&scratch, &runs_dir, &driven)).await;
    served.list_runs().await;
    let mut events = served.subscribe().await;

    append(
        &journal,
        journal_line(&trace_ready("iter-1", "one"), jiff::Timestamp::now()).as_bytes(),
    );
    assert!(
        driven.send(notify::Event::new(EventKind::Modify(ModifyKind::Data(DataChange::Content))).add_path(journal)),
        "the directory of a running run is watched"
    );
    let first = events.wait_for(&["run-appended"]).await;
    assert_eq!(first.data, r#"{"runId":"run-1"}"#);
    // Only the record changes the listing, so `runs-changed` comes from the scan that counted the trace.
    events.wait_for(&["runs-changed"]).await;
    let runs = served.list_runs().await;
    assert_eq!(
        (
            runs["controllerRuns"].as_array().map(Vec::len),
            &runs["controllerRuns"][0]["traces"]
        ),
        (Some(1), &json!(1)),
        "the listing counts the trace: {runs}"
    );

    let staged = scratch.dir();
    write_journal(&staged, "run-2", &[run_started("run-2", "run", &[])]);
    fs::rename(staged.join("run-2"), runs_dir.join("run-2")).expect("move the run into the runs directory");
    assert!(
        driven.send(notify::Event::new(EventKind::Create(CreateKind::Folder)).add_path(runs_dir.join("run-2"))),
        "the runs directory is watched"
    );
    events.wait_for_run("run-2").await;
}
