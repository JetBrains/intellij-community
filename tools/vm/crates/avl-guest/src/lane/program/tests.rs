//! The program runner over a fake bridge and a fake supervisor: the bridge is a loopback HTTP server that answers each
//! request type from a script, and the lane IDE is a pid that each relaunch counts up.

use std::collections::{BTreeMap, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use avl_testkit::http::{FakeHttp, Response};
use avl_wire::program::parse_suite_program;
use expect_test::expect_file;
use pretty_assertions::assert_eq;
use serde_json::{Value, json};
use tempfile::TempDir;

use super::*;
use crate::lane::inputs::TraceInputs;
use crate::lane::stream::Counts;
use crate::lane::trace::tests::Recording;
use crate::lane::watchdog::{KillOutcome, Policy};

mod agents;
mod bare;
mod install;
mod parts;
mod recycle;
mod reruns;
mod scenarios;
mod variants;

/// The prefix of the hand-written requests of the bridge.
const BRIDGE: &str = "com.intellij.air.integration.bridge.";

/// The lane services as a host id steers them: the answered paths of the registry, and its armed fault.
#[derive(Default)]
pub(crate) struct FakeServices {
    pub paths: Mutex<Vec<String>>,
    pub fault: Mutex<(String, Option<u16>, Option<u64>)>,
    /// The base URL of the emulated JetBrains Cloud that `account-approve-sign-in` requires.
    pub cloud_base_url: Mutex<String>,
    /// The agent key of each attach of the Agent Spawner, in order.
    pub spawner_attaches: Mutex<Vec<Option<String>>>,
}

impl ServiceControl for FakeServices {
    fn registry_mark(&self) -> Result<usize, String> {
        Ok(self.paths.lock().unwrap().len())
    }

    fn registry_requests_since(&self, mark: usize, prefix: &str) -> Result<usize, String> {
        Ok(self.paths.lock().unwrap()[mark..]
            .iter()
            .filter(|path| path.starts_with(prefix))
            .count())
    }

    fn registry_log(&self) -> String {
        self.paths.lock().unwrap().join("\n")
    }

    fn registry_arm(&self, fault: &str, status: Option<u16>, hold_ms: Option<u64>) -> Result<(), String> {
        *self.fault.lock().unwrap() = (fault.to_owned(), status, hold_ms);
        Ok(())
    }

    fn registry_clear(&self) -> Result<(), String> {
        *self.fault.lock().unwrap() = ("none".to_owned(), None, None);
        Ok(())
    }

    fn registry_fault(&self) -> Result<String, String> {
        Ok(self.fault.lock().unwrap().0.clone())
    }

    fn feedback_clear(&self) -> Result<(), String> {
        Ok(())
    }

    fn cloud_clear(&self) -> Result<(), String> {
        Ok(())
    }

    fn cloud_attach_spawner(&self, agent_key: Option<&str>) -> Result<(), String> {
        self.spawner_attaches.lock().unwrap().push(agent_key.map(str::to_owned));
        Ok(())
    }

    fn cloud_base_url(&self) -> Result<String, String> {
        Ok(self.cloud_base_url.lock().unwrap().clone())
    }
}

/// What the fake IDE answers, and what it was asked, each request with the pid of the IDE that got it.
#[derive(Default)]
struct Script {
    /// The answers of the successive `Reset` requests; a reset past the list holds.
    resets: VecDeque<Value>,
    /// The answers of the successive `ResetManagedAgents` requests; a request past the list holds.
    managed_agent_resets: VecDeque<Value>,
    /// The failure of each request type that fails.
    failures: BTreeMap<String, Value>,
    /// The value of each request type that answers one; any other answers `{}`.
    answers: BTreeMap<String, Value>,
    /// How long each request type takes.
    delays: BTreeMap<String, Duration>,
    /// The successive answers of each GET route, its content type and its bytes. A route past its answers is 404.
    routes: BTreeMap<String, VecDeque<(String, Vec<u8>)>>,
    requests: Vec<(u32, Value)>,
}

/// The fake lane: the fake bridge, the pid of the IDE, its context directory, and the lane services.
struct Fake {
    _http: FakeHttp,
    client: avl_bridge::Client,
    script: Arc<Mutex<Script>>,
    pid: Arc<AtomicU32>,
    relaunches: Mutex<Vec<Relaunch>>,
    context: TempDir,
    services: FakeServices,
    /// Set by the kill of the watchdog. A request that answers after it fails, as a request to a dead IDE does.
    killed: Arc<AtomicBool>,
    /// A relaunch keeps the pid, as a launch that left the old IDE on the bridge port would.
    relaunch_keeps_pid: AtomicBool,
    /// The part of a relaunch that a refusal ends, as an IDE that does not get ready ends its readiness part.
    refused_part: Mutex<Option<RelaunchPart>>,
    /// The launches and the ends of a bare IDE, in order.
    bare: Mutex<Vec<&'static str>>,
    /// A bare launch fails, as an IDE that never gets ready does.
    bare_launch_fails: AtomicBool,
    /// The switches to the IDE of a variant and the ends of a variant, in order: `launch <variant>` and `end`.
    variants: Mutex<Vec<String>>,
    /// A switch to the IDE of a variant fails, as an IDE that never gets ready does.
    variant_launch_fails: AtomicBool,
    /// The deadline of each reload of Air, in order.
    air_reloads: Mutex<Vec<Duration>>,
    /// A reload of Air fails, as one that the resident plugin refuses does.
    air_reload_fails: AtomicBool,
    /// The Junie sessions that the live run finds, and the count of the refreshes of the live wiring.
    leftovers: Mutex<Vec<String>>,
    live_refreshes: AtomicU32,
}

impl Fake {
    fn new(script: Script) -> Self {
        let script = Arc::new(Mutex::new(script));
        let pid = Arc::new(AtomicU32::new(1));
        let killed = Arc::new(AtomicBool::new(false));
        let http = {
            let (script, pid, killed) = (Arc::clone(&script), Arc::clone(&pid), Arc::clone(&killed));
            FakeHttp::start(move |request| {
                if request.method == "GET" {
                    let mut script = script.lock().unwrap();
                    script
                        .requests
                        .push((pid.load(Ordering::SeqCst), json!({ "type": format!("GET {}", request.path) })));
                    return match script.routes.get_mut(&request.path).and_then(VecDeque::pop_front) {
                        Some((content_type, body)) => Response::ok(&content_type, body),
                        None => Response::error(404, "no such attachment"),
                    };
                }
                let body: Value = serde_json::from_slice(&request.body).unwrap();
                let kind = body["type"].as_str().unwrap_or_default().to_owned();
                let delay = {
                    let mut script = script.lock().unwrap();
                    script.requests.push((pid.load(Ordering::SeqCst), body.clone()));
                    script.delays.get(&kind).copied()
                };
                if let Some(delay) = delay {
                    std::thread::sleep(delay);
                }
                if killed.load(Ordering::SeqCst) {
                    return Response::error(503, "the IDE was killed");
                }
                let answer = answer(&mut script.lock().unwrap(), &kind, &body);
                Response::json(200, answer.to_string())
            })
        };
        let client = avl_bridge::Client::new(http.url(), "token").unwrap();
        Self {
            _http: http,
            client,
            script,
            pid,
            relaunches: Mutex::new(Vec::new()),
            context: TempDir::new().unwrap(),
            services: FakeServices::default(),
            killed,
            relaunch_keeps_pid: AtomicBool::new(false),
            refused_part: Mutex::new(None),
            bare: Mutex::new(Vec::new()),
            bare_launch_fails: AtomicBool::new(false),
            variants: Mutex::new(Vec::new()),
            variant_launch_fails: AtomicBool::new(false),
            air_reloads: Mutex::new(Vec::new()),
            air_reload_fails: AtomicBool::new(false),
            leftovers: Mutex::new(Vec::new()),
            live_refreshes: AtomicU32::new(0),
        }
    }

    /// The types of the requests, in order, with the pid of the IDE that got each one.
    fn requests(&self) -> Vec<(u32, String)> {
        let script = self.script.lock().unwrap();
        script
            .requests
            .iter()
            .map(|(pid, body)| {
                (
                    *pid,
                    body["type"].as_str().unwrap_or_default().trim_start_matches(BRIDGE).to_owned(),
                )
            })
            .collect()
    }

    /// The bodies of the requests of the type `kind`.
    fn bodies(&self, kind: &str) -> Vec<Value> {
        let script = self.script.lock().unwrap();
        script
            .requests
            .iter()
            .filter(|(_, body)| body["type"] == kind)
            .map(|(_, body)| body.clone())
            .collect()
    }
}

/// The answer `{value, failure}` of one request.
fn answer(script: &mut Script, kind: &str, body: &Value) -> Value {
    if let Some(failure) = script.failures.get(kind) {
        return json!({ "value": null, "failure": failure });
    }
    let value = match kind.trim_start_matches(BRIDGE) {
        "Reset" => script.resets.pop_front().unwrap_or(Value::Null),
        "ResetManagedAgents" => script.managed_agent_resets.pop_front().unwrap_or(Value::Null),
        "StepSequence" => {
            let mut stopped = false;
            let outcomes: Vec<Value> = body["steps"]
                .as_array()
                .unwrap()
                .iter()
                .map(|step| {
                    if stopped {
                        return json!({ "ran": false });
                    }
                    let kind = step["type"].as_str().unwrap();
                    if let Some(failure) = script.failures.get(kind) {
                        stopped = true;
                        return json!({ "failure": failure, "durationMs": 3, "ran": true });
                    }
                    let value = match kind.trim_start_matches(BRIDGE) {
                        "SeedSessionPresets" => json!({ "presetIds": step["presets"].as_array().unwrap().iter().map(|preset| preset["id"].clone()).collect::<Vec<_>>() }),
                        "SessionTabs" => json!([{ "tabKey": "terminal-1", "interactionSurfaceId": "terminal", "pending": false }, { "tabKey": "native-1", "interactionSurfaceId": "native", "pending": false }]),
                        _ => Value::Null,
                    };
                    json!({ "value": value, "durationMs": 5, "ran": true })
                })
                .collect();
            Value::Array(outcomes)
        }
        _ => script.answers.get(kind).cloned().unwrap_or_else(|| json!({})),
    };
    json!({ "value": value })
}

impl Probes for Fake {
    fn intrusion(&self) -> Option<String> {
        None
    }

    fn dismiss_intrusion(&self) -> Option<String> {
        None
    }

    fn diagnostic_dump(&self) -> Result<String, String> {
        Ok("\"AWT-EventQueue-0\" RUNNABLE\n\tat Air.wait(Air.kt:1)".to_owned())
    }

    fn kill(&self) -> Result<KillOutcome, String> {
        self.killed.store(true, Ordering::SeqCst);
        Ok(KillOutcome::Killed)
    }

    fn log_dir(&self) -> Option<PathBuf> {
        None
    }
}

impl Lane for Fake {
    fn call(&self, request: &Value, within: Duration) -> Result<Value, avl_bridge::Error> {
        self.client
            .post_json("/api/air/ui-test", &request.to_string(), Instant::now() + within)
    }

    /// Runs the parts of a restart in the order of the owner: the launch counts the pid up, a refused part ends the
    /// relaunch, and a failure of `while_down` fails its part and is the failure of the relaunch after its last part.
    fn relaunch(
        &self,
        cause: Relaunch,
        while_down: &mut dyn FnMut(&Path) -> Result<(), String>,
        parts: &mut dyn RelaunchParts,
    ) -> Result<(), String> {
        self.relaunches.lock().unwrap().push(cause);
        let refused_part = *self.refused_part.lock().unwrap();
        let mut down = Ok(());
        for part in [
            RelaunchPart::Quit,
            RelaunchPart::Down,
            RelaunchPart::Launch,
            RelaunchPart::Ready,
            RelaunchPart::Ping,
        ] {
            parts.begin(part);
            if part == RelaunchPart::Quit {
                for inner in [RelaunchPart::QuitRequest, RelaunchPart::QuitExit] {
                    parts.begin(inner);
                    parts.end(inner, None);
                }
            }
            match part {
                RelaunchPart::Down => down = while_down(self.context.path()),
                RelaunchPart::Launch if !self.relaunch_keeps_pid.load(Ordering::SeqCst) => {
                    self.pid.fetch_add(1, Ordering::SeqCst);
                }
                _ => {}
            }
            let refuse = |code: &'static str, message: &str| {
                <crate::reply::AgentRefusal as crate::reply::AgentRefusalExt>::refused(code, message.to_owned())
            };
            if refused_part == Some(part) {
                let refusal = refuse(crate::lane::readiness::NOT_READY_CODE, "the IDE did not get ready");
                parts.end(part, Some(&refusal));
                return Err(format!("{}: {}", refusal.code, refusal.message));
            }
            let down_failure = match (part, &down) {
                (RelaunchPart::Down, Err(error)) => Some(refuse(crate::lane::ide::CODE, error)),
                _ => None,
            };
            parts.end(part, down_failure.as_ref());
        }
        down
    }

    fn services(&self) -> &dyn ServiceControl {
        &self.services
    }

    fn cloud_url(&self) -> Option<String> {
        Some("http://127.0.0.1:32000".to_owned())
    }

    fn context_dir(&self) -> Option<PathBuf> {
        Some(self.context.path().to_path_buf())
    }

    fn recorder_bridge(&self) -> Option<protocol::Bridge> {
        Some(protocol::Bridge {
            port: 31_347,
            token: "golden-transcript-token".to_owned(),
        })
    }

    fn ide_process(&self) -> Result<IdeProcess, String> {
        let pid = self.pid.load(Ordering::SeqCst);
        Ok(IdeProcess {
            launched: Some(i32::try_from(pid).unwrap()),
            bridge: i64::from(pid),
        })
    }

    fn launch_bare(&self, key: &str) -> Result<(), String> {
        assert_eq!(key, "air-startup-class-loading");
        self.bare.lock().unwrap().push("launch");
        if self.bare_launch_fails.load(Ordering::SeqCst) {
            return Err("lane_ide_not_ready: the IDE of 'air-startup-class-loading' did not get ready".to_owned());
        }
        self.pid.fetch_add(1, Ordering::SeqCst);
        Ok(())
    }

    fn end_bare(&self) -> Result<(), String> {
        self.bare.lock().unwrap().push("end");
        Ok(())
    }

    fn launch_variant(&self, variant: &str) -> Result<(), String> {
        self.variants.lock().unwrap().push(format!("launch {variant}"));
        if self.variant_launch_fails.load(Ordering::SeqCst) {
            return Err(format!(
                "lane_ide_not_ready: the IDE of 'air-ui-lane-{}' did not get ready",
                variant.to_lowercase()
            ));
        }
        self.pid.fetch_add(1, Ordering::SeqCst);
        Ok(())
    }

    fn end_variant(&self) -> Result<(), String> {
        self.variants.lock().unwrap().push("end".to_owned());
        Ok(())
    }

    fn trace_get(&self, route: &str, accept: &str, within: Duration) -> Result<Vec<u8>, avl_bridge::Error> {
        self.client.get(route, accept, Instant::now() + within)
    }

    fn reload_air(&self, within: Duration) -> Result<(), String> {
        self.air_reloads.lock().unwrap().push(within);
        if self.air_reload_fails.load(Ordering::SeqCst) {
            return Err("the resident plugin refused the reload of Air: a reload runs".to_owned());
        }
        Ok(())
    }

    fn refresh_live_wiring(&self) -> Result<(), String> {
        self.live_refreshes.fetch_add(1, Ordering::SeqCst);
        Ok(())
    }

    fn leftover_junie_sessions(&self) -> Result<Vec<String>, String> {
        Ok(self.leftovers.lock().unwrap().clone())
    }
}

