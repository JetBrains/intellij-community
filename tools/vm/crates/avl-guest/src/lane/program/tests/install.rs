//! The install of the managed agents and its baseline.

use pretty_assertions::assert_eq;
use serde_json::Value;

use super::*;

/// The type of the install request of the managed agents.
const INSTALL: &str = "com.intellij.air.integration.bridge.InstallManagedAgents";

/// A story suite whose fixture starts with Codex installed, with the install request `install` or none.
fn installing_suite(install: Option<&Value>) -> Suite {
    let vocabulary = json!({"runnerAnswers": [], "actions": {"rename-session-select": ide(&[], &[], &[])}, "assertions": {}});
    let mut document = story_document(
        &vocabulary,
        &json!([scenario("renames", &json!([{"action": "rename-session-select"}]))]),
    );
    document["fixtures"]["fixture"]["preinstalled"] = json!(["codex"]);
    if let Some(install) = install {
        document["managedAgentInstall"] = install.clone();
    }
    suite_of(&document)
}

// A suite whose fixture starts with installed agents sends its install request once, after the managed-agent
// baseline and before the reset of its first scenario. The install answers null, and the scenario runs.
#[test]
fn a_suite_installs_its_managed_agents_once_after_the_baseline() {
    let install = json!({"type": INSTALL, "agents": [{"displayName": "Codex", "fullAgentId": "acp.registry.codex-acp"}],
        "timeoutMs": 300_000});
    let fake = Fake::new(Script {
        answers: BTreeMap::from([(INSTALL.to_owned(), Value::Null)]),
        ..Script::default()
    });
    let ran = run(&fake, &[installing_suite(Some(&install))], None);
    assert_eq!(ran.events("testFinished")[0]["status"], "SUCCESSFUL");
    let order: Vec<String> = fake.requests().into_iter().map(|(_, kind)| kind).collect();
    assert_eq!(
        order,
        [
            "ResetManagedAgents",
            "InstallManagedAgents",
            "Reset",
            "StepSequence",
            "action/rename-session-select",
            "Reset"
        ],
        "a green scenario sends no baseline in its reset after"
    );
    assert_eq!(fake.bodies(INSTALL), [install]);
}

/// The install request of Codex, as the generator writes it.
fn codex_install() -> Value {
    json!({"type": INSTALL, "agents": [{"displayName": "Codex", "fullAgentId": "acp.registry.codex-acp"}], "timeoutMs": 300_000})
}

/// The failure of the one action of [`installing_suite`].
/// A script whose install of the registry agent passes and whose action `rename-session-select` fails.
fn failed_install_script() -> Script {
    Script {
        answers: BTreeMap::from([(INSTALL.to_owned(), Value::Null)]),
        failures: BTreeMap::from([failed_select()]),
        ..Script::default()
    }
}

fn failed_select() -> (String, Value) {
    (
        "action/rename-session-select".to_owned(),
        json!({"type": "java.lang.AssertionError", "message": "the registry agent is not launchable", "stack": []}),
    )
}

// A failed scenario can stop before it puts back an agent that it removed. So its reset after sends the managed-agent
// baseline again, after the reset in the IDE: the reset of the managed agents, then the install of the suite.
#[test]
fn a_failed_scenario_restores_the_managed_agent_baseline_in_its_reset_after() {
    let install = codex_install();
    let fake = Fake::new(failed_install_script());
    let ran = run(&fake, &[installing_suite(Some(&install))], None);
    let finished = ran.events("testFinished");
    assert_eq!(
        (finished[0]["status"].as_str(), finished[0]["message"].as_str()),
        (Some("FAILED"), Some("the registry agent is not launchable")),
        "a baseline that holds adds nothing to the failure of the scenario"
    );
    let order: Vec<String> = fake
        .requests()
        .into_iter()
        .map(|(_, kind)| kind)
        .filter(|kind| !kind.starts_with("GET "))
        .collect();
    assert_eq!(
        order,
        [
            "ResetManagedAgents",
            "InstallManagedAgents",
            "Reset",
            "StepSequence",
            "action/rename-session-select",
            "Reset",
            "ResetManagedAgents",
            "InstallManagedAgents"
        ]
    );
    assert_eq!(fake.bodies(INSTALL), [install.clone(), install]);
    let baselines = fake.bodies(&format!("{BRIDGE}ResetManagedAgents"));
    assert_eq!(baselines[0], baselines[1], "both baselines reset the same registry agents");
    assert!(fake.relaunches.lock().unwrap().is_empty());
}

// A baseline that does not hold after a failed scenario is a reset that does not hold. The isolation recycles the IDE,
// and the reset and the baseline run again on the new pid. The recycle names the scenario that broke the state.
#[test]
fn a_failed_baseline_after_a_failed_scenario_recycles_the_ide_through_the_isolation() {
    let install = codex_install();
    let fake = Fake::new(Script {
        managed_agent_resets: VecDeque::from([Value::Null, json!("a pending install did not stop")]),
        ..failed_install_script()
    });
    let ran = run(&fake, &[installing_suite(Some(&install))], None);
    assert_eq!(*fake.relaunches.lock().unwrap(), [Relaunch::Recycle]);
    assert_eq!(ran.events("testFinished")[0]["status"], "FAILED");
    let after: Vec<(u32, String)> = fake
        .requests()
        .into_iter()
        .skip_while(|(_, kind)| kind != "action/rename-session-select")
        .skip(1)
        .filter(|(_, kind)| !kind.starts_with("GET "))
        .collect();
    let on = |pid: u32, kind: &str| (pid, kind.to_owned());
    assert_eq!(
        after,
        [
            on(1, "Reset"),
            on(1, "ResetManagedAgents"),
            on(2, "Reset"),
            on(2, "ResetManagedAgents"),
            on(2, "InstallManagedAgents")
        ]
    );
    assert!(
        ran.events("output")
            .iter()
            .any(|record| record["text"].as_str().unwrap().starts_with(
                "The IDE was recycled 1 time(s): after 'renames': restoring the managed-agent baseline failed: Air \
             managed-agent baseline failed: a pending install did not stop"
            )),
        "{:#?}",
        ran.events("output")
    );
}

// An install that answers a text fails the suite as one reset failure that names the text. A fixture that starts with
// installed agents, in a document without an install request, fails the suite as a document failure.
#[test]
fn a_failed_install_and_a_missing_install_request_fail_the_suite() {
    let install = json!({"type": INSTALL, "agents": [], "timeoutMs": 300_000});
    let fake = Fake::new(Script {
        answers: BTreeMap::from([(INSTALL.to_owned(), json!("Codex: the IDE served no package"))]),
        ..Script::default()
    });
    let ran = run(&fake, &[installing_suite(Some(&install))], None);
    let failed = ran.events("containerFailed");
    assert_eq!(
        (failed[0]["type"].as_str(), failed[0]["message"].as_str()),
        (
            Some("lane_reset"),
            Some("Air managed-agent install failed: Codex: the IDE served no package")
        )
    );
    assert_eq!(ran.events("testStarted"), Vec::<&serde_json::Value>::new());
    let fake = Fake::new(Script::default());
    let ran = run(&fake, &[installing_suite(None)], None);
    let failed = ran.events("containerFailed");
    assert_eq!(failed[0]["type"], "lane_document");
    assert!(
        failed[0]["message"].as_str().unwrap().contains("states no managedAgentInstall"),
        "{}",
        failed[0]["message"]
    );
    assert!(fake.requests().is_empty(), "{:?}", fake.requests());
}
