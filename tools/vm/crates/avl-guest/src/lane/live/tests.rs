//! The live run of one iteration over fake CLIs: a temporary guest account, a fake Air CLI that wires it as
//! `air agents add` does, and fake agent runtimes. No real agent and no real account takes part, and the sweep of the agent
//! processes is a fake, because the real one ends every process of the account with the name of an agent.

use std::collections::BTreeMap;
use std::fs;
use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use avl_wire::daemon::RUN_SECRETS_VARIABLE;
use avl_wire::ide::IdePrepared;
use avl_wire::program::lane::{LIVE_LANE, LiveContext, LiveRuntime, parse_lane_document};
use pretty_assertions::assert_eq;
use serde_json::Value;

use super::central::AgentProcesses;
use super::*;
use crate::lane::context::remote::Machine;
use crate::lane::context::remote::testing::{Scripted, access};
use crate::lane::context::{
    ACP_JSON, BRIDGE_DIR, CLOUD_IDENTITY, CODEX_CONFIG, CONTROL_FILE, INPUT_CODE, LANE_SERVICES_FILE, LaneContext, Project,
};
use crate::lane::identity::LaneIdentity;
use crate::lane::services::codex;
use crate::lane::services::testing::fixture_agent;

/// The one token of the fake login. No note may name it.
const LOGIN_TOKEN: &str = "smoke0-s3ss10n-token-0123456789";

/// The token of the wiring that the fake `air agents add` writes. No note may name it.
const WIRING_TOKEN: &str = "w1ringtokenw1ringtokenw1ringtoken";

/// An Air CLI that records `<arguments> HOME=<home>` for each call and wires the account as `air agents add` does: the
/// Claude settings and the Codex configuration name the local proxy and carry a token. `status` reports the proxy on
/// the pinned port. With the file `fail-import` it rejects the login as a real CLI can: it echoes the input to its
/// standard error and exits 4.
const FAKE_CENTRAL: &str = r#"#!/bin/sh
input=$(cat)
echo "$* HOME=$HOME" >> '{dir}/central-calls.log'
echo "$HTTPS_PROXY" >> '{dir}/central-proxies.log'
case "$*" in
  "login import") if [ -f '{dir}/fail-import' ]; then
      printf 'rejected %s\n' "$(printf '%s' "$input" | tr '\n' ' ')" >&2; exit 4
    fi
    mkdir -p "$HOME/.jetbrains-central" ;;
  "agents add claude-code") mkdir -p "$HOME/.claude"
    printf '{"env": {"ANTHROPIC_BASE_URL": "http://127.0.0.1:19516/wire/claude", "ANTHROPIC_AUTH_TOKEN": "{token}"}}' > "$HOME/.claude/settings.json" ;;
  "agents add codex") mkdir -p "$HOME/.codex"
    printf 'model_provider = "central"\n\n[model_providers.central]\nbase_url = "http://127.0.0.1:19516/wire/codex"\nexperimental_bearer_token = "{token}"\n' > "$HOME/.codex/config.toml" ;;
  "agents add junie") mkdir -p "$HOME/.junie" ;;
  "status --json") printf '{"proxy": {"state": "running", "port": 19516}}\n' ;;
esac
exit 0
"#;

/// A temporary directory whose ancestors hold no agent instructions or configuration, so that a live project below it
/// is isolated. It sits in `/tmp`, because the temporary directory of the environment can sit below a home.
pub(crate) fn isolated_tempdir() -> tempfile::TempDir {
    tempfile::Builder::new().prefix("avl-live-").tempdir_in("/tmp").unwrap()
}

/// What the fake sweep was asked to end. It ends nothing.
struct Sweeps(Arc<Mutex<Vec<String>>>);

impl AgentProcesses for Sweeps {
    fn stop(&mut self, names: &[&str], _timeout: Duration) -> Vec<String> {
        self.0.lock().unwrap().push(names.join("|"));
        Vec::new()
    }
}

