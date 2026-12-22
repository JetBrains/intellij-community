//! The context files of a lane IDE: what the lane daemon writes into a prepared context before the launch, from the
//! lane document and the lane identity.
//!
//! The files, in write order:
//!
//! | file | content |
//! | --- | --- |
//! | `config/options/*.xml` | the option files of [`OPTION_FILE_TEMPLATES`] |
//! | `config/air-ui-test/token` | the token of the UI-test bridge |
//! | `config/air-ui-test/lane-services.json` | the lane-service token and the base URL of each lane service |
//! | `config/air-ui-test/control.json` | the control server in the IDE and its credentials, when the IDE owns an agent |
//! | `home/.air-lane/acp-fake-agent` | the copy of the fake agent binary, executable by the owner |
//! | `home/.air-lane/genui-fixture-app.jar` | the copy of the jar of the GenUI fixture app server |
//! | `home/.jetbrains/acp.json` | one entry for each local agent, when the lane has one |
//! | `bin/<runtime>` | one launcher for each declared CLI runtime |
//! | `home/.codex/config.toml` | the Codex mock model, when the lane serves it |
//! | `project/<name>/.git`, `project/<name>-origin.git` | the Git remote of the project, when the lane has a Cloud agent |
//!
//! The IDE of a run with a remote container has its project there, and the agents of the project run there
//! ([`Project::Remote`]). The files that the IDE reads stay in its context, and they name the paths of the remote
//! container: the trusted path of the project as the IDE names it, and the fake agent in `control.json`. What an agent
//! process reads goes into the remote container below the home of its account: the fake agent binary and the Codex
//! configuration at the same relative path as in the home of a context, the Git remote of the project beside the
//! project, and each declared CLI runtime with its launcher, see [`remote::Machine::place_runtime`]. The context then
//! holds no project directory, no launcher of a CLI runtime and no Codex configuration, so the IDE cannot run an
//! agent of the project on its own machine by mistake.
//!
//! The fake agent is the one input of such a run that both machines hold. A session of the Scratch workspace has its
//! workspace on the machine of the IDE, so its agent runs there. `acp.json` then names the fake agent as
//! [`FAKE_AGENT`] below `~`. Air expands `~` to the home of the account on the machine that runs the agent. The home
//! of the context is that home on the machine of the IDE, so each home holds the copy at the same relative path.
//!
//! Before the files, the writer deletes each install of a registry agent of the lane that the context holds: its
//! directories below `system/acp-agents` and its entry in `installed.json`. Every registry agent of a lane is the fake
//! agent, and the IDE keeps an install of another version, so an install of an older fake agent would outlive the
//! change. Only a launch writes the files. An IDE that a later generation adopts keeps its installs, because it runs
//! its agents from them.
//!
//! Each iteration on a held IDE refreshes the two copies of the lane inputs, see [`LaneContext::refresh_inputs`]. The
//! IDE starts each agent process and each GenUI fixture app server from these paths, so the next process runs the
//! pushed input, and the IDE keeps running.
//!
//! A bare IDE gets the option files, the files of [`BARE_OPTION_FILES`] and the token of the bridge only, see
//! [`write_bare`].
//!
//! The context of the IDE of a run with a remote container also names that remote container, see [`remote`].
//!
//! The directory `config/air-ui-test` and its files are private to the account. The runtime in the IDE owns
//! [`NEXT_START_CONTROL_FILE`], so this writer never writes or deletes it.

use std::collections::{BTreeMap, BTreeSet};
use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::os::unix::fs::{DirBuilderExt, OpenOptionsExt, PermissionsExt};
use std::path::{Path, PathBuf};
use std::process::Command;

use avl_wire::ide::{ADVANCED_SETTINGS_FILE, IdePrepared, NO_README_SETTINGS};
use avl_wire::program::lane::{Delivery, FAKE_AGENT_TOKEN, LIVE_LANE, LaneAgent, LaneDocument, Requirement};
use serde::Serialize;

use super::identity::{BRIDGE_TOKEN_PURPOSE, LANE_SERVICES_PURPOSE, LaneIdentity, terminal_login_key};
use super::live::LiveRun;
use super::package::sha256_hex;
use super::services::codex;
use crate::reply::{AgentRefusal, AgentRefusalExt};

pub(crate) mod editors;
pub(crate) mod remote;

#[cfg(test)]
mod tests;

/// The refusal code of a lane document or an input that this writer cannot launch as it states.
pub(crate) const INPUT_CODE: &str = "lane_context_input";

/// The refusal code of a context file that cannot be written.
pub(crate) const WRITE_CODE: &str = "lane_context_write";

/// The version of `control.json` and of `lane-services.json`.
pub(crate) const SCHEMA_VERSION: u32 = 1;

/// The directory below the config directory that holds the files of the UI-test bridge.
pub(crate) const BRIDGE_DIR: &str = "air-ui-test";

/// The token file of the UI-test bridge, `AIR_UI_TEST_TOKEN_FILE` of the bridge.
pub(crate) const TOKEN_FILE: &str = "token";

/// The control server in the IDE and its credentials.
pub(crate) const CONTROL_FILE: &str = "control.json";

/// The lane services of the lane.
pub(crate) const LANE_SERVICES_FILE: &str = "lane-services.json";

