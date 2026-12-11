//! The recycle of the lane IDE: a dirty reset, the reset budget, a restart, the prologue of a suite and the recycle proof.

use pretty_assertions::assert_eq;

use super::*;

/// The `relaunch` spans of the trace under the `restart` span of `key`: each key, and the status and the error type of
/// its end.
fn relaunch_parts(trace: &[String], key: &str) -> Vec<(String, String, Option<String>)> {
    let lines: Vec<Value> = trace.iter().map(|line| serde_json::from_str::<Value>(line).unwrap()).collect();
    let restart = lines
        .iter()
        .find(|line| line["op"] == "span" && line["key"] == key)
        .unwrap_or_else(|| panic!("no span {key}: {trace:?}"));
    lines
        .iter()
        .filter(|line| line["op"] == "span" && line["parent"] == restart["id"])
        .map(|span| {
            let end = lines.iter().find(|line| line["op"] == "end" && line["id"] == span["id"]).unwrap();
            (
                span["key"].as_str().unwrap().to_owned(),
                end["status"].as_str().unwrap().to_owned(),
                end["error"]["type"].as_str().map(str::to_owned),
            )
        })
        .collect()
}

// A recycle whose IDE does not get ready ends its readiness part with the code of the refusal, and runs no part after it.
#[test]
fn a_recycle_that_does_not_get_ready_fails_its_ready_part_with_the_refusal_code() {
    let fake = Fake::new(Script {
        resets: VecDeque::from([json!("2 editor tabs remain open")]),
        ..Script::default()
    });
    *fake.refused_part.lock().unwrap() = Some(RelaunchPart::Ready);
    let ran = run(&fake, &[select_story(&["renames"])], None);
    assert_eq!(ran.events("testFinished")[0]["status"], "FAILED");
    let passed = |key: &str| (key.to_owned(), "passed".to_owned(), None);
    assert_eq!(
        relaunch_parts(&ran.trace, "restart:recycle"),
        [
            passed("relaunch:quit"),
            passed("relaunch:down"),
            passed("relaunch:launch"),
            (
                "relaunch:ready".to_owned(),
                "failed".to_owned(),
                Some(crate::lane::readiness::NOT_READY_CODE.to_owned())
            ),
        ]
    );
}

