//! The remote container of a run in the context of a lane IDE: the file that names it, the files that let the IDE
//! log into it through SSH, and what the guest agent puts into it.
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
//! [`apply`] runs before each run with a remote container, on the context of each IDE of the run. It writes each file
//! whose text changed, and then logs in once through the launcher, as the IDE will. It writes
//! [`remote_container::FILE`] last, so the file names only a remote container that the launcher reached. A login that
//! fails removes that file.
//!
//! A lane IDE has its project in one place from its launch to its end: in its context, or in the remote container
//! that its context names. [`names`] says whether a context names the remote container of a run, and [`is_remote`]
//! whether it names one at all. The owner of the lane IDE makes the context again when the answer does not fit the
//! run. So no run moves a project between two machines, and no run removes these files from a context.
//!
//! [`Machine`] is the remote container as the machine of the project and of the agent. Its commands run through the
//! launcher of a context, so each of them uses the access that the IDE has. It puts the project of a fresh context,
//! the fake agent, the declared CLI runtimes and the Codex configuration into the remote container, below the home
//! of the account. The machine of the IDE gets a copy of the fake agent only, because a session of the Scratch
//! workspace runs its agent there.

use std::collections::BTreeMap;
use std::fs;
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::thread;
use std::time::{Duration, Instant};

use avl_wire::ide::IdePrepared;
use avl_wire::remote_container::{self, RemoteAccess};

use super::{
    BRIDGE_DIR, CODEX_CONFIG, CliRuntime, create_private_dir, launcher_text, refused, shell_quote, toml_string, write_failure,
    write_launcher, write_private,
};
use crate::lane::package::sha256_hex;
use crate::reply::{AgentRefusal, AgentRefusalExt};

mod tar;
#[cfg(test)]
pub(crate) mod testing;
#[cfg(test)]
mod tests;

/// The refusal code of a remote container that the launcher of a context did not log into.
pub(crate) const UNREACHABLE_CODE: &str = "remote_container_unreachable";

/// The refusal code of a command of the guest agent that failed in the remote container.
pub(crate) const COMMAND_CODE: &str = "remote_container_command";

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

/// The pause between two reads of the state of a process of the launcher.
const PROCESS_POLL: Duration = Duration::from_millis(20);

/// The timeout of one command of the guest agent in the remote container. The longest one sends the fake agent.
const COMMAND_TIMEOUT: Duration = Duration::from_mins(2);

/// The exit code of `ssh` itself: it did not connect, or it did not log in. A command of the remote container that
/// exits with it reads as that.
const SSH_FAILED: i32 = 255;

/// What [`apply`] did to a context.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Applied {
    /// The context holds what the run asks for already.
    Unchanged,
    /// The context names the remote container of the run now.
    Installed,
}

/// A run of the launcher that failed.
pub(crate) struct Failed {
    /// What the command said on its standard error, or why it did not run.
    pub said: String,
    /// The exit code of the command. `None` for a command that did not run, that a signal ended, or that did not end
    /// in time.
    pub exit: Option<i32>,
    /// How long the run took. [`apply`] counts it against [`LOGIN_BUDGET`].
    pub took: Duration,
}

/// How the guest agent runs the launcher of a context. A test gives its own.
pub(crate) trait Ssh {
    /// Runs `argv` once with `input` on its standard input, and ends it when it takes longer than `timeout`.
    fn attempt(&mut self, argv: &[String], input: &[u8], timeout: Duration) -> Result<(), Failed>;

    /// The pause between two attempts.
    fn pause(&mut self, duration: Duration) {
        thread::sleep(duration);
    }
}

/// The launcher as a process of this machine.
pub(crate) struct ProcessSsh;

