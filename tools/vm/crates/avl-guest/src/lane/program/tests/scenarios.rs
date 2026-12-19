//! The scenario stream: the recorder, the resets around a scenario, the golden transcript, the timeouts and the evidence of a failed scenario.

use pretty_assertions::assert_eq;

use super::*;

/// The trace lines with the clock of each call and the temporary root taken out, so a run compares with the golden byte
/// for byte.
fn without_clock(trace: &[String]) -> String {
    trace
        .iter()
        .map(|line| {
            let mut command: Value = serde_json::from_str(line).unwrap();
            if command["op"] == "call" {
                command["startMs"] = json!(1);
                command["durationMs"] = json!(0);
            }
            if command["op"] == "hello" {
                command["root"] = json!("/vm/iterations/iter-golden/air-traces");
            }
            let decoded = protocol::decode_command(command.to_string().as_bytes()).unwrap();
            String::from_utf8(protocol::encode_command(&decoded).unwrap()).unwrap() + "\n"
        })
        .collect()
}

// The generator writes each suite document pretty-printed, and the recorder reads one command per line. So the
// program of a scenario reaches the recorder on one line, as the same value, and the stream says no trace failure.
#[test]
fn a_pretty_printed_suite_document_reaches_the_recorder_one_line_per_command() {
    let fake = green_fake();
    let (vocabulary, profile) = green_story();
    let document = story_document(&vocabulary, &json!([profile]));
    let ran = run(&fake, &[suite_of_bytes(serde_json::to_vec_pretty(&document).unwrap())], None);
    let scenario: Value = serde_json::from_str(ran.trace.iter().find(|line| line.starts_with(r#"{"op":"scenario""#)).unwrap()).unwrap();
    assert_eq!(scenario["program"], profile);
    assert_eq!(ran.events("traceFailed"), Vec::<&Value>::new());
    assert_eq!(ran.events("testFinished")[0]["status"], "SUCCESSFUL");
}

// A recorder that refuses the scenarios records no bundle. The stream says the first cause once as `traceFailed`, and
// the scenarios run as they would with no recorder.
#[test]
fn a_recorder_that_refuses_the_scenarios_is_one_trace_failure_of_the_stream() {
    let fake = green_fake();
    let (vocabulary, profile) = green_story();
    let mut second = profile.clone();
    second["name"] = json!("rename-again");
    let recording = Recording {
        refuse_scenarios: true,
        ..Recording::default()
    };
    let ran = run_set(
        &fake,
        &[story(&vocabulary, &json!([profile, second]))],
        &Setup {
            recording,
            ..Setup::default()
        },
    );
    let failed = ran.events("traceFailed");
    assert_eq!(failed.len(), 1, "{failed:#?}");
    assert_eq!(
        failed[0]["reason"],
        "the recorder refused the scenario 'rename-closed-project-session': a command line is not a JSON object"
    );
    assert_eq!(ran.trace.len(), 3, "{:#?}", ran.trace);
    assert_eq!(ran.statuses(), [&json!("SUCCESSFUL"), &json!("SUCCESSFUL")]);
}

// The reset after a passed scenario leaves the IDE clean, and nothing runs on it before the next scenario of the
// suite. So that scenario sends no reset before. A scenario after a failed one, or after a reset after that recycled
// the IDE, resets before again.
#[test]
fn a_scenario_after_a_passed_one_of_its_suite_sends_no_reset_before() {
    let resets_of = |fake: &Fake| -> Vec<Value> {
        fake.bodies(&format!("{BRIDGE}Reset"))
            .iter()
            .map(|reset| reset["afterScenario"].clone())
            .collect()
    };
    let (vocabulary, profile) = green_story();
    let mut second = profile.clone();
    second["name"] = json!("rename-again");

    let fake = green_fake();
    let ran = run(&fake, &[story(&vocabulary, &json!([profile, second]))], None);
    assert_eq!(ran.statuses(), [&json!("SUCCESSFUL"), &json!("SUCCESSFUL")]);
    assert_eq!(resets_of(&fake), [json!(false), json!(true), json!(true)]);

    let failure = json!({"type": "java.lang.AssertionError", "message": "expected the title 'Renamed'", "stack": []});
    let fake = green_fake_with(Script {
        failures: BTreeMap::from([("assertion/rename-session-title".to_owned(), failure)]),
        ..Script::default()
    });
    let ran = run(&fake, &[story(&vocabulary, &json!([profile, second]))], None);
    assert_eq!(ran.statuses(), [&json!("FAILED"), &json!("FAILED")]);
    assert_eq!(resets_of(&fake), [json!(false), json!(true), json!(false), json!(true)]);

    let fake = green_fake_with(Script {
        resets: VecDeque::from([Value::Null, json!("a session tab survived")]),
        ..Script::default()
    });
    let ran = run(&fake, &[story(&vocabulary, &json!([profile, second]))], None);
    assert_eq!(ran.statuses(), [&json!("SUCCESSFUL"), &json!("SUCCESSFUL")]);
    assert_eq!(*fake.relaunches.lock().unwrap(), [Relaunch::Recycle]);
    assert_eq!(
        resets_of(&fake),
        [json!(false), json!(true), json!(true), json!(false), json!(true)],
        "a reset after that recycled the IDE leaves the next scenario a reset before"
    );
}

// A green scenario: the baseline, the reset before, the preparation chain, each instruction as one request with its
// arguments in camel case, the values it takes and its deadline, then the reset after. The trace is the golden.
#[test]
fn a_green_scenario_runs_between_two_resets_and_writes_the_golden_transcript() {
    let fake = green_fake();
    let (vocabulary, profile) = green_story();
    let ran = run(&fake, &[story(&vocabulary, &json!([profile]))], None);

    assert_eq!(
        fake.requests().into_iter().map(|(_, kind)| kind).collect::<Vec<_>>(),
        [
            "ResetManagedAgents",
            "Reset",
            "StepSequence",
            "action/rename-session-select",
            "assertion/rename-session-title",
            "Reset"
        ]
    );
    let select = &fake.bodies("action/rename-session-select")[0];
    assert_eq!(
        select,
        &json!({"type": "action/rename-session-select", "surface": "GLOBAL_PROMPT", "terminalBaseline": ["terminal-1"], "timeoutMs": 180_000})
    );
    let title = &fake.bodies("assertion/rename-session-title")[0];
    assert_eq!(title["session"], json!({"id": "s-1"}));
    assert_eq!(title["jetBrainsCloudUrl"], json!("http://127.0.0.1:32000"));
    let resets = fake.bodies(&format!("{BRIDGE}Reset"));
    assert_eq!(
        resets.iter().map(|reset| reset["afterScenario"].clone()).collect::<Vec<_>>(),
        [json!(false), json!(true)]
    );
    assert_eq!(resets[0]["flagKeys"], json!(["air.inline.empty.state.prompt"]));
    assert_eq!(
        resets
            .iter()
            .map(|reset| reset["agentLoginAcpAgentIds"].clone())
            .collect::<Vec<_>>(),
        [json!(["acp.air-scenario-rename"]), json!(["acp.air-scenario-rename"])]
    );
    let chain = &fake.bodies(&format!("{BRIDGE}StepSequence"))[0];
    assert_eq!(
        chain["steps"]
            .as_array()
            .unwrap()
            .iter()
            .map(|step| step["type"].as_str().unwrap().trim_start_matches(BRIDGE))
            .collect::<Vec<_>>(),
        [
            "SetScenarioFixture",
            "SetRegistryFlag",
            "SeedSessionPresets",
            "RemountEditorEmptyState",
            "SessionTabs"
        ]
    );
    let finished = ran.events("testFinished");
    assert_eq!(finished.len(), 1);
    assert_eq!(finished[0]["status"], "SUCCESSFUL");
    assert_eq!(
        finished[0]["className"],
        "com.intellij.air.integration.flow.generated.ui.AirRenameSessionGeneratedFlowUiTest"
    );
    assert_eq!(finished[0]["methodName"], "generatedFlowScenarios");
    let scenario = |step: &str| (step.to_owned(), "rename-closed-project-session".to_owned());
    assert_eq!(
        ran.timings(),
        [scenario("services-reset"), scenario("services-reset"), scenario("recorder-close")],
        "the reset of the lane services on each side, then the close of the bundle"
    );
    expect_file![avl_testkit::crate_path!("testdata/lane-daemon/transcript.ndjson")].assert_eq(&without_clock(&ran.trace));
}

// A failed instruction fails its scenario with the failure of the IDE, typed. The failure is photographed in its span,
// the reset after still runs, and a step open past its budget gets the IDE dump, as a file, a record and an attachment.
#[test]
fn a_failed_slow_instruction_is_typed_photographed_and_dumped() {
    let failure = json!({"type": "java.lang.AssertionError", "message": "expected the title 'Renamed'",
        "stack": ["Air.check(Air.kt:7)"], "cause": {"type": "java.lang.IllegalStateException", "message": "no tab\nmore"}});
    let fake = Fake::new(Script {
        failures: BTreeMap::from([("assertion/rename-session-title".to_owned(), failure)]),
        delays: BTreeMap::from([("assertion/rename-session-title".to_owned(), Duration::from_millis(1_500))]),
        ..Script::default()
    });
    let ran = run(&fake, &[title_story()], Some(Duration::from_millis(100)));
    let finished = ran.events("testFinished");
    assert_eq!(finished[0]["status"], "FAILED");
    assert_eq!(finished[0]["type"], "java.lang.AssertionError");
    assert_eq!(finished[0]["message"], "expected the title 'Renamed'");
    assert_eq!(
        finished[0]["detail"],
        "at Air.check(Air.kt:7)\nCaused by: java.lang.IllegalStateException: no tab"
    );
    assert_eq!(fake.requests().last().map(|(_, kind)| kind.clone()), Some("Reset".to_owned()));
    let slow = ran.events("slowStep");
    assert_eq!(slow.len(), 1, "{:?}", ran.records);
    assert_eq!(slow[0]["step"], "renames/rename/rename/rename-session-title");
    let dump = slow[0]["ideDump"].as_str().unwrap();
    // The slug of the step keeps its first 40 characters.
    assert!(
        dump.ends_with("slow-steps/01-renames-rename-rename-rename-session-tit-ide-dump.txt"),
        "{dump}"
    );
    assert!(fs::read_to_string(dump).unwrap().contains("\"AWT-EventQueue-0\" RUNNABLE"));
    let ops: Vec<String> = ran
        .trace
        .iter()
        .map(|line| serde_json::from_str::<Value>(line).unwrap())
        .filter(|command| matches!(command["op"].as_str(), Some("snap" | "attach")))
        .map(|command| {
            format!(
                "{} {}",
                command["op"].as_str().unwrap(),
                command["phase"].as_str().or(command["name"].as_str()).unwrap()
            )
        })
        .collect();
    assert_eq!(
        ops,
        [
            "snap boundary",
            "attach IDE dump of the slow step renames/rename/rename/rename-session-title",
            "snap failure",
        ]
    );
}

// A story instruction that the IDE failed reads the trace attachments that the IDE queued, as a part does. The log of
// each session that the IDE shows goes to the span of the failed instruction.
#[test]
fn a_failed_story_instruction_files_the_session_logs_that_the_ide_queued() {
    let failure = json!({"type": "java.lang.IllegalStateException", "message": "the popup row does not name the session"});
    let list = json!({"attachments": [
        {"id": "a1", "kind": "file", "name": "events.jsonl of acp:s-1", "mime": "text/plain", "bytes": 10, "required": true,
            "atMs": 1_790_000_000_000_i64},
    ], "dropped": 0});
    let fake = Fake::new(Script {
        failures: BTreeMap::from([("assertion/rename-session-title".to_owned(), failure)]),
        routes: attachment_routes(&list, [("a1", ("text/plain".to_owned(), b"{\"seq\":0}\n".to_vec()))]),
        ..Script::default()
    });
    let ran = run(&fake, &[title_story()], None);
    assert_eq!(ran.events("testFinished")[0]["status"], "FAILED");
    let after_assertion: Vec<String> = fake
        .requests()
        .into_iter()
        .map(|(_, kind)| kind)
        .skip_while(|kind| kind != "assertion/rename-session-title")
        .skip(1)
        .take(2)
        .collect();
    assert_eq!(
        after_assertion,
        [
            "GET /api/air/ui-test-trace/attachments",
            "GET /api/air/ui-test-trace/attachments/a1"
        ]
    );
    let attached: Vec<(String, String)> = ran.attachments().map(|(name, extension, _)| (name, extension)).collect();
    assert_eq!(attached, [("events.jsonl of acp:s-1".to_owned(), "txt".to_owned())]);
}

// The transport of an instruction waits its deadline and a margin. An IDE that does not answer by then fails the
// scenario, and the failure names the instruction.
#[test]
fn an_instruction_past_its_deadline_fails_and_is_named() {
    let fake = Fake::new(Script {
        delays: BTreeMap::from([("action/rename-session-select".to_owned(), Duration::from_secs(2))]),
        ..Script::default()
    });
    let mut select = ide(&[], &[], &[]);
    select["timeoutMs"] = json!(200);
    let vocabulary = json!({"runnerAnswers": [], "actions": {"rename-session-select": select}, "assertions": {}});
    let instructions = json!([{"action": "rename-session-select"}]);
    let ran = run_with(
        &fake,
        &[story(&vocabulary, &json!([scenario("hangs", &instructions)]))],
        None,
        Duration::from_millis(100),
        Duration::from_mins(30),
    );
    let finished = ran.events("testFinished");
    assert_eq!(finished[0]["status"], "FAILED");
    assert_eq!(finished[0]["type"], kind::BRIDGE);
    let message = finished[0]["message"].as_str().unwrap();
    assert!(
        message.starts_with("the instruction 'rename-session-select' got no answer: POST /api/air/ui-test: the deadline passed"),
        "{message}"
    );
}

// A scenario past the active execution timeout expires the run: the watchdog writes `watchdogExpired` and kills the IDE.
// The request in flight then fails, and the scenario ends as ABORTED, not FAILED, because its failure is no verdict about
// it. No later scenario starts.
#[test]
fn a_scenario_past_its_timeout_is_aborted_and_no_later_scenario_starts() {
    let fake = Fake::new(Script {
        delays: BTreeMap::from([("action/rename-session-select".to_owned(), Duration::from_millis(2_500))]),
        ..Script::default()
    });
    let ran = run_with(
        &fake,
        &[select_story(&["hangs", "never"])],
        Some(Duration::from_mins(1)),
        INSTRUCTION_MARGIN,
        Duration::from_millis(500),
    );
    assert_eq!(ran.events("watchdogExpired").len(), 1, "{:?}", ran.records);
    assert_eq!(ran.events("watchdogExpired")[0]["reason"], "active_execution_timeout");
    let finished = ran.events("testFinished");
    assert_eq!(finished.len(), 1);
    assert_eq!(finished[0]["status"], "ABORTED");
    assert_eq!(ran.events("testStarted").len(), 1);
    ran.assert_done_aborted();
}

/// Writes the Codex daemon directory of the IDE of `fake`: the ledger, two daemon records, a record that is no JSON
/// object, and the log of one daemon. The record `older` changed an hour before the record `cd555461`.
fn write_codex_daemons(fake: &Fake) {
    let directory = fake.context.path().join(SYSTEM_DIR).join(CODEX_DAEMONS_DIR);
    fs::create_dir_all(&directory).unwrap();
    fs::write(directory.join(CODEX_LEDGER_FILE), r#"{"version":3,"generations":[]}"#).unwrap();
    for id in ["older", "cd555461"] {
        let record = format!(
            r#"{{"launchId":"{id}","processIds":[],"startupConfigArgs":["-c","mcp_servers.idea.url=x"],"tcpUrl":"ws://127.0.0.1:1"}}"#
        );
        fs::write(directory.join(format!("{id}.json")), record).unwrap();
    }
    fs::write(directory.join("broken.json"), "not a record").unwrap();
    fs::write(directory.join("cd555461.log"), "the log of a daemon").unwrap();
    for (id, ago) in [("older", Duration::from_hours(1)), ("broken", Duration::from_hours(2))] {
        fs::File::open(directory.join(format!("{id}.json")))
            .unwrap()
            .set_modified(SystemTime::now() - ago)
            .unwrap();
    }
}

/// The Codex files that the trace of `ran` attached, as the title and the text of each.
fn codex_attachments(ran: &Ran) -> Vec<(String, String)> {
    ran.trace
        .iter()
        .map(|line| serde_json::from_str::<Value>(line).unwrap())
        .filter(|command| command["op"] == "attach" && command["name"].as_str().is_some_and(|name| name.starts_with("Codex daemon")))
        .map(|command| {
            let text = fs::read_to_string(command["file"].as_str().unwrap()).unwrap();
            (command["name"].as_str().unwrap().to_owned(), text)
        })
        .collect()
}

/// Runs one scenario of one assertion against `fake`.
fn run_one_assertion(fake: &Fake) -> Ran {
    let vocabulary = json!({"runnerAnswers": [], "actions": {}, "assertions": {"terminal-panel-mounts": ide(&[], &[], &[])}});
    let instructions = json!([{"assertion": "terminal-panel-mounts", "expectation": "The terminal panel mounts."}]);
    run(fake, &[story(&vocabulary, &json!([scenario("reopens", &instructions)]))], None)
}

/// A lane whose assertion `terminal-panel-mounts` fails.
fn failing_assertion() -> Fake {
    let failure = json!({"type": "java.lang.AssertionError", "message": "no terminal panel", "stack": ["Air.check(Air.kt:7)"]});
    Fake::new(Script {
        failures: BTreeMap::from([("assertion/terminal-panel-mounts".to_owned(), failure)]),
        ..Script::default()
    })
}

// A failed scenario attaches the Codex daemon ledger of the IDE as it is, and then each daemon record, the newest first,
// without its startup arguments and its URL. A record that is no JSON object is a note, and a daemon log stays out. A
// passed scenario attaches none, and a failed scenario of an IDE with no Codex daemon directory attaches none.
#[test]
fn a_failed_scenario_attaches_the_codex_daemon_ledger_and_records_of_the_ide() {
    let failing = failing_assertion();
    write_codex_daemons(&failing);
    let ran = run_one_assertion(&failing);
    assert_eq!(ran.events("testFinished")[0]["status"], "FAILED");
    let record = |id: &str| format!("{{\n  \"launchId\": \"{id}\",\n  \"processIds\": []\n}}");
    assert_eq!(
        codex_attachments(&ran),
        [
            (
                "Codex daemon ledger.json".to_owned(),
                r#"{"version":3,"generations":[]}"#.to_owned()
            ),
            ("Codex daemon cd555461.json".to_owned(), record("cd555461")),
            ("Codex daemon older.json".to_owned(), record("older")),
        ]
    );
    assert!(
        ran.events("output").iter().any(|record| record["text"]
            .as_str()
            .unwrap()
            .ends_with("broken.json: it is no JSON object, so its private fields cannot be dropped")),
        "{:?}",
        ran.events("output")
    );

    let passing = Fake::new(Script::default());
    write_codex_daemons(&passing);
    let ran = run_one_assertion(&passing);
    assert_eq!(ran.events("testFinished")[0]["status"], "SUCCESSFUL");
    assert_eq!(codex_attachments(&ran), []);

    let ran = run_one_assertion(&failing_assertion());
    assert_eq!(ran.events("testFinished")[0]["status"], "FAILED");
    assert_eq!(codex_attachments(&ran), []);
}

// The vocabulary of a suite document states the ids of each of its scenarios. A selection can remove scenarios from a
// selected suite, as a selector of one scenario does. So the runner holds the suite to the check of its whole document:
// a suite that lost a scenario runs its other scenarios, and a document with an id that no scenario runs still fails.
#[test]
fn a_suite_that_lost_a_scenario_keeps_the_check_of_its_whole_document() {
    let vocabulary = json!({"runnerAnswers": [], "actions": {"rename-session-select": ide(&[], &[], &[])},
        "assertions": {"rename-session-title": ide(&[], &[], &[])}});
    let selects = scenario("selects", &json!([{"action": "rename-session-select"}]));
    let titles = scenario(
        "titles",
        &json!([{"assertion": "rename-session-title", "expectation": "The title shows."}]),
    );
    let mut suite = story(&vocabulary, &json!([selects, titles]));
    suite.retain_scenarios(|profile| profile.name == "selects");
    let ran = run(&Fake::new(Script::default()), &[suite], None);
    assert_eq!(ran.events("containerFailed"), Vec::<&Value>::new());
    assert_eq!(ran.finished_statuses(), [("selects".to_owned(), "SUCCESSFUL".to_owned())]);

    let bytes = story_document(&vocabulary, &json!([selects])).to_string().into_bytes();
    let stale = suites_of(vec![(parse_suite_program(&bytes).unwrap(), bytes)]).unwrap().remove(0);
    let ran = run(&Fake::new(Script::default()), &[stale], None);
    let failed = ran.events("containerFailed");
    assert_eq!(failed[0]["type"], "lane_document");
    assert_eq!(
        failed[0]["message"],
        "the suite document 'rename-session' does not fit its vocabulary: the vocabulary states the assertion \
         'rename-session-title', which no instruction runs"
    );
    assert_eq!(ran.events("testStarted"), Vec::<&Value>::new());
}