/// The spec of an IDE id with these values.
fn ide(answers: &[&str], may_answer: &[&str], takes: &[&str]) -> Value {
    json!({"side": "ide", "timeoutMs": 180_000, "restarts": 0, "answers": answers, "mayAnswer": may_answer, "takes": takes,
        "mayTake": [], "params": {"surface": {"type": "enum", "values": ["GLOBAL_PROMPT"], "optional": true}}})
}

/// A story suite document of `profiles` over `vocabulary`, whose fixture `fixture` carries its bridge requests.
fn story(vocabulary: &Value, profiles: &Value) -> Suite {
    suite_of(&story_document(vocabulary, profiles))
}

/// A story suite with one scenario for each of `names`, whose one instruction is the action `rename-session-select`.
fn select_story(names: &[&str]) -> Suite {
    let vocabulary = json!({"runnerAnswers": [], "actions": {"rename-session-select": ide(&[], &[], &[])}, "assertions": {}});
    let instructions = json!([{"action": "rename-session-select"}]);
    let profiles: Vec<Value> = names.iter().map(|name| scenario(name, &instructions)).collect();
    story(&vocabulary, &Value::Array(profiles))
}

/// A story suite with the one scenario `renames`, whose one instruction is the assertion `rename-session-title`.
fn title_story() -> Suite {
    let vocabulary = json!({"runnerAnswers": [], "actions": {}, "assertions": {"rename-session-title": ide(&[], &[], &[])}});
    let instructions = json!([{"assertion": "rename-session-title", "expectation": "The title shows."}]);
    story(&vocabulary, &json!([scenario("renames", &instructions)]))
}