/// The held load of a restart, which the runtime in the IDE writes before a quit and consumes at the next start.
#[cfg_attr(
    not(test),
    expect(
        dead_code,
        reason = "the writer never writes or deletes this file, and only a test names it to prove that"
    )
)]
pub(crate) const NEXT_START_CONTROL_FILE: &str = "control-next-start.json";

/// The copy of the fake agent binary below the home of the context.
pub(crate) const FAKE_AGENT: &str = ".air-lane/acp-fake-agent";

/// The copy of the jar of the GenUI fixture app server below the home of the context.
pub(crate) const GENUI_FIXTURE_JAR: &str = ".air-lane/genui-fixture-app.jar";

/// The directory of the ACP agent installs below the system directory of the context, `AcpPaths.AGENTS_DIR`. The Kotlin
/// bridge test `AirLaneInstallsContractTest` holds this name and [AGENT_DOWNLOADS_DIR] to the constants of `AcpPaths`.
const AGENT_INSTALLS_DIR: &str = "acp-agents";

/// The directory of the downloaded agent archives below [AGENT_INSTALLS_DIR], `AcpPaths.DOWNLOADS_DIR`.
const AGENT_DOWNLOADS_DIR: &str = ".downloads";

/// The prefix of the full id of a registry agent, the key of its entry in `installed.json`.
const REGISTRY_ID_PREFIX: &str = "acp.registry.";

/// `installed.json` below the home of the context: `acp-agents/installed.json` in the common data directory of the
/// JetBrains IDEs, `PathManager.getCommonDataPath`, of the guest OS.
#[cfg(target_os = "macos")]
const INSTALLED_FILE: &str = "Library/Application Support/JetBrains/acp-agents/installed.json";
#[cfg(not(target_os = "macos"))]
const INSTALLED_FILE: &str = ".local/share/JetBrains/acp-agents/installed.json";

/// The ACP agent configuration below the home of the context.
pub(crate) const ACP_JSON: &str = ".jetbrains/acp.json";

/// The Codex configuration below the home of the context.
pub(crate) const CODEX_CONFIG: &str = ".codex/config.toml";

/// The identity of the JetBrains Cloud emulator that the lane document states.
pub(crate) const CLOUD_IDENTITY: &str = "jba-jcp-emulator-1";

/// The branch of the repository that the project of a Cloud lane becomes.
pub(crate) const CLOUD_BRANCH: &str = "main";

/// The author of the one commit of that repository, and no signature.
const CLOUD_GIT_CONFIG: [&str; 6] = [
    "-c",
    "user.name=Air Lane",
    "-c",
    "user.email=air-lane@example.com",
    "-c",
    "commit.gpgsign=false",
];

/// `PathManager.OPTIONS_DIRECTORY`.
const OPTIONS_DIR: &str = "options";

/// The default directory of a new project, a child of the context.
const NEW_PROJECTS_DIR: &str = "new-projects";

/// The option file that the writer writes only when it is missing.
const GENERAL_SETTINGS_FILE: &str = "ide.general.xml";

/// The placeholder of the default directory of a new project, an XML attribute value.
const DEFAULT_PROJECT_DIRECTORY: &str = "{{defaultProjectDirectory}}";

/// The placeholder of the trusted project paths: one `<entry>` line each, every line ended by a line feed.
const TRUSTED_PATH_ENTRIES: &str = "{{trustedPathEntries}}";

/// Each option file of a new context by its name, in write order, as its template. A test pins their digest, which the
/// config key reads. The last one keeps the project from opening its README, so every IDE that the daemon launches
/// starts with an empty editor area.
pub(crate) const OPTION_FILE_TEMPLATES: [(&str, &str); 6] = [
    (GENERAL_SETTINGS_FILE, include_str!("context/options/ide.general.xml")),
    ("ide.general.local.xml", include_str!("context/options/ide.general.local.xml")),
    ("Minimap.xml", include_str!("context/options/Minimap.xml")),
    ("certificates.xml", include_str!("context/options/certificates.xml")),
    ("trusted-paths.xml", include_str!("context/options/trusted-paths.xml")),
    (ADVANCED_SETTINGS_FILE, NO_README_SETTINGS),
];

/// The option files that only a bare IDE gets, by name, after [`OPTION_FILE_TEMPLATES`]. `other.xml` holds the Air
/// onboarding as completed, in the bytes that Air writes when its user completes it. So a bare IDE starts as the IDE
/// of a user who used Air before, and the first-start work of the onboarding is no part of what it measures.
pub(crate) const BARE_OPTION_FILES: [(&str, &str); 1] = [("other.xml", include_str!("context/options/other.bare.xml"))];

/// The hex SHA-256 of the templates: each one as `<name>\n<template>\n`, in write order. The config key reads it as
/// `optionFiles`.
pub(crate) fn option_files_digest() -> String {
    let text: String = OPTION_FILE_TEMPLATES
        .iter()
        .map(|(name, template)| format!("{name}\n{template}\n"))
        .collect();
    sha256_hex(text.as_bytes())
}

/// The identity of the Codex mock model that the lane document states, `SERVICE_IDENTITIES.codexModel` of
/// `flowFixtures.ts`.
pub(crate) fn codex_identity() -> String {
    format!("mock-responses port={} reply={}", codex::PORT, codex::REPLY)
}