impl ProcessSsh {
    /// Runs `argv` with `input` on its standard input, and answers its exit code and what it said on stderr when it
    /// did not exit 0. A process that does not end within `timeout` is killed.
    fn run(argv: &[String], input: &[u8], timeout: Duration) -> Result<(), (Option<i32>, String)> {
        let Some((program, arguments)) = argv.split_first() else {
            return Err((None, "the launcher has no command".to_owned()));
        };
        let mut child = Command::new(program)
            .args(arguments)
            .stdin(if input.is_empty() { Stdio::null() } else { Stdio::piped() })
            .stdout(Stdio::null())
            .stderr(Stdio::piped())
            .spawn()
            .map_err(|error| (None, format!("cannot start {program}: {error}")))?;
        let stdin = child.stdin.take();
        let deadline = Instant::now() + timeout;
        // The writer is a thread of its own, so a process that reads no input still ends at the timeout. A process
        // that ends before it read every byte closes the pipe, and the write then fails and ends the thread.
        let status = thread::scope(|scope| {
            if let Some(mut stdin) = stdin {
                scope.spawn(move || {
                    let _ = stdin.write_all(input);
                });
            }
            loop {
                match child.try_wait() {
                    Ok(Some(status)) => break Ok(status),
                    Ok(None) if Instant::now() < deadline => thread::sleep(PROCESS_POLL),
                    Ok(None) => {
                        let _ = child.kill();
                        let _ = child.wait();
                        break Err((None, format!("{program} did not end within {timeout:?}")));
                    }
                    Err(error) => break Err((None, format!("cannot wait for {program}: {error}"))),
                }
            }
        })?;
        if status.success() {
            return Ok(());
        }
        let mut said = String::new();
        if let Some(mut stderr) = child.stderr.take() {
            let _ = stderr.read_to_string(&mut said);
        }
        Err((status.code(), format!("{status}: {}", said.trim())))
    }
}

impl Ssh for ProcessSsh {
    fn attempt(&mut self, argv: &[String], input: &[u8], timeout: Duration) -> Result<(), Failed> {
        let started = Instant::now();
        Self::run(argv, input, timeout).map_err(|(exit, said)| Failed {
            said,
            exit,
            took: started.elapsed(),
        })
    }
}

/// Makes the context `paths` name the remote container of `access`, and answers what changed. The module
/// documentation states the files and their order.
///
/// A login that does not succeed within [`LOGIN_BUDGET`] is the refusal [`UNREACHABLE_CODE`]. The context then names no
/// remote container.
pub(crate) fn apply(paths: &IdePrepared, access: &RemoteAccess, ssh: &mut dyn Ssh) -> Result<Applied, AgentRefusal> {
    Files::of(paths).install(access, ssh)
}

/// Whether the context `paths` names the remote container of `access`: it holds each file of the access with the text
/// that [`apply`] writes for it. A remote container that was made again has other keys, and one that started again
/// can have another address, so the context of an earlier one does not name it.
pub(crate) fn names(paths: &IdePrepared, access: &RemoteAccess) -> bool {
    Files::of(paths).hold(access)
}

/// Whether the context `paths` holds a file of a remote container, so its IDE has or had its project in one.
pub(crate) fn is_remote(paths: &IdePrepared) -> bool {
    let files = Files::of(paths);
    files.address.exists() || files.launcher.exists() || files.ssh_dir.exists()
}

/// The remote container of a run as the machine of the project and of the agent of one lane IDE. Each command runs
/// through the launcher of the context of that IDE.
pub(crate) struct Machine<'a> {
    launcher: PathBuf,
    access: &'a RemoteAccess,
    ssh: &'a mut dyn Ssh,
}

impl<'a> Machine<'a> {
    /// The remote container of `access` for the IDE of the context `paths`, which names it already.
    pub(crate) fn of(paths: &IdePrepared, access: &'a RemoteAccess, ssh: &'a mut dyn Ssh) -> Self {
        Self {
            launcher: Files::of(paths).launcher,
            access,
            ssh,
        }
    }