/// The live context of the lane document of `ui-live`, with the unpack root of the project under `root`.
fn context(root: &Path) -> LiveContext {
    LiveContext {
        login_input: "AIR_LIVE_CENTRAL_LOGIN".to_owned(),
        login_source: "air login export".to_owned(),
        central_runtime: "central".to_owned(),
        central_port: 19516,
        central_agents: ["codex", "claude-code", "junie"].map(str::to_owned).to_vec(),
        runtimes: vec![
            LiveRuntime {
                name: "claude".to_owned(),
                environment: BTreeMap::from([("DISABLE_AUTOUPDATER".to_owned(), "1".to_owned())]),
            },
            LiveRuntime {
                name: "junie".to_owned(),
                environment: BTreeMap::new(),
            },
        ],
        proxy_hosts: vec!["api.example.com".to_owned()],
        project_unpack_root: root.join("air-ui-live/project").display().to_string(),
    }
}

struct Fixture {
    directory: tempfile::TempDir,
    root: PathBuf,
    account: PathBuf,
    secrets: PathBuf,
    node: PathBuf,
    declared: Vec<CliRuntime>,
}

impl Fixture {
    fn new() -> Self {
        let directory = isolated_tempdir();
        let root = std::path::absolute(directory.path()).unwrap();
        let (account, secrets) = (root.join("account"), root.join("secrets"));
        fs::create_dir_all(&account).unwrap();
        fs::create_dir_all(&secrets).unwrap();
        let executable = |path: &Path, text: &str| {
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(path, text).unwrap();
            fs::set_permissions(path, fs::Permissions::from_mode(0o755)).unwrap();
        };
        let central = root.join("runtimes/central/central");
        executable(
            &central,
            &FAKE_CENTRAL
                .replace("{dir}", &root.display().to_string())
                .replace("{token}", WIRING_TOKEN),
        );
        let node = root.join("node/bin/node");
        for name in ["node", "npm", "npx"] {
            executable(&root.join("node/bin").join(name), "#!/bin/sh\n");
        }
        let runtime = |name: &str, version: Option<&str>| {
            let command = root.join(format!("runtimes/{name}/{name}"));
            if name != "central" {
                executable(&command, "#!/bin/sh\n");
            }
            CliRuntime {
                name: name.to_owned(),
                command: vec![command.display().to_string()],
                package: root.join(format!("runtimes/{name}")),
                entry: name.to_owned(),
                identity: format!("{name}-1"),
                version: version.map(str::to_owned),
                home_config: None,
            }
        };
        let declared = vec![
            runtime("codex", None),
            runtime("pi", None),
            runtime("central", Some("3.4.0")),
            runtime("claude", Some("2.1.288")),
            runtime("junie", Some("3596.1")),
        ];
        Self {
            directory,
            root,
            account,
            secrets,
            node,
            declared,
        }
    }

    fn variable(&self, name: &str) -> Option<String> {
        match name {
            RUN_SECRETS_VARIABLE => Some(self.secrets.display().to_string()),
            "HOME" => Some(self.account.display().to_string()),
            "NODE_BIN" => Some(self.node.display().to_string()),
            _ => None,
        }
    }

    fn start(&self, declared: &[CliRuntime]) -> Result<LiveRun, AgentRefusal> {
        LiveRun::start(&context(&self.root), declared, &|name| self.variable(name), true)
    }

    /// Starts the live run of the declared runtimes with a fake sweep. Answers the run and what the sweep was asked to
    /// end.
    fn start_swept(&self) -> (LiveRun, Arc<Mutex<Vec<String>>>) {
        let sweeps = Arc::new(Mutex::new(Vec::new()));
        let live = self
            .start(&self.declared)
            .unwrap()
            .with_agent_processes(Box::new(Sweeps(Arc::clone(&sweeps))));
        (live, sweeps)
    }

