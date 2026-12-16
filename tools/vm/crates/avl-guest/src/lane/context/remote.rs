//! The remote container of a run in the context of a lane IDE: the file that names it, and the files that let the IDE
//! log into it through SSH.
//!
//! | file | content |
//! | --- | --- |
//! | `config/air-ui-test/remote-ssh/id_ed25519` | the private key that the SSH server of the remote container accepts |
//! | `config/air-ui-test/remote-ssh/known_hosts` | the host key of the remote container at its address |
//! | `config/air-ui-test/remote-ssh/config` | the `ssh` configuration for that address |
//! | `bin/ssh` | the launcher that runs `ssh` with that configuration |
//! | `config/air-ui-test/remote-container.json` | the address and the host name, [`remote_container::FILE`] |
//!
//! The `PATH` of the lane IDE starts with `bin` of its context, so the launcher is the `ssh` of the IDE. The launcher
//! names the configuration with `-F`. So `ssh` reads no file of the home of the account and no configuration of the
//! machine, and the access is the same on a worker and on a build agent.
//!
//! [`apply`] runs before each run, on the context of each IDE of the run. A run with a remote container writes each
//! file whose text changed, and then logs in once through the launcher, as the IDE will. It writes
//! [`remote_container::FILE`] last, so the file names only a remote container that the launcher reached. A login that
//! fails removes that file.
//!
//! A run without a remote container removes [`remote_container::FILE`], so no scenario takes the remote container of an
//! earlier run. It removes the SSH files and the launcher too, and the `ssh` of the IDE is the `ssh` of the machine
//! again. The IDE of an earlier run can still have its project in the remote container, which the marker
//! [`remote_container::DRIVEN_PROJECT_MARKER_FILE`] of the bridge says. The bridge moves the project back in this run,
//! and the connection of the IDE can need the access until then. So that run keeps the SSH files and the launcher, and
//! the next run removes them.

use std::collections::BTreeMap;
use std::fs;
use std::io::{self, Read};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::thread;
use std::time::{Duration, Instant};

use avl_wire::ide::IdePrepared;
use avl_wire::remote_container::{self, RemoteAccess};

use super::{BRIDGE_DIR, create_private_dir, launcher_text, refused, write_failure, write_launcher, write_private};
use crate::reply::{AgentRefusal, AgentRefusalExt};

#[cfg(test)]
mod tests;

/// The refusal code of a remote container that the launcher of a context did not log into.
pub(crate) const UNREACHABLE_CODE: &str = "remote_container_unreachable";

/// The directory of the SSH files below [`BRIDGE_DIR`] of the config directory.
const SSH_DIR: &str = "remote-ssh";

/// The private key of the client below [`SSH_DIR`].
const KEY_FILE: &str = "id_ed25519";

/// The host key of the remote container below [`SSH_DIR`].
const KNOWN_HOSTS_FILE: &str = "known_hosts";

/// The `ssh` configuration below [`SSH_DIR`].
const CONFIG_FILE: &str = "config";

/// The launcher in `bin` of the context: the program that the IDE finds as `ssh`.
const LAUNCHER: &str = "ssh";

/// The `ssh` of the machine, which the launcher runs.
const SSH: &str = "/usr/bin/ssh";

/// How long [`apply`] waits for the first login into the remote container. The SSH server answers within a second of
/// its start.
const LOGIN_BUDGET: Duration = Duration::from_secs(30);

/// The pause between two login attempts.
const LOGIN_PAUSE: Duration = Duration::from_millis(500);

/// The timeout of one login attempt, above the `ConnectTimeout` of its `ssh`.
const LOGIN_TIMEOUT: Duration = Duration::from_secs(15);

/// The pause between two reads of the state of a login process.
const LOGIN_POLL: Duration = Duration::from_millis(20);

