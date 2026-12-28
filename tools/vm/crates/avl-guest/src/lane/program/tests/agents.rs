//! The cloud and local agents of a suite and the live host ids.

use pretty_assertions::assert_eq;

use super::*;

/// The lane document of the tests with the Cloud agents `keys`, each a copy of its first agent.
fn with_cloud_agents(keys: &[(&str, bool)]) -> LaneDocument {
    let mut document = lane_document();
    for (key, controlled) in keys {
        let mut cloud = document.agents[0].clone();
        cloud.key = (*key).to_owned();
        cloud.delivery = Delivery::Cloud;
        cloud.controlled = *controlled;
        document.agents.push(cloud);
    }
    document
}

/// The green story whose fixture uses the agents `agents`.
fn story_with_agents(agents: &[&str]) -> Suite {
    let (vocabulary, profile) = green_story();
    let mut suite = story(&vocabulary, &json!([profile]));
    suite.program.fixtures.get_mut("fixture").unwrap().agents = agents.iter().map(|key| (*key).to_owned()).collect();
    suite
}

// The prologue of a suite points the Agent Spawner at the Cloud agent of its fixture, so a dial of the IDE reaches the
// control server under that key, and the suite runs.
#[test]
fn a_suite_with_a_cloud_agent_attaches_the_spawner_to_its_key_and_runs() {
    let fake = green_fake();
    let suite = story_with_agents(&["air-ui-flow-acp", "remote-scenarios"]);
    let ran = run_set(
        &fake,
        &[suite],
        &Setup {
            document: with_cloud_agents(&[("remote-scenarios", true)]),
            ..Setup::default()
        },
    );
    assert_green_with_spawner(&ran, &fake, &[Some("remote-scenarios".to_owned())]);
}

/// Asserts that the suite of `ran` passed without a container failure, and that it attached the spawner to `attaches`.
fn assert_green_with_spawner(ran: &Ran, fake: &Fake, attaches: &[Option<String>]) {
    assert_eq!(ran.events("containerFailed"), Vec::<&Value>::new());
    assert_eq!(ran.events("testFinished")[0]["status"], "SUCCESSFUL");
    assert_eq!(*fake.services.spawner_attaches.lock().unwrap(), attaches);
}

// A fixture with only a local agent of the lane is no Cloud suite: it detaches the spawner, and runs.
#[test]
fn a_suite_with_a_local_agent_detaches_the_spawner_and_runs() {
    let fake = green_fake();
    let ran = run(&fake, &[story_with_agents(&["air-ui-flow-acp"])], None);
    assert_green_with_spawner(&ran, &fake, &[None]);
}

// The spawner steers one key, and only a controlled agent has a credential of the control server. So a suite with two
// Cloud agents, or with an uncontrolled one, fails at once as one `lane_document` container, and no request reaches
// the IDE.
#[test]
fn a_suite_with_two_cloud_agents_or_an_uncontrolled_one_is_refused_before_any_request() {
    for (agents, document, reason) in [
        (
            vec!["remote-a", "remote-b"],
            with_cloud_agents(&[("remote-a", true), ("remote-b", true)]),
            "the suite 'rename-session' uses the Cloud agents [\"remote-a\", \"remote-b\"], and the Agent Spawner of the lane steers one",
        ),
        (
            vec!["remote-a"],
            with_cloud_agents(&[("remote-a", false)]),
            "the suite 'rename-session' uses the Cloud agent 'remote-a', which is not controlled, so the Agent Spawner has no credential for it",
        ),
    ] {
        let fake = green_fake();
        let ran = run_set(
            &fake,
            &[story_with_agents(&agents)],
            &Setup {
                document,
                ..Setup::default()
            },
        );
        let failed = ran.events("containerFailed");
        assert_eq!(failed.len(), 1, "{failed:#?}");
        assert_eq!(failed[0]["type"], kind::DOCUMENT);
        assert_eq!(failed[0]["message"], reason);
        assert_eq!(ran.events("testStarted"), Vec::<&Value>::new());
        assert_eq!(fake.requests(), Vec::<(u32, String)>::new());
        assert_eq!(*fake.services.spawner_attaches.lock().unwrap(), Vec::<Option<String>>::new());
    }
}