/// The document of [`story`].
fn story_document(vocabulary: &Value, profiles: &Value) -> Value {
    json!({
        "schemaVersion": 2, "suite": "rename-session", "lane": "UI", "testClassName": "AirRenameSessionGeneratedFlowUiTest",
        "labels": [
            {"name": "testClass", "value": "com.intellij.air.integration.flow.generated.ui.AirRenameSessionGeneratedFlowUiTest"},
            {"name": "testMethod", "value": "generatedFlowScenarios"},
            {"name": "Subsystem", "value": "AI"},
        ],
        "restartsIde": false, "modules": [], "implementationFlows": [],
        "vocabulary": vocabulary,
        "reset": {"flagKeys": ["air.inline.empty.state.prompt"], "laneFlags": {},
            "agentLoginAcpAgentIds": ["acp.air-scenario-rename"]},
        "agents": {},
        "fixtures": {"fixture": {"managedAgentStartsInstalled": false, "bridge": {
            "setScenarioFixture": {"type": format!("{BRIDGE}SetScenarioFixture"), "facts": {"preset": {"id": "preset-1"}}},
            "seedSessionPresets": {"type": format!("{BRIDGE}SeedSessionPresets"), "presets": [{"id": "preset-1"}],
                "refreshAvailability": true, "timeoutMs": 30_000},
        }}},
        "profiles": profiles,
    })
}