/// What [`apply`] did to a context.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Applied {
    /// The context holds what the run asks for already.
    Unchanged,
    /// The context names the remote container of the run now.
    Installed,
    /// The context held files of a remote container, and the run has none.
    Removed,
}

/// A login attempt that failed.
pub(crate) struct FailedLogin {
    /// What `ssh` said, or why the attempt did not run.
    pub said: String,
    /// How long the attempt took. [`apply`] counts it against [`LOGIN_BUDGET`].
    pub took: Duration,
}

/// How [`apply`] logs into the remote container. A test gives its own.
pub(crate) trait Login {
    /// Runs the login `argv` once.
    fn attempt(&mut self, argv: &[String]) -> Result<(), FailedLogin>;

    /// The pause between two attempts.
    fn pause(&mut self, duration: Duration) {
        thread::sleep(duration);
    }
}

/// The login as a process of this machine, which is killed when it does not end within `timeout`.
pub(crate) struct ProcessLogin {
    pub timeout: Duration,
}

impl Default for ProcessLogin {
    fn default() -> Self {
        Self { timeout: LOGIN_TIMEOUT }
    }
}

impl ProcessLogin {
    /// Runs `argv` and answers what it said on stderr when it did not exit 0.
    fn run(&self, argv: &[String]) -> Result<(), String> {
        let Some((program, arguments)) = argv.split_first() else {
            return Err("the login has no command".to_owned());
        };
        let mut child = Command::new(program)
            .args(arguments)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::piped())
            .spawn()
            .map_err(|error| format!("cannot start {program}: {error}"))?;
        let deadline = Instant::now() + self.timeout;
        let status = loop {
            match child.try_wait() {
                Ok(Some(status)) => break status,
                Ok(None) if Instant::now() < deadline => thread::sleep(LOGIN_POLL),
                Ok(None) => {
                    let _ = child.kill();
                    let _ = child.wait();
                    return Err(format!("{program} did not end within {:?}", self.timeout));
                }
                Err(error) => return Err(format!("cannot wait for {program}: {error}")),
            }
        };
        if status.success() {
            return Ok(());
        }
        let mut said = String::new();
        if let Some(mut stderr) = child.stderr.take() {
            let _ = stderr.read_to_string(&mut said);
        }
        Err(format!("{status}: {}", said.trim()))
    }
}

impl Login for ProcessLogin {
    fn attempt(&mut self, argv: &[String]) -> Result<(), FailedLogin> {
        let started = Instant::now();
        self.run(argv).map_err(|said| FailedLogin {
            said,
            took: started.elapsed(),
        })
    }
}

/// Makes the context `paths` name the remote container of `access`, or no remote container when the run has none, and
/// answers what changed. The module documentation states the files and their order.
///
/// A login that does not succeed within [`LOGIN_BUDGET`] is the refusal [`UNREACHABLE_CODE`]. The context then names no
/// remote container.
pub(crate) fn apply(paths: &IdePrepared, access: Option<&RemoteAccess>, login: &mut dyn Login) -> Result<Applied, AgentRefusal> {
    let files = Files::of(paths);
    match access {
        Some(access) => files.install(access, login),
        None => files.remove(),
    }
}

/// The files of a remote container in one context.
struct Files {
    ssh_dir: PathBuf,
    key: PathBuf,
    known_hosts: PathBuf,
    config: PathBuf,
    launcher: PathBuf,
    address: PathBuf,
    /// The marker of the bridge that the project of the IDE is in a remote container.
    driven_project: PathBuf,
}

impl Files {
    fn of(paths: &IdePrepared) -> Self {
        let config_dir = Path::new(&paths.config_dir);
        let ssh_dir = config_dir.join(BRIDGE_DIR).join(SSH_DIR);
        Self {
            key: ssh_dir.join(KEY_FILE),
            known_hosts: ssh_dir.join(KNOWN_HOSTS_FILE),
            config: ssh_dir.join(CONFIG_FILE),
            ssh_dir,
            launcher: Path::new(&paths.bin_dir).join(LAUNCHER),
            address: config_dir.join(remote_container::FILE),
            driven_project: config_dir.join(remote_container::DRIVEN_PROJECT_MARKER_FILE),
        }
    }

