use std::fs;
use std::os::unix::fs::PermissionsExt;
use std::path::Path;
use std::process::Command;
use std::time::Duration;

use avl_wire::ide::IdePrepared;
use avl_wire::remote_container::RemoteAccess;
use pretty_assertions::assert_eq;

use super::*;
use crate::lane::context::{INPUT_CODE, TOKEN_FILE};

const CLIENT_KEY: &str = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAAclient\n-----END OPENSSH PRIVATE KEY-----\n";

/// A context below a new temporary directory, in the directory `name`.
struct Context {
    _root: tempfile::TempDir,
    paths: IdePrepared,
    files: Files,
}

fn context_in(name: &str) -> Context {
    let root = tempfile::tempdir().unwrap();
    let context = root.path().join(name);
    let child = |name: &str| context.join(name).display().to_string();
    let paths = IdePrepared {
        context_dir: context.display().to_string(),
        config_dir: child("config"),
        system_dir: child("system"),
        plugins_dir: child("plugins"),
        project_dir: child("project"),
        home_dir: child("home"),
        bin_dir: child("bin"),
    };
    Context {
        files: Files::of(&paths),
        paths,
        _root: root,
    }
}

fn access(host: &str) -> RemoteAccess {
    RemoteAccess {
        user: "agent".to_owned(),
        host: host.to_owned(),
        host_name: "air-docker-1-remote".to_owned(),
        host_key: "ssh-ed25519 AAAAhost".to_owned(),
        client_key: CLIENT_KEY.to_owned(),
    }
}

/// A login that answers from `answer`, and keeps each command line and each pause.
struct Scripted<F: FnMut() -> Result<(), String>> {
    answer: F,
    attempts: Vec<String>,
    paused: Vec<Duration>,
}

impl<F: FnMut() -> Result<(), String>> Scripted<F> {
    fn new(answer: F) -> Self {
        Self {
            answer,
            attempts: Vec::new(),
            paused: Vec::new(),
        }
    }
}

impl<F: FnMut() -> Result<(), String>> Login for Scripted<F> {
    /// A failed attempt takes no time, so the pauses alone spend the budget.
    fn attempt(&mut self, argv: &[String]) -> Result<(), FailedLogin> {
        self.attempts.push(argv.join(" "));
        (self.answer)().map_err(|said| FailedLogin {
            said,
            took: Duration::ZERO,
        })
    }

    fn pause(&mut self, duration: Duration) {
        self.paused.push(duration);
    }
}

fn mode(file: &Path) -> u32 {
    fs::metadata(file).unwrap().permissions().mode() & 0o777
}

fn text(file: &Path) -> String {
    fs::read_to_string(file).unwrap()
}

// The access files are in the context before the login, and the name of the remote container comes after it. The same
// access again writes no file, and it still proves the login.
#[test]
fn a_run_with_a_remote_container_writes_the_access_and_names_the_container_after_the_login() {
    let context = context_in("lane");
    let files = &context.files;
    let mut login = Scripted::new(|| {
        assert!(files.key.is_file() && files.known_hosts.is_file() && files.config.is_file() && files.launcher.is_file());
        assert!(!files.address.exists(), "the context names the remote container before the login");
        Ok(())
    });
    assert_eq!(
        apply(&context.paths, Some(&access("172.17.0.3")), &mut login).unwrap(),
        Applied::Installed
    );

    let directory = files.ssh_dir.display();
    assert_eq!((text(&files.key), mode(&files.key)), (CLIENT_KEY.to_owned(), 0o600));
    assert_eq!(text(&files.known_hosts), "172.17.0.3 ssh-ed25519 AAAAhost\n");
    assert_eq!(
        text(&files.config),
        format!(
            "Host 172.17.0.3\n    User agent\n    IdentityFile \"{directory}/id_ed25519\"\n    IdentitiesOnly yes\n    \
             UserKnownHostsFile \"{directory}/known_hosts\"\n    SendEnv LANG LC_*\n"
        )
    );
    assert_eq!(mode(&files.ssh_dir), 0o700);
    assert_eq!(
        text(&files.launcher),
        format!("#!/bin/sh\nexec '/usr/bin/ssh' '-F' '{directory}/config' \"$@\"\n")
    );
    assert_eq!(mode(&files.launcher) & 0o100, 0o100);
    assert_eq!(
        text(&files.address),
        "{\"address\":\"agent@172.17.0.3\",\"hostName\":\"air-docker-1-remote\"}\n"
    );
    assert_eq!(
        files.address,
        Path::new(&context.paths.config_dir).join("air-ui-test/remote-container.json")
    );
    let line = format!(
        "{} -o BatchMode=yes -o ConnectTimeout=5 -l agent -- 172.17.0.3 /bin/true",
        files.launcher.display()
    );
    assert_eq!(login.attempts, std::slice::from_ref(&line));

    let mut again = Scripted::new(|| Ok(()));
    assert_eq!(
        apply(&context.paths, Some(&access("172.17.0.3")), &mut again).unwrap(),
        Applied::Unchanged
    );
    assert_eq!(again.attempts, [line]);
}