    /// How the machine of the IDE reaches this machine.
    pub(crate) const fn access(&self) -> &'a RemoteAccess {
        self.access
    }

    /// Runs the shell script `script` in the remote container, with `input` on its standard input. `what` says what
    /// the script does, for the refusal [`COMMAND_CODE`] of a script that fails.
    pub(crate) fn run(&mut self, what: &str, script: &str, input: &[u8]) -> Result<(), AgentRefusal> {
        let argv = command_argv(&self.launcher, self.access, script);
        self.ssh
            .attempt(&argv, input, COMMAND_TIMEOUT)
            .map_err(|failed| self.failure(what, &failed))
    }

    /// Whether the shell script `test` exits 0 in the remote container. An exit of 1 is `false`. Each other failure is
    /// the refusal [`COMMAND_CODE`], and `what` says there what the script tests.
    pub(crate) fn test(&mut self, what: &str, test: &str) -> Result<bool, AgentRefusal> {
        let argv = command_argv(&self.launcher, self.access, test);
        match self.ssh.attempt(&argv, &[], COMMAND_TIMEOUT) {
            Ok(()) => Ok(true),
            Err(failed) if failed.exit == Some(1) => Ok(false),
            Err(failed) => Err(self.failure(what, &failed)),
        }
    }

    fn failure(&self, what: &str, failed: &Failed) -> AgentRefusal {
        let cause = if failed.exit == Some(SSH_FAILED) {
            "the launcher of the context did not log into it"
        } else {
            "the command failed in it"
        };
        AgentRefusal::failure(
            COMMAND_CODE,
            format!(
                "the guest agent cannot {what} in the remote container {}: {cause}: {}",
                self.access.host_name, failed.said
            ),
        )
    }

    /// Unpacks the zip archive `archive` into the directory `root` of the remote container, and answers the project
    /// directory `root/archive_root`. An earlier `root` goes first, so the project is the one of the archive.
    ///
    /// The archive goes as one `tar` stream into a staging directory beside `root`, which is renamed onto `root`. So a
    /// killed unpack leaves no half project that a later run takes for a whole one. The remote container needs no
    /// program but `tar`, which its base image has. The stream states no modification time, so `-m` gives each file
    /// the time of the unpack.
    pub(crate) fn unpack_project(&mut self, archive: &Path, archive_root: &str, root: &str) -> Result<String, AgentRefusal> {
        let stream =
            tar::of_zip(archive).map_err(|error| refused(format!("cannot read the project archive {}: {error}", archive.display())))?;
        let staging = format!("{root}.staging");
        let (quoted_root, quoted_staging) = (shell_quote(root), shell_quote(&staging));
        self.run(
            &format!("unpack the project into {root}"),
            &format!(
                "set -e; rm -rf {quoted_root} {quoted_staging}; mkdir -p {quoted_staging}; tar -x -m -f - -C {quoted_staging}; \
                 mv {quoted_staging} {quoted_root}"
            ),
            &stream,
        )?;
        let archive_root = archive_root.trim_end_matches('/');
        let project_dir = if archive_root.is_empty() {
            root.to_owned()
        } else {
            format!("{root}/{archive_root}")
        };
        let has_entries = format!("[ -n \"$(ls -A {} 2>/dev/null)\" ]", shell_quote(&project_dir));
        if !self.test(&format!("read the project directory {project_dir}"), &has_entries)? {
            return Err(refused(format!(
                "the project archive {} holds no directory {archive_root:?} with files",
                archive.display()
            )));
        }
        Ok(project_dir)
    }

    /// Makes the file `copy` of the remote container hold the bytes of the file `input` of this machine, with the
    /// mode `mode`, and answers whether it replaced the file. `what` names the input in a refusal.
    ///
    /// The bytes go into a file beside `copy`, which is renamed onto it. So a process that still runs the old file
    /// keeps it, and the next process runs the new one.
    pub(crate) fn replace_copy(&mut self, input: &Path, copy: &str, mode: u32, what: &str) -> Result<bool, AgentRefusal> {
        let bytes = fs::read(input).map_err(|error| write_failure(format!("cannot read {what} {}: {error}", input.display())))?;
        self.replace_bytes(&bytes, copy, mode, what)
    }

    /// Makes the file `copy` of the remote container hold `bytes`, with the mode `mode`, and answers whether it
    /// replaced the file, as [`Machine::replace_copy`] does for the bytes of a file.
    fn replace_bytes(&mut self, bytes: &[u8], copy: &str, mode: u32, what: &str) -> Result<bool, AgentRefusal> {
        let quoted = shell_quote(copy);
        let same = format!(
            "[ \"$(sha256sum {quoted} 2>/dev/null | cut -d ' ' -f 1)\" = {} ]",
            sha256_hex(bytes)
        );
        if self.test(&format!("read the copy {copy} of {what}"), &same)? {
            return Ok(false);
        }
        let staged = shell_quote(&format!("{copy}.staged"));
        let parent = shell_quote(copy.rsplit_once('/').map_or(".", |(parent, _)| parent));
        self.run(
            &format!("replace {copy} with {what}"),
            &format!("set -e; mkdir -p {parent}; cat > {staged}; chmod {mode:o} {staged}; mv -f {staged} {quoted}"),
            bytes,
        )?;
        Ok(true)
    }

    /// Puts the CLI runtime `runtime` into the remote container, with its launcher on the `PATH` of a login shell of
    /// the account, and answers whether it sent the files of the runtime.
    ///
    /// The copy is the package of the runtime, or the store that holds the package ([`package_tree`]), and its
    /// interpreter when it has one. Its directory is
    /// [`CLI_DIR`]`/<name>/<identity>` below the home of the account, so a copy that exists holds the files of
    /// that identity, and a run that changed nothing sends nothing. The entry of the launcher tells that the copy
    /// exists, so a copy that an earlier layout of this program made is replaced. The copy of another identity of the
    /// runtime goes first. The files go as one `tar` stream into a staging directory, which is renamed, as the project
    /// does.
    ///
    /// The launcher is [`LAUNCHER_DIR`]`/<name>` below that home. The `.profile` of the account puts that directory
    /// on the `PATH` of a login shell when it exists, and the IDE reads the environment of a login shell. The
    /// directory [`CLI_DIR`] is not on that `PATH`.
    pub(crate) fn place_runtime(&mut self, runtime: &CliRuntime) -> Result<bool, AgentRefusal> {
        let home = self.access.home();
        let name = &runtime.name;
        let identity = runtime.identity.get(..IDENTITY_LENGTH).unwrap_or(&runtime.identity);
        let copies = format!("{home}/{CLI_DIR}/{name}");
        let root = format!("{copies}/{identity}");
        let interpreter = match runtime.command.as_slice() {
            [interpreter, _entry] => Some(Path::new(interpreter)),
            _ => None,
        };
        let what = format!("the CLI runtime '{name}'");
        let (tree, package) = package_tree(&runtime.package);
        let package = package
            .to_str()
            .ok_or_else(|| refused(format!("the path of the package of {what} is not UTF-8")))?;
        let mut sources = vec![tar::Source { name: PACKAGE, path: tree }];
        let mut command = Vec::new();
        if let Some(path) = interpreter {
            sources.push(tar::Source { name: INTERPRETER, path });
            command.push(format!("{root}/{INTERPRETER}"));
        }
        let entry = if package.is_empty() {
            format!("{root}/{PACKAGE}/{}", runtime.entry)
        } else {
            format!("{root}/{PACKAGE}/{package}/{}", runtime.entry)
        };
        let sent = !self.test(
            &format!("read the copy {root} of {what}"),
            &format!("[ -e {} ]", shell_quote(&entry)),
        )?;
        command.push(entry);
        if sent {
            let stream = tar::of_files(&sources).map_err(|error| refused(format!("cannot read {what}: {error}")))?;
            let staging = shell_quote(&format!("{copies}.staging"));
            let (copies, root) = (shell_quote(&copies), shell_quote(&root));
            self.run(
                &format!("unpack {what}"),
                &format!(
                    "set -e; rm -rf {copies} {staging}; mkdir -p {staging}; tar -x -m -f - -C {staging}; mkdir -p {copies}; \
                     mv {staging} {root}"
                ),
                &stream,
            )?;
        }
        let launcher = launcher_text(&command, &BTreeMap::new());
        self.replace_bytes(
            launcher.as_bytes(),
            &format!("{home}/{LAUNCHER_DIR}/{name}"),
            0o755,
            &format!("the launcher of {what}"),
        )?;
        Ok(sent)
    }

    /// Writes the Codex configuration of the remote container: `config`, and then the trust of each project that a
    /// context put into this remote container, of which `project` is one.
    ///
    /// The contexts of a run have one home in the remote container, and each of them has a project of its own there.
    /// So the configuration trusts each of these projects, and an IDE that runs again after the IDE of another
    /// context still finds its project trusted. Each project has one part file below [`CODEX_TRUST_DIR`], which its
    /// path names, and the configuration ends with the parts. The configuration replaces the earlier one by a rename.
    pub(crate) fn write_codex_config(&mut self, project: &str, config: &str) -> Result<(), AgentRefusal> {
        let home = self.access.home();
        let file = format!("{home}/{CODEX_CONFIG}");
        let directory = shell_quote(file.rsplit_once('/').map_or(".", |(directory, _)| directory));
        let parts = shell_quote(&format!("{home}/{CODEX_TRUST_DIR}"));
        let part = shell_quote(&format!(
            "{home}/{CODEX_TRUST_DIR}/{}.toml",
            &sha256_hex(project.as_bytes())[..IDENTITY_LENGTH]
        ));
        let trust = shell_quote(&format!("\n[projects.{}]\ntrust_level = \"trusted\"\n", toml_string(project)));
        let (staged, file) = (shell_quote(&format!("{file}.staged")), shell_quote(&file));
        self.run(
            "write the Codex configuration",
            &format!(
                "set -e; mkdir -p {parts} {directory}; printf '%s' {trust} > {part}; cat - {parts}/*.toml > {staged}; \
                 mv -f {staged} {file}"
            ),
            config.as_bytes(),
        )
    }
}