/// One declared CLI runtime: the launcher name, the command that runs it, the identity of its declared inputs, and the
/// version that its manifest states.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct CliRuntime {
    pub name: String,
    /// The interpreter, when the runtime has one, then the entry point. Each one is an absolute guest path.
    pub command: Vec<String>,
    /// The directory of the package of the runtime, and the entry point below it. A remote container gets a copy of
    /// the whole package, or of the store that holds it, because an entry point can need the files beside it.
    pub package: PathBuf,
    pub entry: String,
    pub identity: String,
    /// The `version` of the manifest, which the live lane pins the release track of the Central CLI to.
    pub version: Option<String>,
    /// The `home_config` of the manifest: the configuration that the CLI home of each lane starts with, such as the
    /// answers to the one-time screens of the CLI.
    pub home_config: Option<PathBuf>,
}

/// The ports of the lane services of one lane. A service that the lane does not run has none.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct ServicePorts {
    /// The fake ACP registry, for a lane with a registry agent.
    pub registry: Option<u16>,
    /// The JetBrains Cloud emulator, for every lane.
    pub cloud: u16,
    /// The feedback capture, for a lane with the requirement `FEEDBACK_CAPTURE`.
    pub feedback: Option<u16>,
    /// The Codex mock model, for a lane that states it.
    pub codex: Option<u16>,
}

/// `lane-services.json`: the lane-service token and the base URL of each lane service, `null` for a service that the
/// lane does not run.
#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct LaneServicesFile {
    schema_version: u32,
    token: String,
    registry: Option<String>,
    cloud: String,
    feedback: Option<String>,
    codex: Option<String>,
}

/// `control.json`: the control server in the IDE, the fake agent binary of a terminal launcher, the `java` and the jar of
/// the GenUI fixture app server, and the credentials.
#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ControlFile {
    schema_version: u32,
    port: u16,
    agent_binary: String,
    agent_java: String,
    genui_fixture_jar: String,
    credentials: Vec<Credential>,
}

/// One credential of the control server. A terminal sign-in has its own key and its own token.
#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct Credential {
    agent_key: String,
    token: String,
    terminal_login: bool,
    /// The agent lists sessions, [`LaneAgent::lists_sessions`]. A terminal sign-in lists no session.
    lists_sessions: bool,
}

/// The inputs of the context files of one lane IDE.
#[derive(Clone, Copy, Debug)]
pub(crate) struct LaneContext<'a> {
    pub document: &'a LaneDocument,
    pub identity: &'a LaneIdentity,
    /// The `java` that runs the GenUI fixture app server: `bin/java` of the JBR that the lane IDE runs on, an absolute
    /// guest path.
    pub java: &'a Path,
    /// The fake agent binary of the guest that the lane pushed.
    pub fake_agent: &'a Path,
    /// The jar of the GenUI fixture app server that the lane pushed.
    pub genui_fixture_jar: &'a Path,
    /// The declared CLI runtimes. Their names are the `cliRuntimes` of the document.
    pub runtimes: &'a [CliRuntime],
    /// The live run of the iteration, for the live lane alone.
    pub live: Option<&'a LiveRun>,
}