/// The suite of `document`, which must fit its vocabulary.
fn suite_of(document: &Value) -> Suite {
    suite_of_bytes(document.to_string().into_bytes())
}

/// The suite of the document `bytes`, which must fit its vocabulary.
fn suite_of_bytes(bytes: Vec<u8>) -> Suite {
    let program = parse_suite_program(&bytes).unwrap();
    assert_eq!(program.refusals(), Vec::<String>::new());
    suites_of(vec![(program, bytes)]).unwrap().remove(0)
}

/// The vocabulary entry of the IDE part `authored-step` of the suite `suite`: the parts `parts` of the scenario
/// `scenario`, each with a deadline of 180 s.
fn authored_step(suite: &str, scenario: &str, parts: &[&str]) -> Value {
    json!({"side": "ide", "timeoutMs": 180_000, "restarts": 0, "answers": [], "mayAnswer": [], "takes": [], "mayTake": [],
        "params": {"part": {"type": "enum", "values": parts, "optional": false},
            "scenario": {"type": "enum", "values": [scenario], "optional": false},
            "suite": {"type": "enum", "values": [suite], "optional": false},
            "timeoutMs": {"type": "int", "optional": false}}})
}

/// The authored suite document `suite` of the lane `UI`. Its test class is `class` in the package `package` of the
/// integration tests, its vocabulary has `actions`, its one fixture `authored` is empty, and its profiles are
/// `profiles`.
fn authored_document(suite: &str, package: &str, class: &str, actions: &Value, profiles: &Value) -> Value {
    json!({
        "schemaVersion": 2, "suite": suite, "lane": "UI", "testClassName": class, "authored": true,
        "labels": [{"name": "testClass", "value": format!("com.intellij.air.integration.{package}.{class}")}],
        "restartsIde": false, "modules": [], "implementationFlows": [],
        "vocabulary": {"runnerAnswers": [], "actions": actions, "assertions": {}},
        "reset": {"flagKeys": [], "laneFlags": {}, "agentLoginAcpAgentIds": []},
        "fixtures": {"authored": {}},
        "profiles": profiles,
    })
}