/// The directory of the trust parts of the Codex configuration, below the home of the account of the remote
/// container: one file for each project that a context put there.
pub(crate) const CODEX_TRUST_DIR: &str = ".air-lane/codex-trust";

/// The directory of the copies of the CLI runtimes, below the home of the account of the remote container.
pub(crate) const CLI_DIR: &str = ".air-lane/cli";

/// The directory of the launchers of the CLI runtimes, below that home.
pub(crate) const LAUNCHER_DIR: &str = ".local/bin";

/// The names of the package, or of its store, and of the interpreter of a CLI runtime in its copy.
const PACKAGE: &str = "package";
const INTERPRETER: &str = "interpreter";

/// The name of the directory of a store of packages.
const PACKAGE_STORE: &str = "node_modules";

/// The directory that the copy of the package `package` of a CLI runtime holds, and the path of the package below it.
///
/// A package of a store needs the store. The dependencies of a package are links beside it, and Node resolves an
/// import from the real path of the file that imports. So the directory is the outermost [`PACKAGE_STORE`] on the path
/// of the package. A package of no store is the directory itself.
fn package_tree(package: &Path) -> (&Path, &Path) {
    let store = package
        .ancestors()
        .filter(|directory| directory.file_name().is_some_and(|name| name == PACKAGE_STORE))
        .last();
    match store.and_then(|store| package.strip_prefix(store).ok().map(|below| (store, below))) {
        Some(found) => found,
        None => (package, Path::new("")),
    }
}