impl LaneContext<'_> {
    /// Refuses a document and inputs that this writer cannot launch as they state, and answers the ports of the lane
    /// services of the lane.
    pub(crate) fn check(&self) -> Result<ServicePorts, AgentRefusal> {
        let document = self.document;
        let live = document.lane == LIVE_LANE;
        if live && self.live.is_none() {
            return Err(refused(
                "the lane UI_LIVE launches only in a live run, which the lane daemon of a Linux guest starts with its Central login",
            ));
        }
        if !live && self.live.is_some() {
            return Err(AgentRefusal::internal(format!(
                "a live run reached the context of the lane {}",
                document.lane
            )));
        }
        let declared: BTreeSet<&str> = document.cli_runtimes.iter().map(String::as_str).collect();
        let given: BTreeSet<&str> = self.runtimes.iter().map(|runtime| runtime.name.as_str()).collect();
        if declared != given || given.len() != self.runtimes.len() {
            return Err(refused(format!(
                "the lane document of {} declares the CLI runtimes {declared:?}, and the lane has the runtimes {:?}",
                document.lane,
                self.runtimes.iter().map(|runtime| &runtime.name).collect::<Vec<_>>()
            )));
        }
        if let Some(runtime) = self.runtimes.iter().find(|runtime| runtime.command.is_empty()) {
            return Err(refused(format!("the CLI runtime '{}' has no command", runtime.name)));
        }
        // A live lane runs the real Codex on the Central proxy, so it gets no Codex mock model.
        let mut served = BTreeMap::from([("jetBrainsCloud".to_owned(), CLOUD_IDENTITY.to_owned())]);
        if !live {
            served.insert("codexModel".to_owned(), codex_identity());
        }
        if document.services != served {
            return Err(refused(format!(
                "the lane document of {} states the services {:?}, and the lane daemon serves {served:?}",
                document.lane, document.services
            )));
        }
        let mut names = BTreeSet::new();
        for name in document.agents.iter().filter_map(|agent| agent.config_name.as_deref()) {
            if !names.insert(name) {
                return Err(refused(format!("two local agents of the lane state the acp.json entry '{name}'")));
            }
        }
        if !self.java.is_absolute() {
            return Err(refused(format!(
                "the java of the GenUI fixture app server is not absolute: {}",
                self.java.display()
            )));
        }
        let requires_feedback = document
            .requirements
            .iter()
            .any(|requirement| requirement.name == Requirement::FeedbackCapture);
        Ok(ServicePorts {
            registry: (!document.registry_agents.is_empty()).then(|| self.identity.registry_port()),
            cloud: self.identity.cloud_port(),
            feedback: requires_feedback.then(|| self.identity.feedback_port()),
            codex: (!live).then_some(codex::PORT),
        })
    }

    /// Writes the context files into the prepared context `paths` of an IDE with the project `project`, and answers
    /// the ports of the lane services. The module documentation states what follows the place of the project.
    pub(crate) fn write(&self, paths: &IdePrepared, project: &mut Project<'_>) -> Result<ServicePorts, AgentRefusal> {
        let ports = self.check()?;
        let home = Path::new(&paths.home_dir);
        if self.live.is_some() && matches!(project, Project::Remote { .. }) {
            return Err(refused(
                "a live run seeds the home and the project of its IDE on the machine of the IDE, and this run has its project in a \
                 remote container",
            ));
        }
        if self.document.agents.iter().any(|agent| agent.delivery == Delivery::Cloud) {
            prepare_cloud_remote(project)?;
        }
        forget_fake_agent_installs(paths, self.document)?;
        let bridge = write_options_and_token(paths, project, &self.identity.secret(BRIDGE_TOKEN_PURPOSE))?;
        write_private(&bridge.join(LANE_SERVICES_FILE), &json_document(&self.lane_services(ports))?)?;
        let control = bridge.join(CONTROL_FILE);
        let agent = project.fake_agent(home);
        match self.control_file(home, &agent) {
            Some(file) => write_private(&control, &json_document(&file)?)?,
            None => remove_file_if_present(&control)?,
        }
        self.refresh_inputs(home, project)?;
        if let Some(acp_json) = self.acp_json(&project.acp_fake_agent(home)) {
            write_file(&home.join(ACP_JSON), acp_json.as_bytes())?;
        }
        match project {
            Project::Local(project) => {
                for runtime in self.runtimes {
                    write_launcher(&Path::new(&paths.bin_dir).join(&runtime.name), &runtime.command, &BTreeMap::new())?;
                }
                if let Some(port) = ports.codex {
                    let trusted = trusted_directories(&real_path(project)?);
                    let config = codex_config(&trusted, port, &self.codex_home_config()?);
                    write_file(&home.join(CODEX_CONFIG), config.as_bytes())?;
                }
            }
            Project::Remote { machine, dir } => {
                for runtime in self.runtimes {
                    machine.place_runtime(runtime)?;
                }
                if let Some(port) = ports.codex {
                    let config = codex_config(&[], port, &self.codex_home_config()?);
                    machine.write_codex_config(dir, &config)?;
                }
            }
        }
        if let (Some(live), Project::Local(project)) = (self.live, &*project) {
            live.seed(paths, project)?;
        }
        Ok(ports)
    }

    /// Replaces each copy of a lane input whose bytes differ from the pushed input, and answers which copies it
    /// replaced. The copy of the fake agent is on the machine of `project` and executable by the owner. A run with a
    /// remote container has a second copy below `home`, which a session with its workspace on the machine of the IDE
    /// runs. The copy of the jar is below `home`, the home of the context.
    pub(crate) fn refresh_inputs(&self, home: &Path, project: &mut Project<'_>) -> Result<RefreshedInputs, AgentRefusal> {
        let agent = project.fake_agent(home);
        let fake_agent = match project {
            Project::Local(_) => replace_copy(self.fake_agent, Path::new(&agent), 0o755, "the fake agent")?,
            Project::Remote { machine, .. } => {
                let remote = machine.replace_copy(self.fake_agent, &agent, 0o755, "the fake agent")?;
                let local = replace_copy(self.fake_agent, &home.join(FAKE_AGENT), 0o755, "the fake agent")?;
                remote || local
            }
        };
        Ok(RefreshedInputs {
            fake_agent,
            genui_fixture_jar: replace_copy(
                self.genui_fixture_jar,
                &home.join(GENUI_FIXTURE_JAR),
                0o644,
                "the jar of the GenUI fixture app server",
            )?,
        })
    }

    /// The `home_config` of the declared Codex runtime, which ends the Codex configuration. A lane without the Codex
    /// runtime runs no Codex, so its configuration needs no answers. A Codex runtime without one is refused, because
    /// its TUI could stop at a one-time screen until the scenario times out.
    fn codex_home_config(&self) -> Result<String, AgentRefusal> {
        let Some(runtime) = self.runtimes.iter().find(|runtime| runtime.name == "codex") else {
            return Ok(String::new());
        };
        let file = runtime.home_config.as_ref().ok_or_else(|| {
            refused("the declared CLI runtime 'codex' has no 'home_config' input, so its TUI could stop at a one-time screen")
        })?;
        fs::read_to_string(file)
            .map_err(|error| refused(format!("cannot read the home configuration {} of 'codex': {error}", file.display())))
    }

    fn lane_services(&self, ports: ServicePorts) -> LaneServicesFile {
        let url = |port: u16| format!("http://127.0.0.1:{port}");
        LaneServicesFile {
            schema_version: SCHEMA_VERSION,
            token: self.identity.secret(LANE_SERVICES_PURPOSE),
            registry: ports.registry.map(url),
            cloud: url(ports.cloud),
            feedback: ports.feedback.map(url),
            codex: ports.codex.map(url),
        }
    }

    /// The control file of the agents that the IDE owns, each with its credential and the one of its terminal sign-in.
    /// `agent_binary` is the fake agent on the machine of the project. `None` when the IDE owns no agent.
    fn control_file(&self, home: &Path, agent_binary: &str) -> Option<ControlFile> {
        let credentials: Vec<Credential> = self
            .document
            .agents
            .iter()
            .filter(|agent| agent.controlled)
            .flat_map(|agent| {
                [(agent.key.clone(), false), (terminal_login_key(&agent.key), true)].map(|(key, terminal_login)| Credential {
                    token: self.identity.secret(&key),
                    agent_key: key,
                    terminal_login,
                    lists_sessions: agent.lists_sessions && !terminal_login,
                })
            })
            .collect();
        (!credentials.is_empty()).then(|| ControlFile {
            schema_version: SCHEMA_VERSION,
            port: self.identity.control_port(),
            agent_binary: agent_binary.to_owned(),
            agent_java: self.java.display().to_string(),
            genui_fixture_jar: home.join(GENUI_FIXTURE_JAR).display().to_string(),
            credentials,
        })
    }

    /// `acp.json` with one `agent_servers` entry for each local agent, in document order, or `None` for a lane without
    /// one. The token of an entry resolves to `agent_binary`, the fake agent as [`Project::acp_fake_agent`] names it.
    /// A controlled agent also gets the control environment of its owner.
    fn acp_json(&self, agent_binary: &str) -> Option<String> {
        let entries: Vec<String> = self
            .document
            .agents
            .iter()
            .filter(|agent| agent.delivery == Delivery::Local)
            .filter_map(|agent| Some((agent, agent.config_name.as_deref()?, agent.acp_json.as_ref()?)))
            .map(|(agent, name, entry)| {
                let resolve = |text: &str| text.replace(FAKE_AGENT_TOKEN, agent_binary);
                let args: Vec<String> = entry.args.iter().map(|arg| json_string(&resolve(arg))).collect();
                let env: Vec<String> = entry
                    .env
                    .iter()
                    .map(|(name, value)| (name.as_str(), value.clone()))
                    .chain(self.control_environment(agent))
                    .map(|(name, value)| format!("{}:{}", json_string(name), json_string(&value)))
                    .collect();
                format!(
                    "{}:{{\"command\":{},\"args\":[{}],\"env\":{{{}}}}}",
                    json_string(name),
                    json_string(&resolve(&entry.command)),
                    args.join(","),
                    env.join(",")
                )
            })
            .collect();
        (!entries.is_empty()).then(|| format!("{{\"agent_servers\":{{{}}}}}", entries.join(",")))
    }

    fn control_environment(&self, agent: &LaneAgent) -> Vec<(&'static str, String)> {
        if agent.controlled {
            self.identity.control_environment(&agent.key).into()
        } else {
            Vec::new()
        }
    }
}