    /// Writes the login of the Central account into its input file, and answers the path of the file.
    fn write_login(&self) -> PathBuf {
        let login = self.secrets.join("AIR_LIVE_CENTRAL_LOGIN");
        fs::write(&login, format!("{{\n  \"session\": \"{LOGIN_TOKEN}\"\n}}\n")).unwrap();
        login
    }

    fn prepared(&self) -> IdePrepared {
        let context = self.root.join("ide/air-ui-live-1");
        let child = |name: &str| context.join(name).display().to_string();
        let project = PathBuf::from(context_project(&self.root));
        fs::create_dir_all(&project).unwrap();
        IdePrepared {
            context_dir: context.display().to_string(),
            config_dir: child("config"),
            system_dir: child("system"),
            plugins_dir: child("plugins"),
            project_dir: Some(project.display().to_string()),
            home_dir: child("home"),
            bin_dir: child("bin"),
        }
    }

    fn calls(&self) -> Vec<String> {
        fs::read_to_string(self.root.join("central-calls.log")).map_or_default(|text| {
            text.lines()
                .map(|line| line.split(" HOME=").next().unwrap_or_default().to_owned())
                .collect()
        })
    }
}

fn context_project(root: &Path) -> String {
    root.join("air-ui-live/project/plain-project").display().to_string()
}

// A host and a `lane-run` have no marker of the controller, so the live lane names the command that runs it in a guest.
#[test]
fn a_live_lane_outside_a_live_run_is_refused_by_name() {
    let fixture = Fixture::new();
    let refusal = LiveRun::start(
        &context(&fixture.root),
        &fixture.declared,
        &|name| (name == "HOME").then(|| fixture.account.display().to_string()),
        true,
    )
    .unwrap_err();

    assert_eq!(refusal.code, LIVE_INPUT_CODE);
    assert!(
        refusal.message.contains("runs only in the lane daemon of a Linux guest"),
        "{}",
        refusal.message
    );
    assert!(
        refusal
            .message
            .contains("`air login export | vm.cmd run --lane ui-live --test-env AIR_LIVE_CENTRAL_LOGIN=@-`"),
        "{}",
        refusal.message
    );
}

// A descriptor of another lane has none of the live runtimes. The refusal names the descriptor of the live lane, which
// has them, and the command that builds it.
#[test]
fn a_descriptor_without_the_live_runtimes_is_refused_naming_the_live_descriptor() {
    let fixture = Fixture::new();

    let refusal = fixture.start(&fixture.declared[..2]).unwrap_err();

    assert_eq!(refusal.code, LIVE_INPUT_CODE);
    assert_eq!(
        refusal.message,
        "the live lane needs the declared CLI runtimes central, claude and junie, and the runtime descriptor lacks central, \
         claude and junie; run it over //plugins/air/tests/integration/ui:ui_daemon_linux_guest_live, which \
         `vm.cmd run --lane ui-live` builds"
    );
    let partial = fixture.start(&fixture.declared[..4]).unwrap_err();
    assert!(
        partial
            .message
            .contains("lacks junie; run it over //plugins/air/tests/integration/ui:ui_daemon_linux_guest_live"),
        "{}",
        partial.message
    );
}

// SMOKE-B over fake CLIs: a login that the Air CLI rejects fails the run at the import with the code and the
// prefix that the window compares literally. Nothing runs after the import, the end still clears the account, and no
// text names the login.
#[test]
fn a_rejected_login_fails_at_the_import_with_the_literal_prefix_and_the_end_still_clears_the_account() {
    let fixture = Fixture::new();
    let login = fixture.write_login();
    fs::write(fixture.root.join("fail-import"), "").unwrap();
    let (live, sweeps) = fixture.start_swept();

    let refusal = live.provision().unwrap_err();
    let mut notes = live.take_notes();
    live.end().unwrap();
    notes.extend(live.take_notes());

    assert_eq!(refusal.code, central::CENTRAL_CODE);
    assert!(
        refusal
            .message
            .starts_with("central provisioning failed at `air login import`: exit 4; stderr: rejected "),
        "{}",
        refusal.message
    );
    assert!(!refusal.message.contains(LOGIN_TOKEN), "{}", refusal.message);
    assert!(!login.exists(), "the login input is used once");
    assert_eq!(
        fixture.calls(),
        [
            "config set release-track 3.4.0",
            "config set google-analytics off",
            "config set port 19516",
            "login import"
        ],
        "nothing runs after the import, and an account without the Central state needs no proxy stop"
    );
    assert_eq!(sweeps.lock().unwrap().len(), 2, "the provisioning and the end each sweep once");
    assert!(!fixture.account.join(".jetbrains-central").exists());
    let text = notes.join("\n");
    assert!(!text.contains(LOGIN_TOKEN), "a note names the login: {text}");
}

