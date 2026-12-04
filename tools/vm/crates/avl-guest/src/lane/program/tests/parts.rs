//! The authored parts: their values, notes, metrics, deadlines, runner values, captures, the reload of Air and the skipped passes.

use pretty_assertions::assert_eq;

use super::*;

// An authored part is one `authored-step` with the values it takes. It answers exactly the values it declares, and its
// notes and metrics go to the `testFinished` of the scenario.
#[test]
fn an_authored_part_passes_its_values_and_reports_its_notes() {
    let fake = Fake::new(Script {
        answers: BTreeMap::from([(
            "action/authored-step".to_owned(),
            json!({"values": {"workflow": {"id": 7}}, "report": {"notes": ["committed"], "metrics": {"latencyMs": 12.5}}}),
        )]),
        ..Script::default()
    });
    let part = |name: &str, takes: &[&str], answers: &[&str]| {
        json!({"action": "authored-step", "args": {"part": name, "scenario": "commit", "suite": "workflow-git", "timeoutMs": 300_000},
            "uses": {"takes": takes, "answers": answers}})
    };
    let actions = json!({"authored-step": authored_step("workflow-git", "commit", &["first", "second"])});
    let profiles = json!([{"name": "a commit starts the workflow", "key": "commit", "method": "gitScenarios", "fixture": "authored",
        "flags": {}, "flagKeys": [], "requiredExecutables": [], "setups": [], "steps": [],
        "program": [part("first", &[], &["workflow"]), part("second", &["workflow"], &[])]}]);
    let document = authored_document("workflow-git", "flow.workflows", "AgentWorkflowGitUiTest", &actions, &profiles);
    let ran = run(&fake, &[suite_of(&document)], None);
    let finished = ran.events("testFinished");
    assert_eq!(
        finished[0]["status"], "FAILED",
        "the second part answers a value it does not declare"
    );
    assert_eq!(
        finished[0]["message"],
        "the part 'authored-step(part=second,scenario=commit,suite=workflow-git,timeoutMs=300000)' answered the values [workflow], and it declares []"
    );
    assert_eq!(finished[0]["methodName"], "gitScenarios");
    assert_eq!(
        finished[0]["report"],
        json!({"notes": ["committed"], "metrics": {"latencyMs": 12.5}})
    );
    let parts = fake.bodies("action/authored-step");
    assert_eq!(
        parts[1],
        json!({"type": "action/authored-step", "part": "second", "scenario": "commit", "suite": "workflow-git",
            "timeoutMs": 300_000, "values": {"workflow": {"id": 7}}})
    );
    let scenario = ran.trace.iter().find(|line| line.starts_with(r#"{"op":"scenario""#)).unwrap();
    assert!(scenario.contains(r#"{"name":"testMethod","value":"gitScenarios"}"#), "{scenario}");
}

// The scope of a part is a `json` argument: the request carries it unchanged, and the label of the part leaves it out.
#[test]
fn an_authored_part_passes_its_scope_unread() {
    let fake = Fake::new(Script {
        answers: BTreeMap::from([(
            "action/authored-step".to_owned(),
            json!({"values": {}, "report": {"notes": [], "metrics": {}}}),
        )]),
        ..Script::default()
    });
    let scope = json!({"flags": ["air.acp.v2.enabled"], "stepBudgetMs": 180_000,
        "agents": [{"key": "workflow-run", "fullAgentId": "acp.air-scenario-workflow-run", "displayName": "air-scenario-workflow-run",
            "delivery": "local", "responsePrefix": null}]});
    let mut actions = json!({"authored-step": authored_step("workflow-git", "commit", &["first"])});
    actions["authored-step"]["params"]["scope"] = json!({"type": "json", "optional": false});
    let profiles = json!([{"name": "a commit starts the workflow", "key": "commit", "method": "gitScenarios", "fixture": "authored",
        "flags": {}, "flagKeys": [], "requiredExecutables": [], "setups": [], "steps": [],
        "program": [{"action": "authored-step", "args": {"part": "first", "scenario": "commit", "scope": scope, "suite": "workflow-git",
            "timeoutMs": 300_000}, "uses": {"takes": [], "answers": []}}]}]);
    let document = authored_document("workflow-git", "flow.workflows", "AgentWorkflowGitUiTest", &actions, &profiles);
    let ran = run(&fake, &[suite_of(&document)], None);
    assert_eq!(ran.events("testFinished")[0]["status"], "SUCCESSFUL");
    assert_eq!(
        fake.bodies("action/authored-step")[0],
        json!({"type": "action/authored-step", "part": "first", "scenario": "commit", "scope": scope, "suite": "workflow-git",
            "timeoutMs": 300_000, "values": {}})
    );
    let span = ran
        .trace
        .iter()
        .find(|line| line.starts_with(r#"{"op":"span""#) && line.contains("[action] authored-step"))
        .unwrap();
    assert!(
        span.contains("authored-step(part=first,scenario=commit,suite=workflow-git,timeoutMs=300000)"),
        "{span}"
    );
    assert!(!span.contains("stepBudgetMs"), "{span}");
}

/// An authored suite of one part, `open`, which answers no value.
fn one_part_suite() -> Suite {
    let actions = json!({"authored-step": authored_step("genui-host", "theme", &["open"])});
    let profiles = json!([{"name": "the theme follows the IDE", "key": "theme", "fixture": "authored", "flags": {}, "flagKeys": [],
        "requiredExecutables": [], "setups": [], "steps": [],
        "program": [{"action": "authored-step", "args": {"part": "open", "scenario": "theme", "suite": "genui-host",
            "timeoutMs": 180_000}, "uses": {"takes": [], "answers": []}}]}]);
    suite_of(&authored_document("genui-host", "genui", "AirGenUiHostUiTest", &actions, &profiles))
}

// A failed part answers no report. So the runner reads the metrics that a performance body wrote to
// `air-performance.json` before the failure, and they reach the `testFinished` of the scenario beside its failure. A
// value that is no number is a note, and no metric.
#[test]
fn a_failed_part_reports_the_metrics_of_its_performance_file() {
    let failure = json!({"type": "java.lang.AssertionError", "message": "the open took too long", "stack": []});
    let fake = Fake::new(Script {
        failures: BTreeMap::from([("action/authored-step".to_owned(), failure)]),
        ..Script::default()
    });
    let artifacts = fake.context.path().join("air-authored-artifacts/genui-host/theme/open");
    fs::create_dir_all(&artifacts).unwrap();
    fs::write(
        artifacts.join("air-performance.json"),
        "{\"open.firstPaintMs\":120.5,\"open.freezes\":0,\"open.label\":\"x\"}\n",
    )
    .unwrap();
    let ran = run(&fake, &[one_part_suite()], None);
    let finished = ran.events("testFinished");
    // A failure without the field `aborted` is a verdict.
    assert_eq!(finished[0]["status"], "FAILED");
    assert_eq!((ran.counts.failed, ran.counts.skipped), (1, 0));
    assert_eq!(finished[0]["message"], "the open took too long");
    assert_eq!(
        finished[0]["report"],
        json!({"metrics": {"open.firstPaintMs": 120.5, "open.freezes": 0}})
    );
    let notes: Vec<&str> = ran
        .events("output")
        .iter()
        .filter_map(|note| note["text"].as_str())
        .filter(|text| text.contains("air-performance.json"))
        .collect();
    assert_eq!(notes.len(), 3, "{notes:#?}");
    assert!(
        notes[2].ends_with("the metric open.label of air-performance.json is no number: \"x\""),
        "{notes:#?}"
    );
}

// A body that aborts its scenario answers a failure that the bridge marks aborted. The scenario reached no verdict,
// so the case ends as ABORTED, and the run counts it as skipped, not as failed. The after reset still runs.
#[test]
fn an_authored_part_that_aborts_its_scenario_finishes_as_aborted_and_counts_as_skipped() {
    let failure = json!({"type": "com.intellij.air.integration.bridge.AirUiTestAbortException",
        "message": "IJAI-3115: the lane gives no AI source", "stack": [], "aborted": true});
    let fake = Fake::new(Script {
        failures: BTreeMap::from([("action/authored-step".to_owned(), failure)]),
        ..Script::default()
    });
    let ran = run(&fake, &[one_part_suite()], None);
    let finished = ran.events("testFinished");
    assert_eq!(finished.len(), 1, "{:?}", ran.records);
    assert_eq!(finished[0]["status"], "ABORTED");
    assert_eq!(finished[0]["message"], "IJAI-3115: the lane gives no AI source");
    assert_eq!((ran.counts.started, ran.counts.failed, ran.counts.skipped), (1, 0, 1));
    let requests = fake.requests();
    assert_eq!(requests.last().map(|(_, kind)| kind.as_str()), Some("Reset"), "{requests:?}");
    ran.assert_done_aborted();
}

// No instruction waits past the budget of the run: the deadline of a part is cut to the budget left, and the IDE gets
// the cut deadline as timeoutMs, so its body stops through its scope first.
#[test]
fn a_part_deadline_is_cut_to_the_budget_left() {
    let fake = Fake::new(Script::default());
    let ran = run_set(
        &fake,
        &[one_part_suite()],
        &Setup {
            run_budget: Some(Duration::from_secs(100)),
            ..Setup::default()
        },
    );
    assert_eq!(ran.events("testFinished")[0]["status"], "SUCCESSFUL");
    let parts = fake.bodies("action/authored-step");
    let timeout = parts[0]["timeoutMs"].as_u64().unwrap();
    assert!(
        timeout <= 100_000 && timeout > 90_000,
        "the part of 180000 ms got timeoutMs {timeout}"
    );

    let unbounded = Fake::new(Script::default());
    run(&unbounded, &[one_part_suite()], None);
    assert_eq!(unbounded.bodies("action/authored-step")[0]["timeoutMs"], 180_000);
}

// A part that answered reports its own metrics, so the runner reads no performance file after it.
#[test]
fn a_part_that_answered_reports_no_metric_of_its_performance_file() {
    let fake = Fake::new(Script::default());
    let artifacts = fake.context.path().join("air-authored-artifacts/genui-host/theme/open");
    fs::create_dir_all(&artifacts).unwrap();
    fs::write(artifacts.join("air-performance.json"), "{\"open.firstPaintMs\":120}\n").unwrap();
    let ran = run(&fake, &[one_part_suite()], None);
    let finished = ran.events("testFinished");
    assert_eq!(finished[0]["status"], "SUCCESSFUL");
    assert_eq!(finished[0].get("report"), None);
}

/// An authored suite of one part, `stage`, which takes the recorded sessions, and whose scenario requires them.
fn session_suite() -> Suite {
    let actions = json!({"authored-step": authored_step("real-session-cold-open", "cold-open", &["stage"])});
    let profiles = json!([{"name": "every recorded session opens", "key": "cold-open", "fixture": "authored", "flags": {},
        "flagKeys": [], "requiredExecutables": [], "requiresRunnerValues": ["realSessionLogs"], "setups": [], "steps": [],
        "program": [{"action": "authored-step", "args": {"part": "stage", "scenario": "cold-open",
            "suite": "real-session-cold-open", "timeoutMs": 180_000}, "uses": {"takes": ["realSessionLogs"], "answers": []}}]}]);
    let mut document = authored_document("real-session-cold-open", "acp", "AirRealSessionColdOpenUiTest", &actions, &profiles);
    document["vocabulary"]["runnerAnswers"] = json!(["realSessionLogs"]);
    suite_of(&document)
}

// A scenario that requires a runner value which the runner has not is skipped before its reset. No reset and no part
// of it reach the IDE.
#[test]
fn a_scenario_that_requires_an_absent_runner_value_is_skipped_before_its_reset() {
    let fake = Fake::new(Script::default());
    let ran = run(&fake, &[session_suite()], None);
    let skipped = ran.events("testSkipped");
    assert_eq!(skipped.len(), 1, "{skipped:#?}");
    assert_eq!(
        skipped[0]["reason"],
        "scenario 'every recorded session opens' never ran: the runner has no value 'realSessionLogs'"
    );
    assert_eq!(ran.events("testStarted"), Vec::<&Value>::new());
    let kinds: Vec<String> = fake.requests().into_iter().map(|(_, kind)| kind).collect();
    assert!(
        !kinds.iter().any(|kind| kind == "Reset" || kind == "action/authored-step"),
        "{kinds:?}"
    );
}

// The recorded sessions in the context are the runner value of a part that takes them: each label with the absolute
// path of its events file.
#[test]
fn the_recorded_sessions_are_the_runner_value_of_a_part_that_takes_them() {
    let fake = Fake::new(Script::default());
    let events = fake.context.path().join("air-real-session-logs/thread-7/events.jsonl");
    let ran = run_set(
        &fake,
        &[session_suite()],
        &Setup {
            session_logs: vec![StagedLog {
                label: "thread-7".to_owned(),
                events: events.clone(),
            }],
            ..Setup::default()
        },
    );
    assert_eq!(ran.events("testFinished")[0]["status"], "SUCCESSFUL");
    let parts = fake.bodies("action/authored-step");
    assert_eq!(
        parts[0]["values"],
        json!({"realSessionLogs": [{"label": "thread-7", "eventsPath": events.display().to_string()}]})
    );
}

// After a part, the runner lists the trace attachments that the IDE queued and fetches each one: the still of a step
// and a capture of the body go to the span of the part, as PNG attachments under their names. The count of dropped
// stills is a note. A fetch that fails is a note that says that the body named the file, and it fails no part.
#[test]
fn an_authored_part_files_the_stills_and_the_captures_that_the_ide_queued() {
    let list = json!({"attachments": [
        {"id": "a1", "kind": "still", "name": "after open", "mime": "image/png", "bytes": 3, "required": false,
            "atMs": 1_790_000_000_000_i64, "step": "open", "waitMs": 3, "paintMs": 40, "encodeMs": 25},
        {"id": "a2", "kind": "capture", "name": "01-session-view-pane-initial-theme", "mime": "image/png", "bytes": 3,
            "required": true, "atMs": 1_790_000_000_001_i64},
        {"id": "a3", "kind": "file", "name": "facts.txt", "mime": "text/plain; charset=utf-8", "bytes": 2, "required": true,
            "atMs": 1_790_000_000_002_i64},
    ], "dropped": 2});
    let png = |byte: u8| ("image/png".to_owned(), vec![0x89, byte, byte]);
    let fake = Fake::new(Script {
        routes: attachment_routes(&list, [("a1", png(1)), ("a2", png(2))]),
        ..Script::default()
    });
    let ran = run(&fake, &[one_part_suite()], None);
    assert_eq!(ran.events("testFinished")[0]["status"], "SUCCESSFUL");
    let after_part: Vec<String> = fake
        .requests()
        .into_iter()
        .map(|(_, kind)| kind)
        .skip_while(|kind| kind != "action/authored-step")
        .skip(1)
        .take(4)
        .collect();
    assert_eq!(
        after_part,
        [
            "GET /api/air/ui-test-trace/attachments",
            "GET /api/air/ui-test-trace/attachments/a1",
            "GET /api/air/ui-test-trace/attachments/a2",
            "GET /api/air/ui-test-trace/attachments/a3",
        ]
    );
    let span_of = |line: &str| serde_json::from_str::<Value>(line).unwrap()["span"].clone();
    let part_span = ran
        .trace
        .iter()
        .find(|line| line.starts_with(r#"{"op":"span""#) && line.contains("[action] authored-step"))
        .map(|line| serde_json::from_str::<Value>(line).unwrap()["id"].clone())
        .unwrap();
    let attached: Vec<(String, String, Value)> = ran
        .attachments()
        .map(|(name, extension, line)| (name, extension, span_of(line)))
        .collect();
    assert_eq!(
        attached,
        [
            ("after open".to_owned(), "png".to_owned(), part_span.clone()),
            ("01-session-view-pane-initial-theme".to_owned(), "png".to_owned(), part_span),
        ]
    );
    let notes: Vec<&str> = ran
        .events("output")
        .iter()
        .filter_map(|record| record["text"].as_str())
        .filter(|text| text.starts_with("[attachment]"))
        .collect();
    assert_eq!(notes.len(), 2, "{notes:?}");
    assert!(
        notes[0].ends_with("the IDE dropped 2 still(s) before the runner read them"),
        "{notes:?}"
    );
    assert!(
        notes[1].contains("cannot fetch the file 'facts.txt' (a3) of the IDE, which its body named: "),
        "{notes:?}"
    );
}

/// The authored suite `plugin-reload`: a part, the reload of Air, and a part that counts after it.
fn plugin_reload() -> Suite {
    let part = |name: &str| {
        json!({"action": "authored-step", "args": {"part": name, "scenario": "reload", "suite": "plugin-reload",
            "timeoutMs": 180_000}, "uses": {"takes": [], "answers": []}})
    };
    let actions = json!({"authored-step": authored_step("plugin-reload", "reload", &["open-session-and-count", "count-after-reload"]),
        "reload-air": {"side": "host", "timeoutMs": 420_000, "restarts": 0, "answers": [], "mayAnswer": [],
            "takes": [], "mayTake": [], "params": {}}});
    let profiles = json!([{"name": "Air reloads and leaves no class loader", "key": "reload", "fixture": "authored",
        "flags": {}, "flagKeys": [], "requiredExecutables": [], "setups": [], "steps": [],
        "program": [part("open-session-and-count"), {"action": "reload-air"}, part("count-after-reload")]}]);
    let mut document = authored_document("plugin-reload", "acp", "AirPluginUnloadLeakTest", &actions, &profiles);
    document["lane"] = json!("GUI_CHAT");
    suite_of(&document)
}

// The reload of Air runs between two parts on the same IDE, within the deadline of its vocabulary entry. The runner
// reads the attachments of the part before it first, and the trace shows the reload as a restart span. A reload that
// fails fails the scenario as a host id.
#[test]
fn a_reload_of_air_runs_between_two_parts_on_the_same_ide() {
    let fake = Fake::new(Script::default());
    let ran = run(&fake, &[plugin_reload()], None);
    assert_eq!(ran.events("testFinished")[0]["status"], "SUCCESSFUL");
    assert_eq!(*fake.air_reloads.lock().unwrap(), [Duration::from_secs(420)]);
    assert!(fake.relaunches.lock().unwrap().is_empty());
    let kinds: Vec<(u32, String)> = fake
        .requests()
        .into_iter()
        .filter(|(_, kind)| kind == "action/authored-step" || kind == "GET /api/air/ui-test-trace/attachments")
        .collect();
    assert_eq!(
        kinds.iter().map(|(_, kind)| kind.as_str()).collect::<Vec<_>>(),
        [
            "action/authored-step",
            "GET /api/air/ui-test-trace/attachments",
            "GET /api/air/ui-test-trace/attachments",
            "action/authored-step",
            "GET /api/air/ui-test-trace/attachments",
        ],
        "a list after the first part, a list before the reload, and a list after the last part"
    );
    assert!(
        kinds.iter().all(|(pid, _)| *pid == 1),
        "the reload keeps the IDE process: {kinds:?}"
    );
    assert!(
        ran.trace.iter().any(|line| line.contains(r#""key":"restart:reload""#)),
        "{:?}",
        ran.trace
    );

    let failing = Fake::new(Script::default());
    failing.air_reload_fails.store(true, Ordering::SeqCst);
    let ran = run(&failing, &[plugin_reload()], None);
    let finished = ran.events("testFinished");
    assert_eq!(
        (
            finished[0]["status"].as_str(),
            finished[0]["type"].as_str(),
            finished[0]["message"].as_str()
        ),
        (
            Some("FAILED"),
            Some("lane_host_id"),
            Some("the resident plugin refused the reload of Air: a reload runs")
        )
    );
}

// The passes of a performance scenario after the first two are skipped when the first two are in the band of the nights
// before, and each skipped pass says why.
#[test]
fn a_quiet_night_skips_the_passes_after_the_first_two() {
    let fake = Fake::new(Script {
        answers: BTreeMap::from([(
            "action/authored-step".to_owned(),
            json!({"values": {}, "report": {"notes": [], "metrics": {"open.M.gestureToTabMs": 551}}}),
        )]),
        ..Script::default()
    });
    let names = ["M opens", "M opens, pass 2 of 4", "M opens, pass 3 of 4", "M opens, pass 4 of 4"];
    let profiles: Vec<Value> = names
        .iter()
        .map(|name| {
            json!({"name": name, "key": "m", "method": "longSession", "fixture": "authored", "flags": {}, "flagKeys": [],
                "requiredExecutables": [], "setups": [], "steps": [],
                "program": [{"action": "authored-step", "args": {"part": "measure", "scenario": "m", "suite": "long-session", "timeoutMs": 300_000},
                    "uses": {"takes": [], "answers": []}}]})
        })
        .collect();
    let actions = json!({"authored-step": authored_step("long-session", "m", &["measure"])});
    let document = authored_document("long-session", "acp", "AirLongSessionPerformanceUiTest", &actions, &json!(profiles));
    let mut lane = lane_document();
    lane.performance_series = names
        .iter()
        .map(|name| avl_wire::program::lane::PerformanceSeries {
            test_class_name: "com.intellij.air.integration.acp.AirLongSessionPerformanceUiTest".to_owned(),
            scenario: (*name).to_owned(),
            project: "air/long-session/M".to_owned(),
            method: "AirLongSessionPerformanceUiTest#longSession".to_owned(),
            artifact_path: "air-long-session/M".to_owned(),
        })
        .collect();
    let baseline = crate::lane::early_stop::tests::long_session_baseline();
    let ran = run_set(
        &fake,
        &[suite_of(&document)],
        &Setup {
            document: lane,
            baseline: Some(baseline),
            ..Setup::default()
        },
    );
    let finished: Vec<&Value> = ran.events("testFinished");
    assert_eq!(
        finished
            .iter()
            .map(|record| record["displayName"].as_str().unwrap())
            .collect::<Vec<_>>(),
        ["M opens", "M opens, pass 2 of 4"]
    );
    let skipped = ran.events("testSkipped");
    assert_eq!(skipped.len(), 2);
    assert_eq!(skipped[0]["displayName"], "M opens, pass 3 of 4");
    assert!(
        skipped[0]["reason"]
            .as_str()
            .unwrap()
            .starts_with("the 2 passes so far of air/long-session/M are in the band of the nights before"),
        "{}",
        skipped[0]["reason"]
    );
    assert_eq!(fake.bodies("action/authored-step").len(), 2, "the skipped passes send no request");
}