/// How many letters of the identity of a CLI runtime name its copy.
const IDENTITY_LENGTH: usize = 16;

/// The command line of the launcher `launcher` that runs `command` in the remote container of `access`. `BatchMode`
/// makes a missing key or an unknown host key a failure and never a prompt. The account and the address have the form
/// that the SSH Eel of the platform gives them: `-l` for the account, and the address after `--`.
fn command_argv(launcher: &Path, access: &RemoteAccess, command: &str) -> Vec<String> {
    let launcher = launcher.display().to_string();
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
        command,
    ]
    .map(str::to_owned)
    .to_vec()
}

/// The files of a remote container in one context.
struct Files {
    ssh_dir: PathBuf,
    key: PathBuf,
    known_hosts: PathBuf,
    config: PathBuf,
    launcher: PathBuf,
    address: PathBuf,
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
        }
    }

    /// Whether the files hold the texts of `access`, as [`Files::install`] writes them.
    fn hold(&self, access: &RemoteAccess) -> bool {
        let Ok(config) = check(access).and_then(|()| ssh_config(access, &self.key, &self.known_hosts)) else {
            return false;
        };
        let command = [SSH.to_owned(), "-F".to_owned(), self.config.display().to_string()];
        [
            (&self.key, access.client_key.as_str()),
            (&self.known_hosts, known_hosts(access).as_str()),
            (&self.config, config.as_str()),
            (&self.launcher, launcher_text(&command, &BTreeMap::new()).as_str()),
            (&self.address, access.container().file_text().as_str()),
        ]
        .into_iter()
        .all(|(file, text)| holds(file, text))
    }

    fn install(&self, access: &RemoteAccess, ssh: &mut dyn Ssh) -> Result<Applied, AgentRefusal> {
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
        if let Err(refusal) = self.await_login(access, ssh) {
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

    /// Waits until the launcher logs into the remote container with the key of the context, as the lane IDE will. The
    /// refusal names the command and what `ssh` said last, so an operator runs it on the machine of the IDE.
    fn await_login(&self, access: &RemoteAccess, ssh: &mut dyn Ssh) -> Result<(), AgentRefusal> {
        let argv = command_argv(&self.launcher, access, "/bin/true");
        let mut waited = Duration::ZERO;
        loop {
            let failed = match ssh.attempt(&argv, &[], LOGIN_TIMEOUT) {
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
            ssh.pause(LOGIN_PAUSE);
            waited += LOGIN_PAUSE;
        }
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