// SMOKE-0: one live iteration over fake CLIs. It provisions the account, seeds the lane home and the bin directory,
// refreshes nothing, finds the Junie leftovers of the live project, and at its end deletes the copies and tears the
// account down. No note holds the login or the wiring, and the login file is gone.
#[test]
fn one_live_iteration_provisions_seeds_and_tears_down_with_fake_clis() {
    let fixture = Fixture::new();
    let login = fixture.write_login();
    let (live, sweeps) = fixture.start_swept();

    live.provision().unwrap();
    assert!(!login.exists(), "the login input is used once");
    let prepared = fixture.prepared();
    let project = PathBuf::from(prepared.project_dir.as_deref().unwrap());
    live.seed(&prepared, &project).unwrap();
    live.seed(&prepared, &project).unwrap();
    live.refresh().unwrap();
    let index = fixture.account.join(".junie/sessions/index.jsonl");
    fs::write(
        &index,
        format!(
            "{{\"sessionId\":\"left-1\",\"projectDir\":\"{}\"}}\n",
            context_project(&fixture.root)
        ),
    )
    .unwrap();
    let leftovers = live.leftover_junie_sessions();
    let mut notes = live.take_notes();
    live.end().unwrap();
    live.end().unwrap();
    notes.extend(live.take_notes());

    assert_eq!(
        fixture.calls(),
        [
            "config set release-track 3.4.0",
            "config set google-analytics off",
            "config set port 19516",
            "login import",
            "gateway start",
            "agents add codex",
            "agents add claude-code",
            "agents add junie",
            "status --json",
            "gateway stop",
        ],
        "one provisioning, one teardown"
    );
    assert_eq!(leftovers, ["left-1"]);
    let bin = Path::new(&prepared.bin_dir);
    assert_eq!(
        fs::read_to_string(bin.join("claude")).unwrap(),
        format!(
            "#!/bin/sh\nexport DISABLE_AUTOUPDATER='1'\nexec '{}' \"$@\"\n",
            fixture.root.join("runtimes/claude/claude").display()
        )
    );
    assert!(bin.join("junie").is_file() && bin.join("central").is_file() && bin.join("npm").exists());
    let home = Path::new(&prepared.home_dir);
    for copy in [".claude/settings.json", ".codex/config.toml", ".claude.json"] {
        assert!(!home.join(copy).exists(), "the end deletes the copy {copy}");
    }
    for entry in [".jetbrains-central", ".claude", ".codex", ".junie"] {
        assert!(!fixture.account.join(entry).exists(), "the teardown deletes {entry} of the account");
    }
    assert_eq!(sweeps.lock().unwrap().len(), 2, "the provisioning and the end each sweep once");
    let text = notes.join("\n");
    assert!(
        text.contains("central provisioning: login import ok, proxy :19516, add codex|claude-code|junie ok"),
        "{text}"
    );
    assert!(
        text.contains("central: wiring copied from the account configs (claude: env keys 2"),
        "{text}"
    );
    assert!(text.contains("deleted the credential copies of the lane home"), "{text}");
    for secret in [LOGIN_TOKEN, WIRING_TOKEN] {
        assert!(!text.contains(secret), "a note names a secret: {text}");
    }
    assert!(format!("{live:?}").contains("account_home") && !format!("{live:?}").contains(LOGIN_TOKEN));
    drop(fixture.directory);
}