/// Where the project of a lane IDE is. Its agents run on the same machine.
pub(crate) enum Project<'a> {
    /// A directory of this machine, the machine of the IDE: the project directory of the context.
    Local(PathBuf),
    /// The directory `dir` of the remote container of the run.
    Remote { machine: remote::Machine<'a>, dir: String },
}

impl Project<'_> {
    /// The directory of the project as the IDE opens it: a path of this machine, or the path that the IDE routes to
    /// the remote container.
    pub(crate) fn ide_dir(&self) -> String {
        match self {
            Self::Local(dir) => dir.display().to_string(),
            Self::Remote { machine, dir } => machine.access().container().ide_path(dir),
        }
    }

    /// The fake agent binary on the machine of the project, where `home` is the home of the context: [`FAKE_AGENT`]
    /// below the home of the account that runs the agent.
    fn fake_agent(&self, home: &Path) -> String {
        match self {
            Self::Local(_) => home.join(FAKE_AGENT).display().to_string(),
            Self::Remote { machine, .. } => format!("{}/{FAKE_AGENT}", machine.access().home()),
        }
    }

    /// The fake agent as `acp.json` names it, where `home` is the home of the context. An IDE with its project in its
    /// context runs each agent on its own machine, so the name is the path of the copy there. An IDE of a run with a
    /// remote container runs an agent on the machine of the workspace of its session. So the name is [`FAKE_AGENT`]
    /// below `~`, which Air expands to the home of the account on that machine.
    fn acp_fake_agent(&self, home: &Path) -> String {
        match self {
            Self::Local(_) => self.fake_agent(home),
            Self::Remote { .. } => format!("~/{FAKE_AGENT}"),
        }
    }

    /// The paths of the project that the IDE trusts: for a project of this machine its absolute path and its real
    /// path, and for a project of a remote container the path that the IDE opens.
    fn trusted_paths(&self) -> Result<Vec<String>, AgentRefusal> {
        match self {
            Self::Local(dir) => {
                let absolute =
                    std::path::absolute(dir).map_err(|error| write_failure(format!("cannot resolve {}: {error}", dir.display())))?;
                let mut trusted = vec![absolute];
                let real = real_path(dir)?;
                if !trusted.contains(&real) {
                    trusted.push(real);
                }
                Ok(trusted.iter().map(|path| path.display().to_string()).collect())
            }
            Self::Remote { .. } => Ok(vec![self.ide_dir()]),
        }
    }
}

/// Which copies of the lane inputs a refresh replaced.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(crate) struct RefreshedInputs {
    pub fake_agent: bool,
    pub genui_fixture_jar: bool,
}