// A reset that does not hold recycles the IDE once, and the scenario runs and passes on the new pid.
#[test]
fn a_dirty_reset_recycles_once_and_the_scenario_passes_on_a_new_pid() {
    let fake = Fake::new(Script {
        resets: VecDeque::from([json!("2 editor tabs remain open")]),
        ..Script::default()
    });
    let ran = run(&fake, &[select_story(&["renames"])], None);
    assert_eq!(*fake.relaunches.lock().unwrap(), [Relaunch::Recycle]);
    assert_eq!(ran.events("testFinished")[0]["status"], "SUCCESSFUL");
    let select = fake
        .requests()
        .into_iter()
        .find(|(_, kind)| kind == "action/rename-session-select")
        .unwrap();
    assert_eq!(select.0, 2, "the scenario runs on the recycled IDE");
    assert!(
        ran.trace.iter().any(|line| line.contains(r#""key":"restart:recycle""#)),
        "{:?}",
        ran.trace
    );
    assert!(
        ran.events("output")
            .iter()
            .any(|record| record["text"].as_str().unwrap().starts_with(
                "The IDE was recycled 1 time(s): before 'renames': Air state reset (before 'renames') failed: 2 editor tabs remain open"
            ))
    );
}

// Resets that never hold spend the budget of three recycles. The scenarios that fail are failures, and every scenario
// after the exhaustion is skipped with the sentence that names the history.
#[test]
fn resets_that_never_hold_spend_the_budget_and_skip_the_rest() {
    let fake = Fake::new(Script {
        resets: (0..20).map(|_| json!("dirty")).collect(),
        ..Script::default()
    });
    let ran = run(&fake, &[select_story(&["first", "second", "third"])], None);
    assert_eq!(fake.relaunches.lock().unwrap().len(), MAX_RECYCLES_IN_TEST);
    let statuses = ran.finished_statuses();
    assert_eq!(
        statuses,
        [
            ("first".to_owned(), "FAILED".to_owned()),
            ("second".to_owned(), "FAILED".to_owned())
        ]
    );
    let skipped = ran.events("testSkipped");
    assert_eq!(skipped.len(), 1);
    let reason = skipped[0]["reason"].as_str().unwrap();
    assert!(
        reason.starts_with("scenario 'third' never ran: the shared IDE was recycled 3 time(s) and isolation still failed: "),
        "{reason}"
    );
    assert!(ran.events("testStarted").iter().all(|record| record["displayName"] != "third"));
}

const MAX_RECYCLES_IN_TEST: usize = crate::lane::recycle::MAX_RECYCLES;

// `restart-ide` performs `whileDown` while the IDE is down, states the fixture again to the new IDE, and answers
// `whileDownReads` to the next instruction.
#[test]
fn a_restart_performs_while_down_and_states_the_fixture_again() {
    let fake = Fake::new(Script::default());
    let file = fake.context.path().join("config/options/workspace.xml");
    fs::create_dir_all(file.parent().unwrap()).unwrap();
    fs::write(&file, "<before/>").unwrap();
    fake.script.lock().unwrap().answers.insert(
        "action/rename-session-select".to_owned(),
        json!({"whileDown": [{"type": "append", "path": "config/options/workspace.xml", "text": "<after/>"}, {"type": "read", "path": "config/options/workspace.xml"}]}),
    );
    let restart = json!({"side": "host", "timeoutMs": 840_000, "restarts": 1, "answers": ["whileDown", "whileDownReads"],
        "mayAnswer": [], "takes": [], "mayTake": ["whileDown"], "params": {}});
    let vocabulary = json!({"runnerAnswers": [],
        "actions": {"rename-session-select": ide(&["whileDown"], &[], &[]), "restart-ide": restart},
        "assertions": {"rename-session-title": ide(&[], &[], &["whileDownReads"])}});
    let instructions = json!([
        {"action": "rename-session-select"},
        {"action": "restart-ide"},
        {"assertion": "rename-session-title", "expectation": "The layout is restored."},
    ]);
    let ran = run(&fake, &[story(&vocabulary, &json!([scenario("restarts", &instructions)]))], None);
    assert_eq!(ran.events("testFinished")[0]["status"], "SUCCESSFUL", "{:?}", ran.records);
    assert_eq!(*fake.relaunches.lock().unwrap(), [Relaunch::Restart]);
    assert_eq!(fs::read_to_string(&file).unwrap(), "<before/><after/>");
    let kinds: Vec<(u32, String)> = fake.requests();
    let restated = kinds
        .iter()
        .position(|(pid, kind)| *pid == 2 && kind == "SetScenarioFixture")
        .unwrap();
    let title = kinds.iter().position(|(_, kind)| kind == "assertion/rename-session-title").unwrap();
    assert!(restated < title, "{kinds:?}");
    assert_eq!(
        fake.bodies("assertion/rename-session-title")[0]["whileDownReads"],
        json!({"config/options/workspace.xml": "<before/><after/>"})
    );
    let spans: Vec<Value> = ran
        .trace
        .iter()
        .map(|line| serde_json::from_str::<Value>(line).unwrap())
        .filter(|line| line["op"] == "span")
        .collect();
    let under = |parent: &str| -> Vec<(&str, &str)> {
        let parent = spans.iter().find(|span| span["key"] == parent).unwrap();
        spans
            .iter()
            .filter(|span| span["parent"] == parent["id"])
            .map(|span| (span["key"].as_str().unwrap(), span["title"].as_str().unwrap()))
            .collect()
    };
    assert_eq!(
        under("restart:ide"),
        [
            ("relaunch:quit", "[relaunch] quit"),
            ("relaunch:down", "[relaunch] while down"),
            ("relaunch:launch", "[relaunch] launch"),
            ("relaunch:ready", "[relaunch] ready"),
            ("relaunch:ping", "[relaunch] robot and ping"),
        ]
    );
    assert_eq!(
        under("relaunch:quit"),
        [
            ("relaunch:quit/request", "[relaunch] quit request"),
            ("relaunch:quit/exit", "[relaunch] process exit")
        ]
    );
}

// A value that the IDE may answer and did not is no answer, so the instruction that takes it fails by name.
#[test]
fn a_missing_take_fails_the_scenario_with_the_sentence_of_the_host() {
    let fake = Fake::new(Script::default());
    let vocabulary = json!({"runnerAnswers": [],
        "actions": {"rename-session-select": ide(&[], &["session"], &[])},
        "assertions": {"rename-session-title": ide(&[], &[], &["session"])}});
    let instructions = json!([
        {"action": "rename-session-select"},
        {"assertion": "rename-session-title", "expectation": "The title shows."},
    ]);
    let ran = run(&fake, &[story(&vocabulary, &json!([scenario("misses", &instructions)]))], None);
    let finished = ran.events("testFinished");
    assert_eq!(finished[0]["status"], "FAILED");
    assert_eq!(finished[0]["type"], kind::VALUE);
    assert_eq!(
        finished[0]["message"],
        "the instruction 'rename-session-title' takes the value 'session', and no earlier instruction answered it"
    );
    assert_eq!(fake.bodies("assertion/rename-session-title"), Vec::<Value>::new());
}

// A story suite whose fixture carries no bridge requests fails its prologue as one container failure, and runs nothing.
#[test]
fn a_suite_without_its_bridge_requests_fails_its_prologue() {
    let fake = Fake::new(Script::default());
    let mut suite = story(
        &json!({"runnerAnswers": [], "actions": {"rename-session-select": ide(&[], &[], &[])}, "assertions": {}}),
        &json!([scenario("prepared", &json!([{"action": "rename-session-select"}]))]),
    );
    suite.program.fixtures.get_mut("fixture").unwrap().bridge = None;
    let ran = run(&fake, &[suite], None);
    let failed = ran.events("containerFailed");
    assert_eq!(failed.len(), 1);
    assert_eq!(failed[0]["type"], kind::DOCUMENT);
    assert_eq!(ran.events("testStarted"), Vec::<&Value>::new());
    assert_eq!(fake.requests(), Vec::<(u32, String)>::new());
}

/// The authored document `lane-recycle-smoke`: the proof of the recycle, a restart, and one part that reads the driven
/// project on the restarted IDE.
fn recycle_smoke() -> Suite {
    let host = |restarts: u32| {
        json!({"side": "host", "timeoutMs": 840_000, "restarts": restarts, "answers": [], "mayAnswer": [], "takes": [],
            "mayTake": [], "params": {}})
    };
    let actions = json!({"authored-step": authored_step("lane-recycle-smoke", "recycle", &["driven-project-read"]),
        "recycle-through-failed-reset": host(1), "restart-ide": host(1)});
    let profiles = json!([{"name": "failed reset recycles one warm IDE and retries on the replacement", "key": "recycle",
    "method": "recycleSmokeScenarios", "fixture": "authored-lane-recycle-smoke", "flags": {}, "flagKeys": [],
    "requiredExecutables": [], "setups": [], "steps": [],
    "program": [
        {"action": "recycle-through-failed-reset"},
        {"action": "restart-ide"},
        {"action": "authored-step", "args": {"part": "driven-project-read", "scenario": "recycle",
            "suite": "lane-recycle-smoke", "timeoutMs": 180_000}, "uses": {"answers": [], "takes": []}},
    ]}]);
    let mut document = authored_document("lane-recycle-smoke", "flow", "AirFlowRecycleSmokeUiTest", &actions, &profiles);
    document["restartsIde"] = json!(true);
    document["fixtures"] = json!({"authored-lane-recycle-smoke": {}});
    suite_of(&document)
}

// The proof of the recycle fails its first reset on purpose. The runner recycles the IDE once and resets the
// replacement, then the program restarts the IDE and reads the driven project on the third IDE. The proof spends no
// recycle of the run, so a later reset that does not hold still finds the whole budget.
#[test]
fn the_recycle_proof_recycles_once_and_resets_the_replacement_on_a_new_pid() {
    let fake = Fake::new(Script::default());
    let ran = run(&fake, &[recycle_smoke()], None);
    let finished = ran.events("testFinished");
    assert_eq!(finished[0]["status"], "SUCCESSFUL", "{finished:?}");
    assert_eq!(*fake.relaunches.lock().unwrap(), [Relaunch::Recycle, Relaunch::Restart]);
    let resets: Vec<u32> = fake
        .requests()
        .into_iter()
        .filter(|(_, kind)| kind == "Reset")
        .map(|(pid, _)| pid)
        .collect();
    assert_eq!(
        resets,
        [1, 2, 3],
        "the reset before the scenario, the reset of the replacement, and the reset after the scenario"
    );
    let part = fake
        .requests()
        .into_iter()
        .find(|(_, kind)| kind == "action/authored-step")
        .unwrap();
    assert_eq!(part.0, 3, "the part reads the IDE of the restart");
    let lists: Vec<u32> = fake
        .requests()
        .into_iter()
        .filter(|(_, kind)| kind == "GET /api/air/ui-test-trace/attachments")
        .map(|(pid, _)| pid)
        .collect();
    assert_eq!(
        lists,
        [2, 3],
        "the runner reads the attachments before the restart quits the IDE, and after the part"
    );
    assert!(
        ran.events("output")
            .iter()
            .any(|record| record["text"].as_str().unwrap().starts_with(
                "The IDE was recycled 1 time(s): before 'lane-recycle-smoke/recycle': the first reset of \
             'lane-recycle-smoke/recycle' fails on purpose"
            )),
        "{:?}",
        ran.events("output")
    );
    assert!(
        ran.trace.iter().any(|line| line.contains(r#""key":"restart:recycle""#)),
        "{:?}",
        ran.trace
    );
}

// A recycle that leaves the same IDE process on the bridge proves nothing, so the proof fails and names the pid.
#[test]
fn a_recycle_that_keeps_the_ide_process_fails_the_proof() {
    let fake = Fake::new(Script::default());
    fake.relaunch_keeps_pid.store(true, Ordering::SeqCst);
    let ran = run(&fake, &[recycle_smoke()], None);
    let finished = ran.events("testFinished");
    assert_eq!(finished[0]["status"], "FAILED");
    assert_eq!(finished[0]["type"], "lane_host_id");
    assert_eq!(finished[0]["message"], "the recycle kept the IDE process 1");
}