/// One story scenario `name` whose one step runs `instructions`.
fn scenario(name: &str, instructions: &Value) -> Value {
    json!({"name": name, "fixture": "fixture", "flow": "flow-rename-session", "flags": {"air.inline.empty.state.prompt": "true"},
        "followsLastUsedPreset": false, "requiresPromptProbe": false, "setups": [],
        "steps": [{"flow": "flow-rename-session", "step": "rename", "operations": [{"operation": "rename", "instructions": instructions}]}]})
}

/// The routes of a fake IDE that queued the trace attachments of `list`: the list, and the bytes of each attachment of
/// `files` by its id.
fn attachment_routes<const N: usize>(list: &Value, files: [(&str, (String, Vec<u8>)); N]) -> BTreeMap<String, VecDeque<(String, Vec<u8>)>> {
    let listed = (
        ATTACHMENTS_ROUTE.to_owned(),
        VecDeque::from([("application/json".to_owned(), list.to_string().into_bytes())]),
    );
    std::iter::once(listed)
        .chain(
            files
                .into_iter()
                .map(|(id, file)| (format!("{ATTACHMENTS_ROUTE}/{id}"), VecDeque::from([file]))),
        )
        .collect()
}

/// What one run of the runner wrote: the records of the stream, the lines of the trace, and the iteration directory.
struct Ran {
    records: Vec<Value>,
    trace: Vec<String>,
    /// The counts of the summary of the run.
    counts: Counts,
    _iteration: TempDir,
}

