//! The production [`HostLink`]: the `brd-host` binary of Branch Deck as a child process, with the contract of
//! `openspec/specs/cli/host/spec.md` of Branch Deck.
//!
//! bt looks for `brd-host` on the PATH, else at `~/.local/bin/brd-host`, where `brd install` links it. The child gets the
//! stdin of bt, bt forwards the lines of its stderr that a reader acts on ([`forwards_host_line`]), and bt reads its
//! stdout. A run writes its report to the descriptor 3, which a shell
//! opens on a temporary file, because std cannot give a child a descriptor of a chosen number. bt keeps a handler of
//! Ctrl+C during a run, so the Ctrl+C of the terminal reaches only `brd-host` with its effect, and bt waits for the end.

use std::ffi::{OsStr, OsString};
use std::io::Read as _;
use std::path::{Path, PathBuf};
use std::process::{Command, ExitStatus, Stdio};
use std::sync::OnceLock;

use bt_core::os_runtime::isolated_command;
use bt_core::runtime::Runtime;
use serde::Deserialize;

use super::{HostLink, HostOutcome, HostRefusal, HostRun, NOT_RUN, code};

/// The file name of the binary.
const BINARY: &str = "brd-host";

/// The descriptor of the report of a run, as `--report-fd` names it.
const REPORT_FD: &str = "3";

/// The schema of the report that bt reads.
const SCHEMA: u32 = 1;

/// The shell line that opens the report file, `$0`, at the descriptor 3 and replaces itself with `brd-host`, `$@`.
const WITH_REPORT_FD: &str = r#"exec "$@" 3>"$0""#;

/// What bt says when it finds no `brd-host`.
const INSTALL_HINT: &str = "run `brd install` of Branch Deck, which links ~/.local/bin/brd-host";

/// The link to one `brd-host` binary.
pub(crate) struct BrdHost<'r> {
    runtime: &'r dyn Runtime,
    /// `None` when neither the PATH nor `~/.local/bin` has `brd-host`.
    binary: Option<PathBuf>,
}

impl<'r> BrdHost<'r> {
    /// The link to the `brd-host` of the PATH, else of `~/.local/bin`.
    pub(crate) fn new(runtime: &'r dyn Runtime) -> Self {
        let path = std::env::var_os("PATH");
        let binary = find_binary(path.as_deref(), runtime.home_dir().as_deref(), Path::is_file);
        Self::with_binary(runtime, binary)
    }

    /// The link to the binary `binary`, or to none.
    pub(crate) const fn with_binary(runtime: &'r dyn Runtime, binary: Option<PathBuf>) -> Self {
        Self { runtime, binary }
    }

    fn binary(&self) -> Result<&Path, HostRefusal> {
        if cfg!(windows) {
            return Err(HostRefusal::new(
                code::NOT_INSTALLED,
                NOT_RUN,
                "bt --host runs on macOS and Linux only, because brd-host writes its report to a Unix descriptor",
            ));
        }
        self.binary.as_deref().ok_or_else(|| {
            HostRefusal::new(
                code::NOT_INSTALLED,
                NOT_RUN,
                format!("no {BINARY} on the PATH and none at ~/.local/bin/{BINARY}; {INSTALL_HINT}"),
            )
        })
    }

    /// Keeps bt alive on a Ctrl+C, so it waits for `brd-host`, which gets the Ctrl+C with the process group. Once per
    /// process: the handler only takes the signal.
    fn wait_through_ctrl_c(&self, alias: &str) {
        static INSTALLED: OnceLock<Result<(), String>> = OnceLock::new();
        let installed = INSTALLED.get_or_init(|| ctrlc::set_handler(|| {}).map_err(|error| error.to_string()));
        if let Err(said) = installed {
            self.runtime.write_error(&format!(
                "bt --host: cannot handle Ctrl+C ({said}); Ctrl+C ends bt, and the run goes on on {alias}"
            ));
        }
    }
}

impl HostLink for BrdHost<'_> {
    fn run(&self, alias: &str, request: &HostRun<'_>) -> Result<HostOutcome, HostRefusal> {
        let binary = self.binary()?;
        let report = tempfile::Builder::new()
            .prefix("bt-host-report-")
            .tempfile()
            .map_err(|error| HostRefusal::new(code::NO_REPORT, NOT_RUN, format!("cannot make the file of the report: {error}")))?;
        let mut command = isolated_command("/bin/sh");
        command
            .arg("-c")
            .arg(WITH_REPORT_FD)
            .arg(report.path())
            .arg(binary)
            .args(run_args(alias, request))
            .current_dir(request.checkout);
        self.wait_through_ctrl_c(alias);
        let (exit, stdout) = run_to_end(command, binary)?;
        let text = std::fs::read_to_string(report.path()).unwrap_or_default();
        outcome_of(exit, stdout, &text)
    }
}

/// The arguments of `brd-host run`, after the binary. The defaults of `run` are the ones of a person, so bt names its
/// options in full ("The report of a run" in `openspec/specs/cli/host/spec.md` of Branch Deck): niceness 0 keeps the
/// CPU for the tests, and `--no-outputs` keeps the local copies of the outputs of `[host]`. Without `--head`, the run
/// ships the working tree, so the host tests the files of this checkout as they are. Without `--repo`, the run goes to
/// the repository that the host file of `brd-host setup` names.
fn run_args(alias: &str, request: &HostRun<'_>) -> Vec<OsString> {
    let mut args: Vec<OsString> = vec!["run".into(), alias.into(), "--nice".into(), "0".into(), "--no-outputs".into()];
    for dir in request.fetch {
        args.push("--fetch".into());
        args.push(dir.into());
    }
    args.push("--report-fd".into());
    args.push(REPORT_FD.into());
    args.push("--".into());
    args.extend(request.command.iter().map(OsString::from));
    args
}