/// An authored suite `live-launch` of the lane `lane` whose program refreshes the live wiring before its part and hands
/// the Junie leftovers to the reset after it, as the Junie scenario of the live suite does. Its prologue hands them over
/// once before the first scenario.
fn live_suite(lane: &str) -> Suite {
    let host = json!({"side": "host", "timeoutMs": 480_000, "restarts": 0, "answers": [], "mayAnswer": [], "takes": [],
        "mayTake": [], "params": {}});
    let actions = json!({"authored-step": authored_step("live-launch", "generation", &["open"]), "refresh-live-wiring": host,
        "adopt-leftover-junie-sessions": host});
    let profiles = json!([{"name": "the composer launches a live session", "key": "generation", "fixture": "authored",
        "flags": {}, "flagKeys": [], "requiredExecutables": ["claude"], "setups": [], "steps": [],
        "program": [{"action": "refresh-live-wiring"},
            {"action": "authored-step", "args": {"part": "open", "scenario": "generation", "suite": "live-launch",
                "timeoutMs": 180_000}, "uses": {"takes": [], "answers": []}},
            {"action": "adopt-leftover-junie-sessions"}]}]);
    let mut document = authored_document("live-launch", "live", "AirLiveLaunchUiTest", &actions, &profiles);
    document["lane"] = json!(lane);
    document["prologueHostIds"] = json!(["adopt-leftover-junie-sessions"]);
    suite_of(&document)
}

/// The fixture lane document as the lane `UI_LIVE`, whose live context declares the runtimes `claude` and `junie`.
fn live_document() -> LaneDocument {
    let mut document = lane_document();
    document.lane = LIVE_LANE.to_owned();
    document.live = Some(avl_wire::program::lane::LiveContext {
        login_input: "AIR_LIVE_CENTRAL_LOGIN".to_owned(),
        login_source: "air login export".to_owned(),
        proxy_hosts: Vec::new(),
        central_runtime: "central".to_owned(),
        central_port: 19516,
        central_agents: vec!["codex".to_owned()],
        runtimes: ["claude", "junie"]
            .map(|name| avl_wire::program::lane::LiveRuntime {
                name: name.to_owned(),
                environment: BTreeMap::new(),
            })
            .to_vec(),
        project_unpack_root: "/tmp/air-ui-live/project".to_owned(),
    });
    document
}

// Only a live run has the account that the live host ids read. So outside the live lane a suite whose program or
// prologue runs one fails at once as one `lane_document` container that names the word: no scenario starts, and no
// request reaches the IDE.
#[test]
fn a_suite_that_runs_a_live_host_id_outside_the_live_lane_is_refused_before_any_request() {
    let fake = Fake::new(Script::default());
    let ran = run(&fake, &[live_suite("UI")], None);
    let failed = ran.events("containerFailed");
    assert_eq!(failed.len(), 1, "{failed:#?}");
    assert_eq!(failed[0]["type"], kind::DOCUMENT);
    assert_eq!(
        failed[0]["message"],
        "the suite 'live-launch' runs the live host id 'refresh-live-wiring' outside the live lane"
    );
    assert_eq!(ran.events("testStarted"), Vec::<&Value>::new());
    assert_eq!(fake.requests(), Vec::<(u32, String)>::new());
}

// In the live lane the prologue hands each Junie session that an earlier run left to the reset, one
// `AdoptProviderSession` each, before the first reset. The program refreshes the live wiring before its part and hands
// the leftovers over again after it. A scenario may drive a CLI that the live context declares.
#[test]
fn the_live_host_ids_refresh_the_wiring_and_hand_the_junie_leftovers_to_the_reset() {
    let fake = Fake::new(Script::default());
    *fake.leftovers.lock().unwrap() = vec!["left-1".to_owned(), "left-2".to_owned()];
    let ran = run_set(
        &fake,
        &[live_suite("UI_LIVE")],
        &Setup {
            document: live_document(),
            ..Setup::default()
        },
    );

    assert_eq!(ran.events("containerFailed"), Vec::<&Value>::new());
    assert_eq!(ran.events("testFinished").len(), 1);
    let adopted: Vec<Value> = fake
        .script
        .lock()
        .unwrap()
        .requests
        .iter()
        .filter(|(_, request)| request["type"].as_str().is_some_and(|kind| kind.ends_with("AdoptProviderSession")))
        .map(|(_, request)| json!([request["agentId"], request["agentSessionId"]]))
        .collect();
    let left = [json!(["junie", "left-1"]), json!(["junie", "left-2"])];
    assert_eq!(adopted, [left.clone(), left].concat());
    assert_eq!(fake.live_refreshes.load(Ordering::SeqCst), 1);
    let kinds: Vec<String> = fake.requests().into_iter().map(|(_, kind)| kind).collect();
    let first_adopt = kinds.iter().position(|kind| kind.ends_with("AdoptProviderSession")).unwrap();
    let first_reset = kinds.iter().position(|kind| kind.ends_with("Reset")).unwrap();
    assert!(
        first_adopt < first_reset,
        "the prologue hands the leftovers over before the first reset: {kinds:?}"
    );
}