/// Replaces `copy` with the bytes of the pushed lane input `input`, which `what` names, with the mode `mode`. A copy
/// with the same bytes stays, and the answer is `false`.
///
/// The bytes go into a staged file beside `copy`, and a rename moves it to `copy`. So a process that runs the old copy
/// keeps its file, a process that starts next opens the new one, and no process sees a half-written file.
fn replace_copy(input: &Path, copy: &Path, mode: u32, what: &str) -> Result<bool, AgentRefusal> {
    let bytes = fs::read(input).map_err(|error| write_failure(format!("cannot read {what} {}: {error}", input.display())))?;
    match fs::read(copy) {
        Ok(held) if held == bytes => return Ok(false),
        Ok(_) => {}
        Err(error) if error.kind() == io::ErrorKind::NotFound => {}
        Err(error) => return Err(write_failure(format!("cannot read the copy {}: {error}", copy.display()))),
    }
    let (Some(parent), Some(name)) = (copy.parent(), copy.file_name()) else {
        return Err(AgentRefusal::internal(format!(
            "the copy {} has no parent directory",
            copy.display()
        )));
    };
    create_dirs(parent)?;
    let staged = parent.join(format!(".{}.staged", name.to_string_lossy()));
    remove_file_if_present(&staged)?;
    OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(mode)
        .open(&staged)
        .and_then(|mut opened| opened.write_all(&bytes))
        .and_then(|()| fs::set_permissions(&staged, fs::Permissions::from_mode(mode)))
        .and_then(|()| fs::rename(&staged, copy))
        .map_err(|error| {
            write_failure(format!(
                "cannot replace {} with {what} {}: {error}",
                copy.display(),
                input.display()
            ))
        })?;
    Ok(true)
}

/// Deletes each install of a registry agent of `document` that the context of `paths` holds: the directory of its
/// versions and the directory of its downloads below `system/acp-agents`, and its entry in `installed.json`. A file
/// without the entry stays as it is.
fn forget_fake_agent_installs(paths: &IdePrepared, document: &LaneDocument) -> Result<(), AgentRefusal> {
    let registry_ids: Vec<&str> = document
        .agents
        .iter()
        .filter(|agent| agent.delivery == Delivery::Registry)
        .filter_map(|agent| agent.registry_id.as_deref())
        .collect();
    if registry_ids.is_empty() {
        return Ok(());
    }
    let installs = Path::new(&paths.system_dir).join(AGENT_INSTALLS_DIR);
    for id in &registry_ids {
        for directory in [installs.join(id), installs.join(AGENT_DOWNLOADS_DIR).join(id)] {
            match fs::remove_dir_all(&directory) {
                Ok(()) => {}
                Err(error) if error.kind() == io::ErrorKind::NotFound => {}
                Err(error) => return Err(write_failure(format!("cannot delete {}: {error}", directory.display()))),
            }
        }
    }
    let file = Path::new(&paths.home_dir).join(INSTALLED_FILE);
    let text = match fs::read_to_string(&file) {
        Ok(text) => text,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(()),
        Err(error) => return Err(write_failure(format!("cannot read {}: {error}", file.display()))),
    };
    let mut installed: serde_json::Value =
        serde_json::from_str(&text).map_err(|error| write_failure(format!("cannot read {} as JSON: {error}", file.display())))?;
    let Some(agents) = installed.get_mut("agents").and_then(serde_json::Value::as_object_mut) else {
        return Ok(());
    };
    let before = agents.len();
    agents.retain(|key, _| !registry_ids.iter().any(|id| key.strip_prefix(REGISTRY_ID_PREFIX) == Some(id)));
    if agents.len() == before {
        return Ok(());
    }
    let mut bytes =
        serde_json::to_vec_pretty(&installed).map_err(|error| write_failure(format!("cannot write {}: {error}", file.display())))?;
    bytes.push(b'\n');
    write_file(&file, &bytes)
}

/// Writes the context files of a bare IDE into the prepared context `paths`: the option files, the files of
/// [`BARE_OPTION_FILES`], and `bridge_token` as the token of the bridge. A bare IDE gets no file of the lane services,
/// of the control server or of an agent, so its home holds nothing of the machine or of the lane.
pub(crate) fn write_bare(paths: &IdePrepared, project: &Project<'_>, bridge_token: &str) -> Result<(), AgentRefusal> {
    write_options_and_token(paths, project, bridge_token)?;
    let options = Path::new(&paths.config_dir).join(OPTIONS_DIR);
    for (name, text) in BARE_OPTION_FILES {
        write_file(&options.join(name), text.as_bytes())?;
    }
    Ok(())
}

/// Writes the option files and the token of the bridge, which every lane IDE gets, and answers the private directory
/// of the bridge files. The IDE trusts the paths of `project`.
fn write_options_and_token(paths: &IdePrepared, project: &Project<'_>, bridge_token: &str) -> Result<PathBuf, AgentRefusal> {
    let config = Path::new(&paths.config_dir);
    write_option_files(
        &config.join(OPTIONS_DIR),
        &project.trusted_paths()?,
        &Path::new(&paths.context_dir).join(NEW_PROJECTS_DIR),
    )?;
    let bridge = config.join(BRIDGE_DIR);
    create_private_dir(&bridge)?;
    write_private(&bridge.join(TOKEN_FILE), bridge_token.as_bytes())?;
    Ok(bridge)
}