/// The first `brd-host` of the absolute directories of `path`, else the one of `~/.local/bin`.
fn find_binary(path: Option<&OsStr>, home: Option<&Path>, is_file: impl Fn(&Path) -> bool) -> Option<PathBuf> {
    let on_path = path
        .into_iter()
        .flat_map(std::env::split_paths)
        .filter(|dir| dir.is_absolute())
        .map(|dir| dir.join(BINARY));
    let installed = home.map(|home| home.join(".local/bin").join(BINARY));
    on_path.chain(installed).find(|candidate| is_file(candidate))
}

/// Whether a line of the stderr of `brd-host` reaches the stderr of bt. The lines of the host command pass, and so
/// does each line of `brd-host` that a reader acts on: a wait for a slot or for the heavy turn, a refusal, an error,
/// and the last lines of a command that failed. The progress of a run, such as the slot, the checkout, the phases and
/// the cores, stays out: a captured stderr grew by a sixth with it, and the digest holds the verdict.
pub(crate) fn forwards_host_line(line: &str) -> bool {
    let Some(rest) = line.strip_prefix(BINARY).and_then(|rest| rest.strip_prefix(':')) else {
        return true;
    };
    // The note on another build of brd-host says itself that it is no error.
    if rest.contains("runs another build") {
        return false;
    }
    [
        " waits ",
        "refus",
        "error",
        "cannot",
        "fail",
        "still_running",
        "its last",
        "cancel",
        "behind",
        "lost",
    ]
    .iter()
    .any(|word| rest.contains(word))
}

/// Runs a child to its end with the stdin of bt, forwards the lines of its stderr that [`forwards_host_line`] keeps,
/// and answers its exit code and its stdout.
fn run_to_end(mut command: Command, binary: &Path) -> Result<(i32, String), HostRefusal> {
    command.stdin(Stdio::inherit()).stdout(Stdio::piped()).stderr(Stdio::piped());
    let mut child = command.spawn().map_err(|error| {
        HostRefusal::new(
            code::NOT_INSTALLED,
            NOT_RUN,
            format!("cannot start {}: {error}; {INSTALL_HINT}", binary.display()),
        )
    })?;
    let forwarding = child.stderr.take().map(|stderr| {
        std::thread::spawn(move || {
            use std::io::{BufRead as _, Write as _};
            let reader = std::io::BufReader::new(stderr);
            let mut out = std::io::stderr();
            for line in reader.lines().map_while(Result::ok) {
                if forwards_host_line(&line) {
                    // A closed stderr loses a progress line and nothing else.
                    let _ = writeln!(out, "{line}");
                }
            }
        })
    });
    let mut bytes = Vec::new();
    if let Some(mut stdout) = child.stdout.take() {
        // What arrived before a broken pipe is what the child said; its exit code and its report tell the rest.
        let _ = stdout.read_to_end(&mut bytes);
    }
    if let Some(forwarding) = forwarding {
        let _ = forwarding.join();
    }
    let status = child
        .wait()
        .map_err(|error| HostRefusal::new(code::NO_REPORT, NOT_RUN, format!("cannot wait for {}: {error}", binary.display())))?;
    Ok((exit_code(status), String::from_utf8_lossy(&bytes).into_owned()))
}

/// The exit code of a child, and 128 plus the signal number for a child that a signal ended.
fn exit_code(status: ExitStatus) -> i32 {
    #[cfg(unix)]
    {
        use std::os::unix::process::ExitStatusExt as _;
        if let Some(signal) = status.signal() {
            return 128 + signal;
        }
    }
    status.code().unwrap_or(-1)
}

/// The report of a run on the descriptor 3: "The report of a run" of `openspec/specs/cli/host/spec.md` of Branch Deck. bt
/// reads only the fields that it acts on.
#[derive(Deserialize)]
struct RunReport {
    schema: u32,
    /// The exit code of `brd-host`.
    exit: i32,
    /// The exit code of the command, `None` when it did not run or its end is unknown.
    command_exit: Option<i32>,
    refusal: Option<ReportRefusal>,
    #[serde(default)]
    fetched: Vec<String>,
}

/// The refusal of a report.
#[derive(Deserialize)]
struct ReportRefusal {
    code: String,
    message: String,
}

/// The outcome of `brd-host run` from its exit code, its stdout and the text of its report.
fn outcome_of(exit: i32, stdout: String, report: &str) -> Result<HostOutcome, HostRefusal> {
    let lost = |why: String| {
        HostRefusal::new(
            code::NO_REPORT,
            exit,
            format!("{BINARY} exited with {exit} and {why}; its stderr is above"),
        )
    };
    if report.trim().is_empty() {
        return Err(lost(format!("wrote no report on the descriptor {REPORT_FD}")));
    }
    let report: RunReport = serde_json::from_str(report).map_err(|error| lost(format!("wrote a report that bt cannot read ({error})")))?;
    if report.schema != SCHEMA {
        return Err(lost(format!("wrote a report of schema {}, and bt reads {SCHEMA}", report.schema)));
    }
    if let Some(refusal) = report.refusal {
        return Err(HostRefusal {
            code: refusal.code,
            exit: report.exit,
            message: refusal.message,
        });
    }
    Ok(HostOutcome {
        code: report.command_exit.unwrap_or(report.exit),
        stdout,
        fetched: report.fetched,
    })
}

#[cfg(test)]
mod tests;
