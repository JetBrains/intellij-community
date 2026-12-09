//! The bare suite that runs last on its own IDE.

use pretty_assertions::assert_eq;

use super::{BTreeMap, Fake, Ordering, Script, Suite, ide, json, run, scenario, story, suite_of};

/// The id of the start-up measurement of a bare IDE.
const STARTUP: &str = "startup-class-loading-within-budget";

/// The suite document `startup-class-loading`: one scenario of a bare IDE whose program is the start-up measurement.
pub(super) fn startup_class_loading() -> Suite {
    let document = json!({
        "schemaVersion": 2, "suite": "startup-class-loading", "lane": "UI", "testClassName": "AirStartupClassLoadingBudgetUiTest",
        "authored": true, "launch": {"profile": "bare", "key": "air-startup-class-loading"},
        "labels": [{"name": "testClass", "value": "com.intellij.air.integration.startup.AirStartupClassLoadingBudgetUiTest"}],
        "restartsIde": false, "modules": [], "implementationFlows": [],
        "vocabulary": {"runnerAnswers": [], "actions": {STARTUP: {"side": "ide", "timeoutMs": 600_000, "restarts": 0,
            "answers": [], "mayAnswer": [], "takes": [], "mayTake": [], "params": {}}}, "assertions": {}},
        "fixtures": {"bare": {}},
        "profiles": [{"name": "Air loads no more classes than its budget while a project opens", "fixture": "bare",
            "flags": {}, "flagKeys": [], "requiredExecutables": [], "setups": [], "steps": [],
            "program": [{"action": STARTUP}]}],
    });
    suite_of(&document)
}

// A suite of a bare IDE runs after the suites of the shared IDE, on an IDE of its own. The bare IDE gets no reset, no
// baseline and no preparation: its one request is the measurement. The tables that the measurement answers go into the
// run log and, once the scenario opened in the trace, to the recorder as an attachment.
#[test]
fn a_bare_suite_runs_last_on_its_own_ide_and_its_one_request_is_its_instruction() {
    let fake = Fake::new(Script {
        answers: BTreeMap::from([(
            format!("action/{STARTUP}"),
            json!({"attachments": [{"title": "Air start-up class loading", "contentType": "text/plain",
                "fileName": "air-startup-class-loading.txt", "text": "com.intellij.air: 3879 classes over 195 loaders"}]}),
        )]),
        ..Script::default()
    });
    let vocabulary = json!({"runnerAnswers": [], "actions": {"rename-session-select": ide(&[], &[], &[])}, "assertions": {}});
    let story = story(
        &vocabulary,
        &json!([scenario("renames", &json!([{"action": "rename-session-select"}]))]),
    );
    let ran = run(&fake, &[startup_class_loading(), story], None);
    assert_eq!(*fake.bare.lock().unwrap(), ["launch", "end"]);
    let on_bare: Vec<String> = fake
        .requests()
        .into_iter()
        .filter(|(pid, _)| *pid == 2)
        .map(|(_, kind)| kind)
        .collect();
    assert_eq!(on_bare, [format!("action/{STARTUP}")]);
    let finished = ran.finished_statuses();
    assert_eq!(
        finished,
        [
            ("renames".to_owned(), "SUCCESSFUL".to_owned()),
            (
                "Air loads no more classes than its budget while a project opens".to_owned(),
                "SUCCESSFUL".to_owned()
            ),
        ]
    );
    assert!(
        ran.events("output").iter().any(|record| record["text"]
            == format!("[attachment] {STARTUP}: Air start-up class loading\ncom.intellij.air: 3879 classes over 195 loaders")),
        "{:?}",
        ran.events("output")
    );
    let bare_trace: Vec<&String> = ran
        .trace
        .iter()
        .skip_while(|line| !line.contains(r#""name":"Air loads no more classes than its budget while a project opens""#))
        .collect();
    assert!(bare_trace[0].starts_with(r#"{"op":"scenario""#), "{bare_trace:?}");
    // The slice of a bare IDE starts at the first byte of its fresh log, so it holds the start-up records.
    assert!(bare_trace[0].ends_with(r#","logFrom":0}"#), "{bare_trace:?}");
    let timed = |step: &str, subject: &str| (step.to_owned(), subject.to_owned());
    let bare = "Air loads no more classes than its budget while a project opens";
    assert_eq!(
        ran.timings(),
        [
            timed("services-reset", "renames"),
            timed("services-reset", "renames"),
            timed("recorder-close", "renames"),
            timed("bare-launch", "startup-class-loading"),
            timed("bare-program", bare),
            timed("recorder-close", bare),
        ]
    );
    let shared = ran
        .trace
        .iter()
        .find(|line| line.starts_with(r#"{"op":"scenario""#) && line.contains(r#""name":"renames""#))
        .unwrap();
    assert!(!shared.contains("logFrom"), "{shared}");
    assert!(
        bare_trace[1].starts_with(r#"{"op":"attach""#) && bare_trace[1].contains(r#""name":"Air start-up class loading""#),
        "{bare_trace:?}"
    );
    assert!(
        bare_trace.iter().all(|line| !line.starts_with(r#"{"op":"span""#)),
        "the measurement ran before the scenario opened: {bare_trace:?}"
    );
}

// A bare IDE that does not get ready fails its suite as one container failure, and the lane gets its IDE back.
#[test]
fn a_bare_ide_that_does_not_get_ready_fails_its_suite_and_the_lane_takes_its_ide_back() {
    let fake = Fake::new(Script::default());
    fake.bare_launch_fails.store(true, Ordering::SeqCst);
    let ran = run(&fake, &[startup_class_loading()], None);
    assert_eq!(*fake.bare.lock().unwrap(), ["launch", "end"]);
    let failed = ran.events("containerFailed");
    assert_eq!(failed.len(), 1);
    assert_eq!(failed[0]["type"], "lane_launch");
    assert_eq!(
        failed[0]["message"],
        "the bare IDE of the suite 'startup-class-loading' did not get ready: lane_ide_not_ready: the IDE of \
         'air-startup-class-loading' did not get ready"
    );
    assert_eq!(ran.events("testStarted"), Vec::<&serde_json::Value>::new());
    assert!(fake.requests().is_empty(), "{:?}", fake.requests());
}