/// Writes the option files into `options`, and creates `new_projects`, an absolute path. `ide.general.xml` is written
/// only when it is missing. The IDE trusts each path of `trusted`.
fn write_option_files(options: &Path, trusted: &[String], new_projects: &Path) -> Result<(), AgentRefusal> {
    create_dirs(options)?;
    create_dirs(new_projects)?;
    let entries: String = trusted
        .iter()
        .map(|path| format!("        <entry key=\"{}\" value=\"true\" />\n", xml_attribute(path)))
        .collect();
    let default_project = xml_attribute(&new_projects.display().to_string());
    for (name, template) in OPTION_FILE_TEMPLATES {
        let file = options.join(name);
        if name == GENERAL_SETTINGS_FILE {
            if !file.exists() {
                write_file(&file, template.as_bytes())?;
            }
            continue;
        }
        let text = template
            .replace(DEFAULT_PROJECT_DIRECTORY, &default_project)
            .replace(TRUSTED_PATH_ENTRIES, &entries);
        write_file(&file, text.as_bytes())?;
    }
    Ok(())
}

/// The directories that Codex trusts for the project `project` of this machine: the project, and the first directory
/// above it that holds a `.git` entry.
fn trusted_directories(project: &Path) -> Vec<PathBuf> {
    let mut trusted = vec![project.to_path_buf()];
    if let Some(root) = project
        .ancestors()
        .find(|directory| directory.join(".git").symlink_metadata().is_ok())
        && root != project
    {
        trusted.push(root.to_path_buf());
    }
    trusted
}

/// The `config.toml` of Codex: the mock model on `port`, the trust of the directories `trusted`, and then
/// `home_config`, the answers to the one-time screens. So Codex asks nothing.
fn codex_config(trusted: &[PathBuf], port: u16, home_config: &str) -> String {
    let projects: String = trusted
        .iter()
        .map(|directory| {
            format!(
                "{} = {{ trust_level = \"trusted\" }}\n",
                toml_string(&directory.display().to_string())
            )
        })
        .collect();
    let base_url = toml_string(&format!("http://127.0.0.1:{port}/v1"));
    let home_config = home_config.trim_end();
    let home_config = if home_config.is_empty() {
        String::new()
    } else {
        format!("\n{home_config}\n")
    };
    format!(
        "model = {model}\nmodel_provider = \"mock_provider\"\napproval_policy = \"never\"\nsandbox_mode = \"read-only\"\n\
         suppress_unstable_features_warning = true\ncli_auth_credentials_store = \"file\"\n\n[features]\nremote_plugin = false\n\n\
         [projects]\n{projects}\n[model_providers.mock_provider]\nname = \"Mock provider for test\"\nbase_url = {base_url}\n\
         wire_api = \"responses\"\nrequest_max_retries = 0\nstream_max_retries = 0\n{home_config}",
        model = toml_string(codex::MODEL),
    )
}

/// Makes `project` a Git repository with one commit on [CLOUD_BRANCH], and gives it the `origin` `<name>-origin.git`
/// beside it: a bare repository that holds the commit. A Cloud launch reads the URL and the remote branch from Git, and
/// `git ls-remote` proves the branch. The emulated spawner never clones the URL, so the bare repository is the whole
/// remote. A project that is a repository already stays. The `git` of the machine of the project makes both
/// repositories, so the project of a remote container gets them there.
fn prepare_cloud_remote(project: &mut Project<'_>) -> Result<(), AgentRefusal> {
    let directory = match project {
        Project::Local(dir) => real_path(dir)?,
        Project::Remote { dir, .. } => PathBuf::from(&*dir),
    };
    let name = directory.file_name().unwrap_or_default().to_string_lossy();
    let origin = directory.with_file_name(format!("{name}-origin.git"));
    let branch = format!("--initial-branch={CLOUD_BRANCH}");
    let origin_text = origin.display().to_string();
    let steps: [(&Path, &[&str]); 6] = [
        (&directory, &["init", &branch]),
        (&directory, &["add", "--all"]),
        (&directory, &["commit", "--message", "Initial commit"]),
        (&origin, &["init", "--bare", &branch]),
        (&directory, &["remote", "add", "origin", &origin_text]),
        (&directory, &["push", "--set-upstream", "origin", CLOUD_BRANCH]),
    ];
    match project {
        Project::Local(_) => {
            if directory.join(".git").symlink_metadata().is_ok() {
                return Ok(());
            }
            create_dirs(&origin)?;
            steps.iter().try_for_each(|(directory, arguments)| git(directory, arguments))
        }
        Project::Remote { machine, .. } => {
            let quoted = |path: &Path| shell_quote(&path.display().to_string());
            let commands: Vec<String> = steps
                .iter()
                .map(|(directory, arguments)| {
                    let words: Vec<String> = CLOUD_GIT_CONFIG
                        .iter()
                        .chain(arguments.iter())
                        .map(|word| shell_quote(word))
                        .collect();
                    format!("git -C {} {}", quoted(directory), words.join(" "))
                })
                .collect();
            machine.run(
                &format!("make the Git remote of the project {}", directory.display()),
                &format!(
                    "set -e; [ ! -e {}/.git ] || exit 0; export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null; mkdir -p {}; {}",
                    quoted(&directory),
                    quoted(&origin),
                    commands.join("; ")
                ),
                &[],
            )
        }
    }
}