/// A sweep that ends an agent which writes the file at the path until its end.
struct WritingAgent(PathBuf);

impl AgentProcesses for WritingAgent {
    fn stop(&mut self, _names: &[&str], _timeout: Duration) -> Vec<String> {
        if self.0.parent().is_some_and(Path::is_dir) {
            fs::write(&self.0, "{}").unwrap();
        }
        Vec::new()
    }
}

// An agent that lives at the end writes its configuration again. The copies are deleted after the agents end.
#[test]
fn a_file_that_an_agent_writes_until_its_end_does_not_outlive_the_run() {
    let fixture = Fixture::new();
    fixture.write_login();
    let prepared = fixture.prepared();
    let global = Path::new(&prepared.home_dir).join(".claude.json");
    let live = fixture
        .start(&fixture.declared)
        .unwrap()
        .with_agent_processes(Box::new(WritingAgent(global.clone())));
    live.provision().unwrap();
    live.seed(&prepared, Path::new(prepared.project_dir.as_deref().unwrap())).unwrap();
    assert!(global.exists());

    live.end().unwrap();

    assert!(!global.exists());
}

// SMOKE-1: a guest that mounts the proxy socket has no network of its own. Each step of the Air CLI and each launcher of
// a live agent gets the relay as its HTTPS proxy, and the lane IDE gets it as its proxy setting. The end closes the relay.
#[test]
fn a_live_run_over_a_mounted_proxy_gives_it_to_the_air_cli_the_agents_and_the_ide() {
    let fixture = Fixture::new();
    fixture.write_login();
    let socket = fixture.root.join("p.sock");
    let _controller = std::os::unix::net::UnixListener::bind(&socket).unwrap();
    let (live, _) = fixture.start_swept();
    let live = live.with_proxy_socket(&socket);

    live.provision().unwrap();
    let prepared = fixture.prepared();
    live.seed(&prepared, Path::new(prepared.project_dir.as_deref().unwrap())).unwrap();
    let notes = live.take_notes().join("\n");
    let (_, port) = notes.split_once("live proxy: the network of this guest is 127.0.0.1:").unwrap();
    let port: u16 = port.lines().next().unwrap().parse().unwrap();

    let url = format!("http://127.0.0.1:{port}");
    let proxies = fs::read_to_string(fixture.root.join("central-proxies.log")).unwrap();
    assert!(proxies.lines().count() > 5 && proxies.lines().all(|line| line == url), "{proxies}");
    let claude = fs::read_to_string(Path::new(&prepared.bin_dir).join("claude")).unwrap();
    assert!(claude.contains(&format!("export HTTPS_PROXY='{url}'\n")), "{claude}");
    assert!(claude.contains("export NO_PROXY='localhost,127.0.0.1'\n"), "{claude}");
    assert!(claude.contains("export DISABLE_AUTOUPDATER='1'\n"), "{claude}");
    let settings = fs::read_to_string(Path::new(&prepared.config_dir).join("options/proxy.settings.xml")).unwrap();
    assert!(settings.contains(&format!("\"PROXY_PORT\" value=\"{port}\"")), "{settings}");

    live.end().unwrap();
    assert!(live.lock_proxy().is_none(), "the end closes the relay");
}