    fn install(&self, access: &RemoteAccess, login: &mut dyn Login) -> Result<Applied, AgentRefusal> {
        check(access)?;
        let config = ssh_config(access, &self.key, &self.known_hosts)?;
        let command = [SSH.to_owned(), "-F".to_owned(), self.config.display().to_string()];
        let launcher = launcher_text(&command, &BTreeMap::new());
        let address = access.container().file_text();
        let mut changed = false;
        create_private_dir(&self.ssh_dir)?;
        for (file, text) in [
            (&self.key, access.client_key.as_str()),
            (&self.known_hosts, known_hosts(access).as_str()),
            (&self.config, config.as_str()),
        ] {
            if !holds(file, text) {
                write_private(file, text.as_bytes())?;
                changed = true;
            }
        }
        if !holds(&self.launcher, &launcher) {
            write_launcher(&self.launcher, &command, &BTreeMap::new())?;
            changed = true;
        }
        let named = holds(&self.address, &address);
        if !named {
            // Before the login, so a wait that a kill ends leaves no name of an earlier remote container.
            remove_file(&self.address)?;
        }
        if let Err(refusal) = self.await_login(access, login) {
            // The context names only a remote container that its launcher reached in this run.
            remove_file(&self.address)?;
            return Err(refusal);
        }
        if !named {
            write_private(&self.address, address.as_bytes())?;
            changed = true;
        }
        Ok(if changed { Applied::Installed } else { Applied::Unchanged })
    }

    fn remove(&self) -> Result<Applied, AgentRefusal> {
        let address = remove_file(&self.address)?;
        if self.driven_project.is_file() {
            // The IDE still has its project in the remote container, see the module documentation.
            return Ok(if address { Applied::Removed } else { Applied::Unchanged });
        }
        let launcher = remove_file(&self.launcher)?;
        let ssh_dir = match fs::remove_dir_all(&self.ssh_dir) {
            Ok(()) => true,
            Err(error) if error.kind() == io::ErrorKind::NotFound => false,
            Err(error) => return Err(write_failure(format!("cannot delete {}: {error}", self.ssh_dir.display()))),
        };
        Ok(if address || launcher || ssh_dir {
            Applied::Removed
        } else {
            Applied::Unchanged
        })
    }

    /// Waits until the launcher logs into the remote container with the key of the context, as the lane IDE will. The
    /// refusal names the command and what `ssh` said last, so an operator runs it on the machine of the IDE.
    fn await_login(&self, access: &RemoteAccess, login: &mut dyn Login) -> Result<(), AgentRefusal> {
        let argv = self.login_argv(access);
        let mut waited = Duration::ZERO;
        loop {
            let failed = match login.attempt(&argv) {
                Ok(()) => return Ok(()),
                Err(failed) => failed,
            };
            waited += failed.took;
            if waited >= LOGIN_BUDGET {
                return Err(AgentRefusal::failure(
                    UNREACHABLE_CODE,
                    format!(
                        "the IDE machine did not log into the remote container {} within {} s; `{}` said last: {}",
                        access.host_name,
                        LOGIN_BUDGET.as_secs(),
                        argv.join(" "),
                        failed.said
                    ),
                ));
            }
            login.pause(LOGIN_PAUSE);
            waited += LOGIN_PAUSE;
        }
    }

    /// The login into the remote container through the launcher. `BatchMode` makes a missing key or an unknown host key
    /// a failure and never a prompt. The account and the address have the form that the SSH Eel of the platform gives
    /// them: `-l` for the account, and the address after `--`.
    fn login_argv(&self, access: &RemoteAccess) -> Vec<String> {
        let launcher = self.launcher.display().to_string();
        [
            launcher.as_str(),
            "-o",
            "BatchMode=yes",
            "-o",
            "ConnectTimeout=5",
            "-l",
            access.user.as_str(),
            "--",
            access.host.as_str(),
            "/bin/true",
        ]
        .map(str::to_owned)
        .to_vec()
    }
}