// The engine gives the remote container a new address at each start. The access files follow it before the login. A
// login that never succeeds is a refusal that says what `ssh` said, and the context names no remote container then.
#[test]
fn a_login_that_never_succeeds_is_refused_and_the_context_names_no_container() {
    let context = context_in("lane");
    let files = &context.files;
    apply(&context.paths, Some(&access("172.17.0.3")), &mut Scripted::new(|| Ok(()))).unwrap();

    let mut refused = Scripted::new(|| Err("exit status: 255: ssh: connect to host 172.17.0.4 port 22: Connection refused".to_owned()));
    let refusal = apply(&context.paths, Some(&access("172.17.0.4")), &mut refused).unwrap_err();
    assert_eq!(refusal.code, UNREACHABLE_CODE);
    assert_eq!(
        refusal.message,
        format!(
            "the IDE machine did not log into the remote container air-docker-1-remote within 30 s; `{} -o BatchMode=yes -o \
             ConnectTimeout=5 -l agent -- 172.17.0.4 /bin/true` said last: exit status: 255: ssh: connect to host 172.17.0.4 \
             port 22: Connection refused",
            files.launcher.display()
        )
    );
    // Sixty pauses of half a second are the budget, and the attempt after the last one ends the wait.
    assert_eq!(refused.paused, vec![LOGIN_PAUSE; 60]);
    assert_eq!(refused.attempts.len(), 61);
    assert_eq!(text(&files.known_hosts), "172.17.0.4 ssh-ed25519 AAAAhost\n");
    assert!(!files.address.exists(), "the context names a remote container that nothing reached");

    let mut late = 0;
    let mut slow = Scripted::new(|| {
        late += 1;
        if late < 3 { Err("not yet".to_owned()) } else { Ok(()) }
    });
    assert_eq!(
        apply(&context.paths, Some(&access("172.17.0.4")), &mut slow).unwrap(),
        Applied::Installed
    );
    assert_eq!(slow.paused.len(), 2);
    assert_eq!(
        text(&files.address),
        "{\"address\":\"agent@172.17.0.4\",\"hostName\":\"air-docker-1-remote\"}\n"
    );

    // The same remote container again, and it does not answer: the name of the earlier run goes too.
    let mut down = Scripted::new(|| Err("exit status: 255".to_owned()));
    let refusal = apply(&context.paths, Some(&access("172.17.0.4")), &mut down).unwrap_err();
    assert_eq!(refusal.code, UNREACHABLE_CODE);
    assert!(
        !files.address.exists(),
        "the context names a remote container that this run did not reach"
    );
}