// The live lane runs the real agents on the Central proxy. So its context names no fake registry, no feedback capture
// and no Codex mock, and it writes no `acp.json` and no control file. The Codex configuration of the lane home is the
// wiring of the account, and the bin directory holds the launchers of the declared and of the live runtimes.
#[test]
fn a_live_context_names_no_fake_registry_and_no_codex_mock() {
    let fixture = Fixture::new();
    fs::write(
        fixture.secrets.join("AIR_LIVE_CENTRAL_LOGIN"),
        format!("{{\"session\": \"{LOGIN_TOKEN}\"}}"),
    )
    .unwrap();
    let live = fixture
        .start(&fixture.declared)
        .unwrap()
        .with_agent_processes(Box::new(Sweeps(Arc::default())));
    live.provision().unwrap();
    let fixture_document = avl_testkit::crate_path!("testdata/lane-context/ui.json");
    let mut document = parse_lane_document(&fs::read(fixture_document).unwrap()).unwrap();
    document.lane = LIVE_LANE.to_owned();
    document.agents.clear();
    document.registry_agents.clear();
    document.requirements.clear();
    document.services = BTreeMap::from([("jetBrainsCloud".to_owned(), CLOUD_IDENTITY.to_owned())]);
    document.live = Some(context(&fixture.root));
    let prepared = fixture.prepared();
    for directory in [
        &prepared.config_dir,
        &prepared.system_dir,
        &prepared.plugins_dir,
        &prepared.home_dir,
        &prepared.bin_dir,
    ] {
        fs::create_dir_all(directory).unwrap();
    }
    let identity = LaneIdentity::new("live-lane-key", 27_100);
    let agent = fixture_agent();
    let declared = &fixture.declared[..2];
    let context = |live| LaneContext {
        document: &document,
        identity: &identity,
        fake_agent: &agent,
        runtimes: declared,
        live,
    };

    let mut project = Project::Local(PathBuf::from(
        prepared.project_dir.as_ref().expect("the context of the fixture has a project"),
    ));
    let refusal = context(None).write(&prepared, &mut project).unwrap_err();
    // A live run seeds the home and the project of its IDE on the machine of the IDE, so it has no project elsewhere.
    let remote_access = access("172.17.0.3");
    let mut ssh = Scripted::new(|_| Ok(()));
    let mut remote_project = Project::Remote {
        machine: Machine::of(&prepared, &remote_access, &mut ssh),
        dir: "/home/agent/air-lane-project/live-lane-key/plain-project".to_owned(),
    };
    let remote_refusal = context(Some(&live)).write(&prepared, &mut remote_project).unwrap_err();
    drop(remote_project);
    let ports = context(Some(&live)).write(&prepared, &mut project).unwrap();
    let home = Path::new(&prepared.home_dir);
    let codex_config = fs::read_to_string(home.join(CODEX_CONFIG)).unwrap();
    let mut launchers: Vec<String> = fs::read_dir(&prepared.bin_dir)
        .unwrap()
        .map(|entry| entry.unwrap().file_name().to_string_lossy().into_owned())
        .collect();
    launchers.sort();
    live.end().unwrap();

    assert!(refusal.message.contains("launches only in a live run"), "{}", refusal.message);
    assert_eq!(remote_refusal.code, INPUT_CODE);
    assert!(
        remote_refusal.message.contains("this run has its project in a remote container"),
        "{}",
        remote_refusal.message
    );
    assert_eq!(
        ssh.attempts,
        Vec::<String>::new(),
        "a refused write sends nothing to the remote container"
    );
    assert_eq!((ports.registry, ports.feedback, ports.codex), (None, None, None));
    let bridge = Path::new(&prepared.config_dir).join(BRIDGE_DIR);
    let services: Value = serde_json::from_slice(&fs::read(bridge.join(LANE_SERVICES_FILE)).unwrap()).unwrap();
    assert_eq!(
        (&services["registry"], &services["feedback"], &services["codex"]),
        (&Value::Null, &Value::Null, &Value::Null)
    );
    assert!(services["cloud"].is_string(), "{services}");
    assert!(!bridge.join(CONTROL_FILE).exists() && !home.join(ACP_JSON).exists());
    assert!(
        codex_config.contains("127.0.0.1:19516/wire/codex"),
        "the Codex wiring of the account"
    );
    assert!(!codex_config.contains(&format!(":{}", codex::PORT)), "no Codex mock");
    for name in ["central", "claude", "codex", "junie", "pi"] {
        assert!(
            launchers.iter().any(|launcher| launcher == name),
            "the launcher {name}: {launchers:?}"
        );
    }
}
