use std::fs;
use std::os::unix::fs::PermissionsExt;
use std::path::Path;
use std::process::Command;
use std::time::Duration;

use avl_wire::ide::IdePrepared;
use avl_wire::remote_container::RemoteAccess;
use pretty_assertions::assert_eq;

use super::testing::{CLIENT_KEY, Entry, LocalHome, Scripted, access, failed, file, has_program, write_archive};
use super::*;
use crate::lane::context::{INPUT_CODE, TOKEN_FILE};

/// A context below a new temporary directory, in the directory `name`.
struct Context {
    root: tempfile::TempDir,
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
        project_dir: None,
        home_dir: child("home"),
        bin_dir: child("bin"),
    };
    Context {
        files: Files::of(&paths),
        paths,
        root,
    }
}

fn mode(file: &Path) -> u32 {
    fs::metadata(file).unwrap().permissions().mode() & 0o777
}

fn text(file: &Path) -> String {
    fs::read_to_string(file).unwrap()
}

/// The command line of the launcher of `files` that runs `command` at the address `host`.
fn line(files: &Files, host: &str, command: &str) -> String {
    format!(
        "{} -o BatchMode=yes -o ConnectTimeout=5 -l agent -- {host} {command}",
        files.launcher.display()
    )
}

// The access files are in the context before the login, and the name of the remote container comes after it. The same
// access again writes no file, and it still proves the login.
#[test]
fn a_run_with_a_remote_container_writes_the_access_and_names_the_container_after_the_login() {
    let context = context_in("lane");
    let files = &context.files;
    let mut login = Scripted::new(|_| {
        assert!(files.key.is_file() && files.known_hosts.is_file() && files.config.is_file() && files.launcher.is_file());
        assert!(!files.address.exists(), "the context names the remote container before the login");
        Ok(())
    });
    assert_eq!(
        apply(&context.paths, &access("172.17.0.3"), &mut login).unwrap(),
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
    let line = line(files, "172.17.0.3", "/bin/true");
    assert_eq!(login.attempts, std::slice::from_ref(&line));
    assert_eq!(login.inputs, [Vec::<u8>::new()], "a login sends no input");

    let mut again = Scripted::new(|_| Ok(()));
    assert_eq!(
        apply(&context.paths, &access("172.17.0.3"), &mut again).unwrap(),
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
    apply(&context.paths, &access("172.17.0.3"), &mut Scripted::new(|_| Ok(()))).unwrap();

    let said = "exit status: 255: ssh: connect to host 172.17.0.4 port 22: Connection refused";
    let mut refused = Scripted::new(|_| Err(failed(Some(255), said)));
    let refusal = apply(&context.paths, &access("172.17.0.4"), &mut refused).unwrap_err();
    assert_eq!(refusal.code, UNREACHABLE_CODE);
    assert_eq!(
        refusal.message,
        format!(
            "the IDE machine did not log into the remote container air-docker-1-remote within 30 s; `{}` said last: {said}",
            line(files, "172.17.0.4", "/bin/true")
        )
    );
    // Sixty pauses of half a second are the budget, and the attempt after the last one ends the wait.
    assert_eq!(refused.paused, vec![LOGIN_PAUSE; 60]);
    assert_eq!(refused.attempts.len(), 61);
    assert_eq!(text(&files.known_hosts), "172.17.0.4 ssh-ed25519 AAAAhost\n");
    assert!(!files.address.exists(), "the context names a remote container that nothing reached");

    let mut late = 0;
    let mut slow = Scripted::new(|_| {
        late += 1;
        if late < 3 { Err(failed(Some(255), "not yet")) } else { Ok(()) }
    });
    assert_eq!(apply(&context.paths, &access("172.17.0.4"), &mut slow).unwrap(), Applied::Installed);
    assert_eq!(slow.paused.len(), 2);
    assert_eq!(
        text(&files.address),
        "{\"address\":\"agent@172.17.0.4\",\"hostName\":\"air-docker-1-remote\"}\n"
    );

    // The same remote container again, and it does not answer: the name of the earlier run goes too.
    let mut down = Scripted::new(|_| Err(failed(Some(255), "exit status: 255")));
    let refusal = apply(&context.paths, &access("172.17.0.4"), &mut down).unwrap_err();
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
    impl Ssh for Slow {
        fn attempt(&mut self, _argv: &[String], _input: &[u8], timeout: Duration) -> Result<(), Failed> {
            self.0 += 1;
            Err(Failed {
                said: "timed out".to_owned(),
                exit: None,
                took: timeout,
            })
        }

        fn pause(&mut self, _duration: Duration) {}
    }
    let context = context_in("lane");
    let mut login = Slow(0);
    let refusal = apply(&context.paths, &access("172.17.0.3"), &mut login).unwrap_err();
    assert_eq!(refusal.code, UNREACHABLE_CODE);
    // 15 s, a pause, and 15 s more reach the budget of 30 s.
    assert_eq!(login.0, 2);
}

// A context names the remote container whose access it holds, file by file. A remote container that was made again has
// other keys, and one that started again can have another address: the context of the earlier one does not name it.
// Such a context still holds the files of a remote container, so its IDE has its project in one.
#[test]
fn a_context_names_the_remote_container_whose_access_it_holds() {
    let context = context_in("lane");
    let first = access("172.17.0.3");
    assert!(!names(&context.paths, &first) && !is_remote(&context.paths), "a new context");

    apply(&context.paths, &first, &mut Scripted::new(|_| Ok(()))).unwrap();
    assert!(names(&context.paths, &first) && is_remote(&context.paths));

    let changed = |change: &dyn Fn(&mut RemoteAccess)| {
        let mut access = access("172.17.0.3");
        change(&mut access);
        access
    };
    for other in [
        changed(&|access| access.host = "172.17.0.4".to_owned()),
        changed(&|access| access.host_key = "ssh-ed25519 AAAAother".to_owned()),
        changed(&|access| access.client_key = CLIENT_KEY.replace("client", "other")),
        changed(&|access| access.host_name = "air-docker-2-remote".to_owned()),
        changed(&|access| access.user = "other".to_owned()),
        // An access that the files cannot state is the access of no context.
        changed(&|access| access.host = "*".to_owned()),
    ] {
        assert!(!names(&context.paths, &other), "{other:?}");
    }

    // A login that failed removed the name. The access files stay, so the context is still the one of a remote project.
    apply(&context.paths, &first, &mut Scripted::new(|_| Err(failed(Some(255), "down")))).unwrap_err();
    assert!(!names(&context.paths, &first));
    assert!(is_remote(&context.paths));

    // Another file of the bridge is no file of a remote container.
    let plain = context_in("plain");
    let bridge = Path::new(&plain.paths.config_dir).join(BRIDGE_DIR);
    fs::create_dir_all(&bridge).unwrap();
    fs::write(bridge.join(TOKEN_FILE), "token").unwrap();
    assert!(!is_remote(&plain.paths));
}

// The launcher as a process answers the exit of the command with what it said on stderr, gives it the input, and kills
// a command that does not end in time, also one that reads no input.
#[test]
fn the_process_launcher_answers_the_exit_and_the_stderr_of_the_command_and_kills_a_slow_one() {
    let shell = |script: &str| ["/bin/sh", "-c", script].map(str::to_owned);
    let long = Duration::from_secs(60);
    let mut ssh = ProcessSsh;
    assert!(ssh.attempt(&shell("exit 0"), &[], long).is_ok());
    let failed = ssh
        .attempt(&shell("echo 'Permission denied (publickey).' >&2; exit 255"), &[], long)
        .unwrap_err();
    assert_eq!(
        (failed.said.as_str(), failed.exit),
        ("exit status: 255: Permission denied (publickey).", Some(255))
    );
    let failed = ssh.attempt(&["/nonexistent/ssh".to_owned()], &[], long).unwrap_err();
    assert!(failed.said.starts_with("cannot start /nonexistent/ssh: "), "{}", failed.said);
    assert_eq!(failed.exit, None);
    assert_eq!(ssh.attempt(&[], &[], long).unwrap_err().said, "the launcher has no command");

    let directory = tempfile::tempdir().unwrap();
    let copy = directory.path().join("copy");
    // More bytes than a pipe holds, so the command reads while the launcher writes.
    let input = vec![b'x'; 300_000];
    ssh.attempt(&shell(&format!("cat > {}", shell_quote(&copy.display().to_string()))), &input, long)
        .unwrap_or_else(|failed| panic!("{}", failed.said));
    assert_eq!(fs::read(&copy).unwrap(), input);
    // A command that ends before it read its input fails with its own exit code.
    let failed = ssh.attempt(&shell("exit 3"), &input, long).unwrap_err();
    assert_eq!(failed.exit, Some(3));

    let short = Duration::from_millis(100);
    for input in [&[][..], &input[..]] {
        let failed = ssh.attempt(&shell("exec sleep 30"), input, short).unwrap_err();
        assert_eq!(failed.said, "/bin/sh did not end within 100ms");
        assert_eq!(failed.exit, None);
        assert!(failed.took >= short && failed.took < Duration::from_secs(20), "{:?}", failed.took);
    }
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
        let mut login = Scripted::new(|_| Ok(()));
        let refusal = apply(&context.paths, &access, &mut login).unwrap_err();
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
    apply(&context.paths, &access("172.17.0.3"), &mut Scripted::new(|_| Ok(()))).unwrap();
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

// A command of the guest agent runs through the launcher of the context, with the account and the address of the
// access. A failure names what the guest agent wanted, the remote container, and whether `ssh` or the command failed.
#[test]
fn a_command_of_the_machine_runs_through_the_launcher_and_a_failure_names_its_cause() {
    let context = context_in("lane");
    let access = access("172.17.0.3");
    let mut ssh = Scripted::new(|command| match command {
        "ls" | "test -d /home/agent" => Ok(()),
        "test -d /missing" => Err(failed(Some(1), "exit status: 1: ")),
        "ssh-down" => Err(failed(Some(255), "exit status: 255: Connection refused")),
        "slow" => Err(failed(None, "/bin/sh did not end within 120s")),
        _ => Err(failed(Some(2), "exit status: 2: ls: cannot access")),
    });
    let mut machine = Machine::of(&context.paths, &access, &mut ssh);
    assert_eq!(machine.access(), &access);
    machine.run("list the home", "ls", b"input").unwrap();
    assert!(machine.test("find the home", "test -d /home/agent").unwrap());
    assert!(
        !machine.test("find the directory", "test -d /missing").unwrap(),
        "an exit of 1 is the answer no"
    );

    let message = |refusal: AgentRefusal| {
        assert_eq!(refusal.code, COMMAND_CODE);
        refusal.message
    };
    assert_eq!(
        message(machine.run("list the home", "ssh-down", &[]).unwrap_err()),
        "the guest agent cannot list the home in the remote container air-docker-1-remote: the launcher of the context did not \
         log into it: exit status: 255: Connection refused"
    );
    assert_eq!(
        message(machine.run("list the home", "ls /none", &[]).unwrap_err()),
        "the guest agent cannot list the home in the remote container air-docker-1-remote: the command failed in it: exit \
         status: 2: ls: cannot access"
    );
    assert_eq!(
        message(machine.test("find the directory", "test -d /none").unwrap_err()),
        "the guest agent cannot find the directory in the remote container air-docker-1-remote: the command failed in it: \
         exit status: 2: ls: cannot access"
    );
    assert_eq!(
        message(machine.test("find the directory", "slow").unwrap_err()),
        "the guest agent cannot find the directory in the remote container air-docker-1-remote: the command failed in it: \
         /bin/sh did not end within 120s"
    );

    let files = &context.files;
    assert_eq!(
        ssh.attempts[..3],
        ["ls", "test -d /home/agent", "test -d /missing"].map(|command| line(files, "172.17.0.3", command))
    );
    assert_eq!(ssh.inputs[..3], [b"input".to_vec(), Vec::new(), Vec::new()]);
}

/// The entries of the project archive of the fixture: a project below `plain-project`, with a script that the owner
/// executes.
const PROJECT: [Entry; 5] = [
    Entry {
        name: "plain-project/",
        text: "",
        mode: None,
    },
    file("plain-project/README.md", "plain\n"),
    Entry {
        name: "plain-project/src/",
        text: "",
        mode: None,
    },
    file("plain-project/src/Main.kt", "fun main() {}\n"),
    Entry {
        name: "plain-project/gradlew",
        text: "#!/bin/sh\n",
        mode: Some(0o755),
    },
];

// The project of a fresh context goes into the remote container as one stream, below the root of the context there.
// The unpack replaces the project of an earlier context of the same key, and it leaves no staging directory. An
// archive without the project directory is refused.
#[test]
fn the_project_of_an_archive_is_unpacked_below_its_root_and_replaces_an_earlier_one() {
    if !has_program("tar") {
        eprintln!("skipped: this machine has no tar");
        return;
    }
    let context = context_in("lane");
    let archive = context.root.path().join("project.zip");
    write_archive(&archive, &PROJECT);
    let access = access("172.17.0.3");
    let home = context.root.path().join("remote-home");
    let mut ssh = LocalHome::new(&access, &home);
    let root = access.project_root("air-ui-lane");
    assert_eq!(root, "/home/agent/air-lane-project/air-ui-lane");
    let stale = ssh.local(&format!("{root}/plain-project/stale.txt"));
    fs::create_dir_all(stale.parent().unwrap()).unwrap();
    fs::write(&stale, "of an earlier context").unwrap();

    let project = Machine::of(&context.paths, &access, &mut ssh)
        .unpack_project(&archive, "plain-project", &root)
        .unwrap();
    assert_eq!(project, "/home/agent/air-lane-project/air-ui-lane/plain-project");
    let local = ssh.local(&project);
    assert_eq!(text(&local.join("README.md")), "plain\n");
    assert_eq!(text(&local.join("src/Main.kt")), "fun main() {}\n");
    assert_eq!(mode(&local.join("gradlew")) & 0o100, 0o100, "the script stays executable");
    assert_eq!(mode(&local.join("README.md")) & 0o111, 0);
    assert!(!stale.exists(), "a file of an earlier project stays");
    assert!(!ssh.local(&format!("{root}.staging")).exists(), "the staging directory stays");
    let modified = fs::metadata(local.join("README.md")).unwrap().modified().unwrap();
    assert!(
        modified.elapsed().unwrap() < Duration::from_secs(3600),
        "the file has the time of the unpack, and not the empty time of the stream"
    );

    let refusal = Machine::of(&context.paths, &access, &mut ssh)
        .unpack_project(&archive, "other-project", &root)
        .unwrap_err();
    assert_eq!(refusal.code, INPUT_CODE);
    assert_eq!(
        refusal.message,
        format!(
            "the project archive {} holds no directory \"other-project\" with files",
            archive.display()
        )
    );

    let refusal = Machine::of(&context.paths, &access, &mut ssh)
        .unpack_project(&context.root.path().join("none.zip"), "plain-project", &root)
        .unwrap_err();
    assert_eq!(refusal.code, INPUT_CODE);
    assert!(
        refusal.message.starts_with("cannot read the project archive "),
        "{}",
        refusal.message
    );
}

// The copy of an input in the remote container follows the bytes of the input. A copy with the same bytes stays, so a
// run that changed nothing sends nothing. A changed input replaces the copy by a rename, with the mode of the copy.
#[test]
fn a_copy_in_the_remote_container_follows_the_bytes_of_its_input() {
    let context = context_in("lane");
    let input = context.root.path().join("acp-fake-agent");
    fs::write(&input, "the first fake agent").unwrap();
    let access = access("172.17.0.3");
    let home = context.root.path().join("remote-home");
    let mut ssh = LocalHome::new(&access, &home);
    let copy = "/home/agent/.air-lane/acp-fake-agent";
    let local = ssh.local(copy);
    let replace = |ssh: &mut LocalHome| {
        Machine::of(&context.paths, &access, ssh)
            .replace_copy(&input, copy, 0o755, "the fake agent")
            .unwrap()
    };

    assert!(replace(&mut ssh), "the remote container has no copy yet");
    assert_eq!((text(&local), mode(&local)), ("the first fake agent".to_owned(), 0o755));
    if has_program("sha256sum") {
        let sent = ssh.commands.len();
        assert!(!replace(&mut ssh), "the copy holds the bytes already");
        assert_eq!(ssh.commands.len(), sent + 1, "the comparison is the one command");
    } else {
        eprintln!("skipped: this machine has no sha256sum, so each run replaces the copy");
    }

    fs::write(&input, "the second fake agent").unwrap();
    assert!(replace(&mut ssh));
    assert_eq!((text(&local), mode(&local)), ("the second fake agent".to_owned(), 0o755));
    let left: Vec<String> = fs::read_dir(local.parent().unwrap())
        .unwrap()
        .map(|entry| entry.unwrap().file_name().to_string_lossy().into_owned())
        .collect();
    assert_eq!(left, ["acp-fake-agent"], "no staged file stays");

    let refusal = Machine::of(&context.paths, &access, &mut ssh)
        .replace_copy(&context.root.path().join("none"), copy, 0o755, "the fake agent")
        .unwrap_err();
    assert!(refusal.message.starts_with("cannot read the fake agent "), "{}", refusal.message);
}

/// A CLI runtime of the directory `root` of this machine: the package `<name>-package` with the entry `bin/<name>`
/// and a file beside it, and the interpreter `node` when `interpreter` asks for one.
fn runtime_in(root: &Path, name: &str, identity: &str, interpreter: bool) -> CliRuntime {
    let package = root.join(format!("{name}-package"));
    let entry = package.join("bin").join(name);
    let node = root.join("node");
    fs::create_dir_all(entry.parent().unwrap()).unwrap();
    // The files of a build are read-only, so a second runtime of the directory replaces them.
    for (file, content) in [(&entry, format!("the entry of {identity}")), (&node, "the interpreter".to_owned())] {
        let _ = fs::remove_file(file);
        fs::write(file, content).unwrap();
        fs::set_permissions(file, fs::Permissions::from_mode(0o555)).unwrap();
    }
    fs::write(package.join("resource.txt"), "beside the entry").unwrap();
    let command = interpreter
        .then_some(&node)
        .into_iter()
        .chain([&entry])
        .map(|path| path.display().to_string())
        .collect();
    CliRuntime {
        name: name.to_owned(),
        command,
        package,
        entry: format!("bin/{name}"),
        identity: identity.to_owned(),
        version: None,
        home_config: None,
    }
}

// A CLI runtime goes into the remote container as its package, in a directory that its identity names, and its
// launcher is in the directory that a login shell of the account has on its `PATH`. A run that changed nothing sends
// no file. A runtime of another identity replaces the copy. A runtime with an interpreter gets a copy of it, and its
// launcher runs the entry with that copy.
#[test]
fn a_cli_runtime_goes_into_the_remote_container_once_with_its_launcher_on_the_login_path() {
    if !has_program("tar") || !has_program("sha256sum") {
        eprintln!("skipped: this machine has no tar or no sha256sum");
        return;
    }
    let context = context_in("lane");
    let access = access("172.17.0.3");
    let home = context.root.path().join("remote-home");
    let mut ssh = LocalHome::new(&access, &home);
    let inputs = context.root.path().join("inputs");
    let first = runtime_in(&inputs, "codex", "0123456789abcdef0123456789abcdef", false);
    let place = |ssh: &mut LocalHome, runtime: &CliRuntime| Machine::of(&context.paths, &access, ssh).place_runtime(runtime).unwrap();

    assert!(place(&mut ssh, &first), "the remote container has no copy yet");
    let copy = "/home/agent/.air-lane/cli/codex/0123456789abcdef";
    let entry = ssh.local(&format!("{copy}/package/bin/codex"));
    assert_eq!(
        (text(&entry), mode(&entry)),
        ("the entry of 0123456789abcdef0123456789abcdef".to_owned(), 0o755)
    );
    assert_eq!(text(&ssh.local(&format!("{copy}/package/resource.txt"))), "beside the entry");
    let launcher = ssh.local("/home/agent/.local/bin/codex");
    assert_eq!(
        (text(&launcher), mode(&launcher)),
        (format!("#!/bin/sh\nexec '{copy}/package/bin/codex' \"$@\"\n"), 0o755)
    );
    assert!(
        !ssh.local("/home/agent/.air-lane/cli/codex.staging").exists(),
        "the staging directory stays"
    );

    let sent = ssh.commands.len();
    assert!(!place(&mut ssh, &first), "the copy of this identity is there already");
    assert_eq!(
        ssh.commands.len(),
        sent + 2,
        "one command reads the copy, and one compares the launcher"
    );

    let second = runtime_in(&inputs, "codex", "fedcba9876543210fedcba9876543210", true);
    assert!(place(&mut ssh, &second));
    let copy = "/home/agent/.air-lane/cli/codex/fedcba9876543210";
    assert_eq!(
        text(&ssh.local(&format!("{copy}/package/bin/codex"))),
        "the entry of fedcba9876543210fedcba9876543210"
    );
    let interpreter = ssh.local(&format!("{copy}/interpreter"));
    assert_eq!((text(&interpreter), mode(&interpreter)), ("the interpreter".to_owned(), 0o755));
    assert_eq!(
        text(&launcher),
        format!("#!/bin/sh\nexec '{copy}/interpreter' '{copy}/package/bin/codex' \"$@\"\n")
    );
    let copies: Vec<String> = fs::read_dir(ssh.local("/home/agent/.air-lane/cli/codex"))
        .unwrap()
        .map(|entry| entry.unwrap().file_name().to_string_lossy().into_owned())
        .collect();
    assert_eq!(copies, ["fedcba9876543210"], "the copy of the earlier identity stays");

    // A copy without the entry of the launcher is the copy of another layout, so the runtime goes again.
    fs::remove_file(ssh.local(&format!("{copy}/package/bin/codex"))).unwrap();
    assert!(place(&mut ssh, &second));
    assert_eq!(
        text(&ssh.local(&format!("{copy}/package/bin/codex"))),
        "the entry of fedcba9876543210fedcba9876543210"
    );

    // A package of a store goes with the store, so the links to its dependencies stay links there.
    let store = inputs.join("node_modules");
    let stored = runtime_in(&store.join(".store/pi@1"), "pi", "1111111111111111", true);
    let dependency = store.join(".store/jiti@2/node_modules/jiti");
    fs::create_dir_all(&dependency).unwrap();
    fs::write(dependency.join("index.js"), "the dependency").unwrap();
    std::os::unix::fs::symlink("../jiti@2/node_modules/jiti", store.join(".store/pi@1/jiti")).unwrap();
    assert!(place(&mut ssh, &stored));
    let copy = "/home/agent/.air-lane/cli/pi/1111111111111111";
    assert_eq!(
        text(&ssh.local("/home/agent/.local/bin/pi")),
        format!("#!/bin/sh\nexec '{copy}/interpreter' '{copy}/package/.store/pi@1/pi-package/bin/pi' \"$@\"\n")
    );
    let linked = ssh.local(&format!("{copy}/package/.store/pi@1/jiti"));
    assert_eq!(
        (
            fs::read_link(&linked).unwrap().display().to_string(),
            text(&linked.join("index.js"))
        ),
        ("../jiti@2/node_modules/jiti".to_owned(), "the dependency".to_owned())
    );
    assert_eq!(
        package_tree(Path::new("/runfiles/node_modules/.store/pi@1/node_modules/pi")),
        (Path::new("/runfiles/node_modules"), Path::new(".store/pi@1/node_modules/pi")),
        "the store is the outermost one"
    );
    assert_eq!(
        package_tree(Path::new("/downloads/claude")),
        (Path::new("/downloads/claude"), Path::new(""))
    );

    let mut absent = runtime_in(&inputs, "pi", "0000000000000000", false);
    absent.package = inputs.join("none");
    let refusal = Machine::of(&context.paths, &access, &mut ssh).place_runtime(&absent).unwrap_err();
    assert_eq!(refusal.code, INPUT_CODE);
    assert!(
        refusal.message.starts_with("cannot read the CLI runtime 'pi': cannot read "),
        "{}",
        refusal.message
    );
}

// The Codex configuration of the remote container is the configuration of the lane, and then the trust of the project
// of each context that the guest agent put there. The contexts of a run share the home of the account, so a second
// context adds its project and keeps the first one. A context that writes again adds nothing.
#[test]
fn the_codex_configuration_of_the_remote_container_trusts_the_project_of_each_context() {
    let context = context_in("lane");
    let access = access("172.17.0.3");
    let home = context.root.path().join("remote-home");
    let mut ssh = LocalHome::new(&access, &home);
    let config = "model = \"mock-model\"\n\n[projects]\n";
    let lane = "/home/agent/air-lane-project/air-ui-lane/plain-project";
    let variant = "/home/agent/air-lane-project/air-ui-lane-light/plain-project";
    let write = |ssh: &mut LocalHome, project: &str, config: &str| {
        Machine::of(&context.paths, &access, ssh)
            .write_codex_config(project, config)
            .unwrap();
    };
    // The launcher of the test runs each command in the home of this machine, so a trusted path is a path of it.
    let trust = |ssh: &LocalHome, project: &str| format!("\n[projects.\"{}\"]\ntrust_level = \"trusted\"\n", ssh.local(project).display());
    let file = ssh.local("/home/agent/.codex/config.toml");

    write(&mut ssh, lane, config);
    assert_eq!(text(&file), format!("{config}{}", trust(&ssh, lane)));

    write(&mut ssh, variant, config);
    let written = text(&file);
    assert!(written.starts_with(config), "{written}");
    assert!(
        written.contains(&trust(&ssh, lane)) && written.contains(&trust(&ssh, variant)),
        "{written}"
    );
    assert_eq!(written.len(), config.len() + trust(&ssh, lane).len() + trust(&ssh, variant).len());

    let other = "model = \"other-model\"\n\n[projects]\n";
    write(&mut ssh, lane, other);
    let written = text(&file);
    assert!(
        written.starts_with(other),
        "the configuration of the lane is the one of the last write: {written}"
    );
    assert_eq!(written.len(), other.len() + trust(&ssh, lane).len() + trust(&ssh, variant).len());
    assert!(
        !ssh.local("/home/agent/.codex/config.toml.staged").exists(),
        "the staged file stays"
    );
}