// The budget counts the time of each failed attempt, so slow attempts end the wait after fewer of them.
#[test]
fn the_time_of_a_failed_attempt_counts_against_the_budget() {
    struct Slow(usize);
    impl Login for Slow {
        fn attempt(&mut self, _argv: &[String]) -> Result<(), FailedLogin> {
            self.0 += 1;
            Err(FailedLogin {
                said: "timed out".to_owned(),
                took: LOGIN_TIMEOUT,
            })
        }

        fn pause(&mut self, _duration: Duration) {}
    }
    let context = context_in("lane");
    let mut login = Slow(0);
    let refusal = apply(&context.paths, Some(&access("172.17.0.3")), &mut login).unwrap_err();
    assert_eq!(refusal.code, UNREACHABLE_CODE);
    // 15 s, a pause, and 15 s more reach the budget of 30 s.
    assert_eq!(login.0, 2);
}

// The process login answers the exit of the command with what it said on stderr, and it kills a command that does not
// end in time.
#[test]
fn the_process_login_answers_the_exit_and_the_stderr_of_the_command_and_kills_a_slow_one() {
    let shell = |script: &str| ["/bin/sh", "-c", script].map(str::to_owned);
    let mut login = ProcessLogin::default();
    assert!(login.attempt(&shell("exit 0")).is_ok());
    let failed = login
        .attempt(&shell("echo 'Permission denied (publickey).' >&2; exit 255"))
        .unwrap_err();
    assert_eq!(failed.said, "exit status: 255: Permission denied (publickey).");
    let failed = login.attempt(&["/nonexistent/ssh".to_owned()]).unwrap_err();
    assert!(failed.said.starts_with("cannot start /nonexistent/ssh: "), "{}", failed.said);
    assert_eq!(login.attempt(&[]).unwrap_err().said, "the login has no command");

    let mut quick = ProcessLogin {
        timeout: Duration::from_millis(100),
    };
    let failed = quick.attempt(&shell("exec sleep 30")).unwrap_err();
    assert_eq!(failed.said, "/bin/sh did not end within 100ms");
    assert!(
        failed.took >= quick.timeout && failed.took < Duration::from_secs(20),
        "{:?}",
        failed.took
    );
}

// A run without a remote container removes the name and the access of an earlier run, and no other file of the bridge.
// It logs in nowhere.
#[test]
fn a_run_without_a_remote_container_removes_the_access_and_keeps_the_other_bridge_files() {
    let context = context_in("lane");
    let files = &context.files;
    let mut login = Scripted::new(|| Ok(()));
    assert_eq!(apply(&context.paths, None, &mut login).unwrap(), Applied::Unchanged);

    apply(&context.paths, Some(&access("172.17.0.3")), &mut login).unwrap();
    let token = files.ssh_dir.with_file_name(TOKEN_FILE);
    fs::write(&token, "token").unwrap();
    let attempts = login.attempts.len();

    assert_eq!(apply(&context.paths, None, &mut login).unwrap(), Applied::Removed);
    assert!(!files.address.exists() && !files.launcher.exists() && !files.ssh_dir.exists());
    assert_eq!(text(&token), "token");
    assert_eq!(apply(&context.paths, None, &mut login).unwrap(), Applied::Unchanged);
    assert_eq!(login.attempts.len(), attempts);
}

// The IDE of an earlier run can still have its project in the remote container, which the marker of the bridge says.
// A run without a remote container then removes the name alone, so the connection of the IDE keeps its access while
// the bridge moves the project back. The run after it removes the rest.
#[test]
fn a_run_without_a_remote_container_keeps_the_access_while_the_project_of_the_ide_is_remote() {
    let context = context_in("lane");
    let files = &context.files;
    let mut login = Scripted::new(|| Ok(()));
    apply(&context.paths, Some(&access("172.17.0.3")), &mut login).unwrap();
    fs::write(&files.driven_project, "{}").unwrap();

    assert_eq!(apply(&context.paths, None, &mut login).unwrap(), Applied::Removed);
    assert!(!files.address.exists());
    assert!(files.launcher.is_file() && files.key.is_file() && files.known_hosts.is_file() && files.config.is_file());
    assert_eq!(apply(&context.paths, None, &mut login).unwrap(), Applied::Unchanged);

    fs::remove_file(&files.driven_project).unwrap();
    assert_eq!(apply(&context.paths, None, &mut login).unwrap(), Applied::Removed);
    assert!(!files.launcher.exists() && !files.ssh_dir.exists());
}