/// Whether `text` is a name of ASCII letters, digits and the symbols of `symbols`, which does not start with `-`. Such
/// a name is one word, no pattern of an `ssh` configuration and no option of an `ssh` command line.
fn is_name(text: &str, symbols: &str) -> bool {
    !text.is_empty()
        && !text.starts_with('-')
        && text
            .chars()
            .all(|symbol| symbol.is_ascii_alphanumeric() || symbols.contains(symbol))
}

/// Refuses an access that the SSH files cannot state: an account that is not a plain name, an address that is not a
/// network address or a host name, a host key that is not `<type> <base64>` on one line, and an empty client key.
fn check(access: &RemoteAccess) -> Result<(), AgentRefusal> {
    let is_word = |text: &str| !text.is_empty() && !text.contains(|symbol: char| symbol.is_whitespace() || symbol.is_control());
    if !is_name(&access.user, "._-") || !is_name(&access.host, ".:-") {
        return Err(refused(format!(
            "the remote container of the run has the account {:?} at the address {:?}; the account must be a plain name, \
             and the address a network address or a host name",
            access.user, access.host
        )));
    }
    if access.host_key.contains(['\n', '\r']) || access.host_key.split(' ').filter(|word| is_word(word)).count() != 2 {
        return Err(refused(format!(
            "the remote container of the run has the host key {:?}, which is not `<type> <base64>`",
            access.host_key
        )));
    }
    if access.client_key.trim().is_empty() {
        return Err(refused("the remote container of the run has an empty client key"));
    }
    Ok(())
}

/// The `known_hosts` file: the host key of the remote container at its address.
fn known_hosts(access: &RemoteAccess) -> String {
    format!("{} {}\n", access.host, access.host_key)
}

/// The `ssh` configuration: the account and the key for the address of the remote container alone. `IdentitiesOnly`
/// keeps `ssh` from the keys of an SSH agent of the machine. `SendEnv` is the line of the configuration of the machine
/// that `-F` replaces, so the remote side keeps the locale of the IDE.
fn ssh_config(access: &RemoteAccess, key: &Path, known_hosts: &Path) -> Result<String, AgentRefusal> {
    Ok(format!(
        "Host {}\n    User {}\n    IdentityFile {}\n    IdentitiesOnly yes\n    UserKnownHostsFile {}\n    SendEnv LANG LC_*\n",
        access.host,
        access.user,
        config_path(key)?,
        config_path(known_hosts)?
    ))
}

/// `path` as the argument of a file keyword of an `ssh` configuration: in double quotes, with each `%` doubled, because
/// `ssh` expands `%` tokens there. `ssh` has no form for a path with a double quote or a line break, and it expands
/// `${` as a variable, so such a path is refused.
fn config_path(path: &Path) -> Result<String, AgentRefusal> {
    let text = path.display().to_string();
    if text.contains(['"', '\n', '\r']) || text.contains("${") {
        return Err(refused(format!(
            "an ssh configuration cannot name the context path {text:?}: it has a double quote, a line break or `${{`"
        )));
    }
    Ok(format!("\"{}\"", text.replace('%', "%%")))
}

/// Whether `file` holds `text` and nothing else.
fn holds(file: &Path, text: &str) -> bool {
    fs::read(file).is_ok_and(|held| held == text.as_bytes())
}

/// Removes `file`, and answers whether it was there.
fn remove_file(file: &Path) -> Result<bool, AgentRefusal> {
    match fs::remove_file(file) {
        Ok(()) => Ok(true),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(false),
        Err(error) => Err(write_failure(format!("cannot delete {}: {error}", file.display()))),
    }
}