/// Runs `git` with `arguments` in `directory`, with [CLOUD_GIT_CONFIG]. It reads no global and no system configuration,
/// so a hook or a template of the machine cannot change the repository.
fn git(directory: &Path, arguments: &[&str]) -> Result<(), AgentRefusal> {
    let output = Command::new("git")
        .args(CLOUD_GIT_CONFIG)
        .args(arguments)
        .current_dir(directory)
        .env("GIT_CONFIG_NOSYSTEM", "1")
        .env("GIT_CONFIG_GLOBAL", "/dev/null")
        .output()
        .map_err(|error| write_failure(format!("cannot run git in {}: {error}", directory.display())))?;
    if output.status.success() {
        return Ok(());
    }
    Err(write_failure(format!(
        "`git {}` failed in {} with {}: {}",
        arguments.join(" "),
        directory.display(),
        output.status,
        String::from_utf8_lossy(&output.stderr).trim()
    )))
}

/// A launcher that exports `environment` and runs `command` with the arguments of the launcher, executable by the owner.
/// The lane IDE inherits no variable, so a variable that a CLI needs is an export of its launcher.
pub(super) fn write_launcher(file: &Path, command: &[String], environment: &BTreeMap<String, String>) -> Result<(), AgentRefusal> {
    write_file(file, launcher_text(command, environment).as_bytes())?;
    let mode = fs::metadata(file)
        .map_err(|error| write_failure(format!("cannot read {}: {error}", file.display())))?
        .permissions()
        .mode();
    fs::set_permissions(file, fs::Permissions::from_mode(mode | 0o100))
        .map_err(|error| write_failure(format!("cannot make {} executable: {error}", file.display())))
}

/// The text of the launcher that [`write_launcher`] writes for `command` and `environment`.
fn launcher_text(command: &[String], environment: &BTreeMap<String, String>) -> String {
    let quoted: Vec<String> = command.iter().map(|argument| shell_quote(argument)).collect();
    let exports: String = environment
        .iter()
        .map(|(name, value)| format!("export {name}={}\n", shell_quote(value)))
        .collect();
    format!("#!/bin/sh\n{exports}exec {} \"$@\"\n", quoted.join(" "))
}

/// `text` as one word of a POSIX shell: in single quotes, with each single quote of it closed, quoted and reopened.
pub(super) fn shell_quote(text: &str) -> String {
    format!("'{}'", text.replace('\'', "'\"'\"'"))
}

/// The real path of `path`, as the IDE resolves it.
#[expect(
    clippy::disallowed_methods,
    reason = "the guest agent runs on Linux and macOS only, and the trusted paths name the real path that the IDE resolves"
)]
pub(super) fn real_path(path: &Path) -> Result<PathBuf, AgentRefusal> {
    fs::canonicalize(path).map_err(|error| write_failure(format!("cannot resolve {}: {error}", path.display())))
}

fn json_document(value: &impl Serialize) -> Result<Vec<u8>, AgentRefusal> {
    let mut bytes = serde_json::to_vec_pretty(value).map_err(|error| write_failure(format!("cannot write a context document: {error}")))?;
    bytes.push(b'\n');
    Ok(bytes)
}

fn json_string(text: &str) -> String {
    serde_json::Value::from(text).to_string()
}

pub(super) fn toml_string(text: &str) -> String {
    format!("\"{}\"", text.replace('\\', "\\\\").replace('"', "\\\""))
}

fn xml_attribute(text: &str) -> String {
    text.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
}

pub(super) fn create_dirs(directory: &Path) -> Result<(), AgentRefusal> {
    fs::create_dir_all(directory).map_err(|error| write_failure(format!("cannot create {}: {error}", directory.display())))
}

/// Creates `directory` readable only by this account, and takes that access from an existing one.
fn create_private_dir(directory: &Path) -> Result<(), AgentRefusal> {
    fs::DirBuilder::new()
        .recursive(true)
        .mode(0o700)
        .create(directory)
        .and_then(|()| fs::set_permissions(directory, fs::Permissions::from_mode(0o700)))
        .map_err(|error| write_failure(format!("cannot create {}: {error}", directory.display())))
}

fn write_file(file: &Path, bytes: &[u8]) -> Result<(), AgentRefusal> {
    if let Some(parent) = file.parent() {
        create_dirs(parent)?;
    }
    fs::write(file, bytes).map_err(|error| write_failure(format!("cannot write {}: {error}", file.display())))
}

/// Replaces `file` with a new file that only this account can read, so no earlier mode survives.
pub(super) fn write_private(file: &Path, bytes: &[u8]) -> Result<(), AgentRefusal> {
    remove_file_if_present(file)?;
    OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .open(file)
        .and_then(|mut opened| opened.write_all(bytes))
        .map_err(|error| write_failure(format!("cannot write {}: {error}", file.display())))
}

fn remove_file_if_present(file: &Path) -> Result<(), AgentRefusal> {
    match fs::remove_file(file) {
        Err(error) if error.kind() != io::ErrorKind::NotFound => Err(write_failure(format!("cannot delete {}: {error}", file.display()))),
        _ => Ok(()),
    }
}

fn refused(message: impl Into<String>) -> AgentRefusal {
    AgentRefusal::refused(INPUT_CODE, message)
}

fn write_failure(message: String) -> AgentRefusal {
    AgentRefusal::failure(WRITE_CODE, message)
}