#[test]
fn a_path_of_the_configuration_is_quoted_and_a_path_that_ssh_cannot_read_is_refused() {
    assert_eq!(
        config_path(Path::new("/data/with space/100%/id_ed25519")).unwrap(),
        "\"/data/with space/100%%/id_ed25519\""
    );
    for path in ["/data/a\"b/key", "/data/a\nb/key", "/data/${HOME}/key"] {
        let refusal = config_path(Path::new(path)).unwrap_err();
        assert_eq!(refusal.code, INPUT_CODE, "{path:?}");
    }
}

// An access that would change the meaning of an SSH file is refused before a file is written.
#[test]
fn an_access_that_the_ssh_files_cannot_state_is_refused() {
    let context = context_in("lane");
    let changed = |change: &dyn Fn(&mut RemoteAccess)| {
        let mut access = access("172.17.0.3");
        change(&mut access);
        access
    };
    for access in [
        changed(&|access| access.host = "172.17.0.3 *".to_owned()),
        changed(&|access| access.host = String::new()),
        // A pattern of the configuration and of `known_hosts`.
        changed(&|access| access.host = "*".to_owned()),
        changed(&|access| access.host = "172.17.0.?".to_owned()),
        // An option of the `ssh` command line.
        changed(&|access| access.host = "-oProxyCommand=x".to_owned()),
        changed(&|access| access.user = "-oProxyCommand=x".to_owned()),
        changed(&|access| access.user = "agent\n    ProxyCommand x".to_owned()),
        changed(&|access| access.user = "agent@other".to_owned()),
        changed(&|access| access.host_key = "ssh-ed25519".to_owned()),
        changed(&|access| access.host_key = "ssh-ed25519 AAAA\n* ssh-ed25519 BBBB".to_owned()),
        changed(&|access| access.client_key = " \n".to_owned()),
    ] {
        let mut login = Scripted::new(|| Ok(()));
        let refusal = apply(&context.paths, Some(&access), &mut login).unwrap_err();
        assert_eq!(refusal.code, INPUT_CODE, "{access:?}");
        assert_eq!(login.attempts, Vec::<String>::new());
        assert!(!context.files.ssh_dir.exists(), "{access:?}");
    }
}

// The `ssh` of the machine reads the configuration through the launcher as the writer means it, also in a context
// whose path has a space. `ssh -G` prints the configuration of a host and connects to nothing. A machine without a
// usable `ssh` proves nothing here.
#[test]
fn the_ssh_of_the_machine_reads_the_configuration_through_the_launcher() {
    let usable = Command::new(SSH)
        .args(["-G", "localhost"])
        .output()
        .is_ok_and(|output| output.status.success());
    if !usable {
        eprintln!("skipped: {SSH} -G does not run on this machine");
        return;
    }
    let context = context_in("lane context");
    let files = &context.files;
    apply(&context.paths, Some(&access("172.17.0.3")), &mut Scripted::new(|| Ok(()))).unwrap();
    // The form of the SSH Eel of the platform: `-l` for the account, and the address after `--`.
    let output = loop {
        match Command::new(&files.launcher)
            .args(["-G", "-l", "agent", "--", "172.17.0.3"])
            .output()
        {
            // A child of another test thread can still hold the new launcher open for a write.
            Err(error) if error.kind() == io::ErrorKind::ExecutableFileBusy => thread::sleep(Duration::from_millis(10)),
            output => break output.unwrap(),
        }
    };
    assert!(output.status.success(), "{}", String::from_utf8_lossy(&output.stderr));
    let printed = String::from_utf8(output.stdout).unwrap();
    for line in [
        "user agent".to_owned(),
        "hostname 172.17.0.3".to_owned(),
        "identitiesonly yes".to_owned(),
        format!("identityfile {}", files.key.display()),
        format!("userknownhostsfile {}", files.known_hosts.display()),
        "sendenv LANG".to_owned(),
        "sendenv LC_*".to_owned(),
    ] {
        assert!(printed.lines().any(|printed| printed == line), "no line {line:?} in:\n{printed}");
    }
}