impl Ran {
    fn events(&self, event: &str) -> Vec<&Value> {
        self.records.iter().filter(|record| record["event"] == event).collect()
    }

    /// The status of each finished case, in the order of the stream.
    fn statuses(&self) -> Vec<&Value> {
        self.events("testFinished").iter().map(|finished| &finished["status"]).collect()
    }

    /// The display name and the status of each finished case, in the order of the stream.
    fn finished_statuses(&self) -> Vec<(String, String)> {
        self.events("testFinished")
            .iter()
            .map(|record| {
                (
                    record["displayName"].as_str().unwrap().to_owned(),
                    record["status"].as_str().unwrap().to_owned(),
                )
            })
            .collect()
    }

    /// The attach commands of the trace: the name of each, the extension of its file, and its line.
    fn attachments(&self) -> impl Iterator<Item = (String, String, &str)> {
        self.trace.iter().filter(|line| line.starts_with(r#"{"op":"attach""#)).map(|line| {
            let command: Value = serde_json::from_str(line).unwrap();
            let extension = command["file"].as_str().unwrap().rsplit('.').next().unwrap().to_owned();
            (command["name"].as_str().unwrap().to_owned(), extension, line.as_str())
        })
    }

    /// Asserts that the trace closes the run with the status `aborted`.
    fn assert_done_aborted(&self) {
        let done = self.trace.iter().find(|line| line.starts_with(r#"{"op":"done""#)).unwrap();
        assert!(done.starts_with(r#"{"op":"done","status":"aborted""#), "{done}");
    }

    /// The step and the subject of each `timing` record, in stream order. Each record also states its time.
    fn timings(&self) -> Vec<(String, String)> {
        self.events("timing")
            .iter()
            .map(|record| {
                assert!(record["durationMs"].is_i64() && record["timestamp"].is_string(), "{record}");
                (
                    record["step"].as_str().unwrap().to_owned(),
                    record["subject"].as_str().unwrap_or_default().to_owned(),
                )
            })
            .collect()
    }
}

fn lane_document() -> LaneDocument {
    let bytes = fs::read(avl_testkit::crate_path!("testdata/lane-context/ui.json")).unwrap();
    avl_wire::program::lane::parse_lane_document(&bytes).unwrap()
}

/// Runs `suites` against `fake`, with the watchdog thread when `watch` has a slow-step budget for the test.
fn run(fake: &Fake, suites: &[Suite], slow_step: Option<Duration>) -> Ran {
    run_with(fake, suites, slow_step, INSTRUCTION_MARGIN, Duration::from_mins(30))
}

/// [`run`] with the transport margin `margin` and the active execution timeout `active` of the watchdog.
fn run_with(fake: &Fake, suites: &[Suite], slow_step: Option<Duration>, margin: Duration, active: Duration) -> Ran {
    run_set(
        fake,
        suites,
        &Setup {
            slow_step,
            margin,
            active,
            ..Setup::default()
        },
    )
}

/// What a test run sets beside its suites: the slow-step budget, the transport margin and the active execution timeout
/// of the watchdog, the recorder, the lane document and the recorded sessions.
struct Setup {
    slow_step: Option<Duration>,
    margin: Duration,
    active: Duration,
    /// The budget of the whole run, from the start of the run.
    run_budget: Option<Duration>,
    recording: Recording,
    document: LaneDocument,
    session_logs: Vec<StagedLog>,
    /// The rerun of a `lane-run`, or `None` for the lane daemon.
    rerun: Option<Rerun>,
    /// The baseline of the early stop of the passes, or `None` when every pass runs.
    baseline: Option<crate::lane::early_stop::Baseline>,
}

impl Default for Setup {
    fn default() -> Self {
        Self {
            slow_step: None,
            margin: INSTRUCTION_MARGIN,
            active: Duration::from_mins(30),
            run_budget: None,
            recording: Recording::default(),
            document: lane_document(),
            session_logs: Vec::new(),
            rerun: None,
            baseline: None,
        }
    }
}

/// Runs `suites` against `fake` as `setup` says.
fn run_set(fake: &Fake, suites: &[Suite], setup: &Setup) -> Ran {
    let Setup {
        slow_step,
        margin,
        active,
        run_budget,
        recording,
        document,
        session_logs,
        rerun,
        baseline,
    } = setup;
    let (slow_step, margin, active) = (*slow_step, *margin, *active);
    let iteration = TempDir::new().unwrap();
    let trace = Trace::open(
        Box::new(recording.clone()),
        Trace::hello(iteration.path(), "iter-golden", &TraceInputs::default(), fake.recorder_bridge()),
    );
    let mut out = Vec::new();
    let counts = {
        let stream = Stream::new(&mut out);
        let policy = Policy {
            active_execution: active,
            progress_gap: Duration::from_mins(5),
            run_end: run_budget.map(|budget| Instant::now() + budget),
        };
        let watch = match slow_step {
            Some(budget) => Watch::new(policy).with_slow_step(budget),
            None => Watch::new(policy),
        };
        std::thread::scope(|scope| {
            if slow_step.is_some() {
                scope.spawn(|| crate::lane::watchdog::watch(&watch, &stream, fake, iteration.path()));
            }
            Runner::new(fake, &stream, &watch, document, iteration.path(), trace)
                .with_instruction_margin(margin)
                .with_session_logs(session_logs.clone())
                .with_rerun(rerun.clone())
                .with_early_stop(baseline.clone().map(EarlyStop::new))
                .run(suites);
            watch.completed(&stream);
        });
        stream.counts()
    };
    let records = String::from_utf8(out)
        .unwrap()
        .lines()
        .map(|line| serde_json::from_str(line).unwrap())
        .collect();
    let trace = recording.lines.lock().unwrap().clone();
    for line in &trace {
        // The recorder reads one command per line.
        assert!(!line.contains('\n'), "a command spans lines: {line}");
        protocol::decode_command(line.as_bytes()).unwrap_or_else(|error| panic!("the recorder refuses {line}: {error}"));
    }
    Ran {
        records,
        trace,
        counts,
        _iteration: iteration,
    }
}

/// The vocabulary and the one scenario of the green story suite.
fn green_story() -> (Value, Value) {
    let vocabulary = json!({"runnerAnswers": ["jetBrainsCloudUrl", "terminalBaseline"],
        "actions": {"rename-session-select": ide(&["session"], &[], &["terminalBaseline"])},
        "assertions": {"rename-session-title": ide(&[], &[], &["session", "jetBrainsCloudUrl"])}});
    let instructions = json!([
        {"action": "rename-session-select", "args": {"surface": "GLOBAL_PROMPT"}},
        {"assertion": "rename-session-title", "expectation": "The session is listed under the new title."},
    ]);
    (vocabulary, scenario("rename-closed-project-session", &instructions))
}

fn green_fake() -> Fake {
    green_fake_with(Script::default())
}

/// The fake of [`green_fake`], with the rest of `script`.
fn green_fake_with(script: Script) -> Fake {
    Fake::new(Script {
        answers: BTreeMap::from([("action/rename-session-select".to_owned(), json!({"session": {"id": "s-1"}}))]),
        ..script
    })
}

impl Ran {
    /// The text of each `output` record that starts with `lane-run`.
    fn rerun_notes(&self) -> Vec<String> {
        self.events("output")
            .iter()
            .filter_map(|record| record["text"].as_str())
            .filter(|text| text.starts_with("lane-run"))
            .map(str::to_owned)
            .collect()
    }
}
