//! What the suites of `lane` share for a remote container: the access of the fixture, the launchers that stand for
//! the `ssh` of the machine, and a project archive.

use std::fs::File;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::Duration;

use avl_wire::remote_container::RemoteAccess;
use zip::write::SimpleFileOptions;

use super::{Failed, ProcessSsh, Ssh};

/// The private key of the client of the fixture.
pub(crate) const CLIENT_KEY: &str = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAAclient\n-----END OPENSSH PRIVATE KEY-----\n";

/// The access of the fixture: the account `agent` of the remote container `air-docker-1-remote` at the address `host`.
pub(crate) fn access(host: &str) -> RemoteAccess {
    RemoteAccess {
        user: "agent".to_owned(),
        host: host.to_owned(),
        host_name: "air-docker-1-remote".to_owned(),
        host_key: "ssh-ed25519 AAAAhost".to_owned(),
        client_key: CLIENT_KEY.to_owned(),
    }
}

/// A run of the launcher that failed with the exit code `exit` and said `said`, in no time.
pub(crate) fn failed(exit: Option<i32>, said: &str) -> Failed {
    Failed {
        said: said.to_owned(),
        exit,
        took: Duration::ZERO,
    }
}

/// A launcher that answers each command of the remote container from `answer`, and keeps each command line, each input
/// and each pause.
pub(crate) struct Scripted<F: FnMut(&str) -> Result<(), Failed>> {
    answer: F,
    pub attempts: Vec<String>,
    pub inputs: Vec<Vec<u8>>,
    pub paused: Vec<Duration>,
}

impl<F: FnMut(&str) -> Result<(), Failed>> Scripted<F> {
    pub(crate) fn new(answer: F) -> Self {
        Self {
            answer,
            attempts: Vec::new(),
            inputs: Vec::new(),
            paused: Vec::new(),
        }
    }
}

impl<F: FnMut(&str) -> Result<(), Failed>> Ssh for Scripted<F> {
    fn attempt(&mut self, argv: &[String], input: &[u8], _timeout: Duration) -> Result<(), Failed> {
        self.attempts.push(argv.join(" "));
        self.inputs.push(input.to_vec());
        (self.answer)(argv.last().map_or("", String::as_str))
    }

    fn pause(&mut self, duration: Duration) {
        self.paused.push(duration);
    }
}

/// A launcher that runs each command of the remote container in the shell of this machine. The home of the account of
/// the remote container is the directory `root` of this machine there, so a test reads what a command left. The login
/// command `/bin/true` runs as `true`, because macOS has no program at that path.
pub(crate) struct LocalHome {
    home: String,
    root: PathBuf,
    /// Each command as the guest agent sent it, in the order of the runs.
    pub commands: Vec<String>,
}

impl LocalHome {
    pub(crate) fn new(access: &RemoteAccess, root: &Path) -> Self {
        Self {
            home: access.home(),
            root: root.to_path_buf(),
            commands: Vec::new(),
        }
    }

    /// The path of this machine that stands for `path`, a path below the home of the account of the remote container.
    pub(crate) fn local(&self, path: &str) -> PathBuf {
        let relative = path
            .strip_prefix(&self.home)
            .unwrap_or_else(|| panic!("{path} is not below {}", self.home));
        self.root.join(relative.trim_start_matches('/'))
    }
}

impl Ssh for LocalHome {
    fn attempt(&mut self, argv: &[String], input: &[u8], timeout: Duration) -> Result<(), Failed> {
        let command = argv.last().cloned().unwrap_or_default();
        let local = if command == "/bin/true" {
            "true".to_owned()
        } else {
            command.replace(&self.home, &self.root.display().to_string())
        };
        self.commands.push(command);
        ProcessSsh.attempt(
            &["/bin/sh".to_owned(), "-c".to_owned(), format!("{LOCAL_PATH}{local}")],
            input,
            timeout,
        )
    }

    fn pause(&mut self, _duration: Duration) {}
}

/// The start of each command of [`LocalHome`]. macOS has `sha256sum` in `/sbin`, which the path of a test does not
/// name.
const LOCAL_PATH: &str = "PATH=\"$PATH:/sbin\"; ";

/// Whether the shell of [`LocalHome`] finds the program `name`. A test of a command that needs a program of the remote
/// container proves nothing on a machine without that program.
pub(crate) fn has_program(name: &str) -> bool {
    std::process::Command::new("/bin/sh")
        .args(["-c", &format!("{LOCAL_PATH}command -v {name}")])
        .output()
        .is_ok_and(|output| output.status.success())
}

/// One entry of a project archive: a directory when its name ends with `/`, else a file with the text `text`. `mode`
/// gives the permission bits. `None` gives the ones of the archive writer: 644 for a file, and 755 for a directory.
pub(crate) struct Entry {
    pub name: &'static str,
    pub text: &'static str,
    pub mode: Option<u32>,
}

/// A file entry with the permission bits of the archive writer.
pub(crate) const fn file(name: &'static str, text: &'static str) -> Entry {
    Entry { name, text, mode: None }
}

/// Writes the zip archive `path` with `entries`, in their order.
pub(crate) fn write_archive(path: &Path, entries: &[Entry]) {
    let mut writer = zip::ZipWriter::new(File::create(path).unwrap());
    for entry in entries {
        let stored = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
        let options = entry.mode.map_or(stored, |mode| stored.unix_permissions(mode));
        if entry.name.ends_with('/') {
            writer.add_directory(entry.name, options).unwrap();
        } else {
            writer.start_file(entry.name, options).unwrap();
            writer.write_all(entry.text.as_bytes()).unwrap();
        }
    }
    writer.finish().unwrap();
}
