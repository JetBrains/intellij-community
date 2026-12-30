//! The link against a fake `brd-host`: a shell script that writes its arguments to a file and answers as the script
//! of each test says. The link runs on Unix only.
#![cfg(unix)]

use std::collections::BTreeSet;
use std::os::unix::fs::PermissionsExt as _;

use pretty_assertions::assert_eq;

use super::*;
use crate::execute::execute_with;
use crate::remote::{HostRun, code};
use bt_core::exit;
use bt_core::fake::{FakeRuntime, area_files, refusal};
use bt_core::runtime::Platform;

/// The golden JSON of the report of a run: the block `json golden=run-report` of "The report of a run" in
/// `openspec/specs/cli/host/spec.md` of Branch Deck.
const GOLDEN_REPORT: &str = r#"{
  "schema": 1,
  "alias": "studio",
  "run": "1793181600000-4242",
  "commit": "8d4b3790b5c0e7f1a2d3c4b5a6978877665544aa",
  "head": "8d4b3790b5c0e7f1a2d3c4b5a6978877665544aa",
  "working_tree": false,
  "repository": "~/projects/idea-1",
  "exit": 0,
  "command_exit": 0,
  "refusal": null,
  "phases": [
    { "name": "pack", "ms": 3100 },
    { "name": "upload", "ms": 2000 },
    { "name": "slot", "ms": 120 },
    { "name": "pack_wait", "ms": 0 },
    { "name": "checkout", "ms": 4200 },
    { "name": "prepare", "ms": 0 },
    { "name": "command", "ms": 600000 },
    { "name": "stage", "ms": 800 },
    { "name": "fetch", "ms": 900 },
    { "name": "total", "ms": 612000 }
  ],
  "fetched": ["out/bt-runs/20261028-100000-0001/summary.json"],
  "applied_files": null
}"#;

const COMMIT: &str = "0123456789abcdef0123456789abcdef01234567";

/// A fake `brd-host` in its own directory, which is also the checkout of the run.
struct FakeBrdHost {
    dir: tempfile::TempDir,
    binary: PathBuf,
}

impl FakeBrdHost {
    /// A script that writes each argument as one line to `argv` beside it, then runs `body`.
    fn new(body: &str) -> Self {
        let dir = tempfile::tempdir().expect("a temporary directory");
        let binary = dir.path().join(BINARY);
        let argv = dir.path().join("argv");
        let script = format!("#!/bin/sh\nprintf '%s\\n' \"$@\" > '{}'\n{body}\n", argv.display());
        std::fs::write(&binary, script).expect("the script");
        std::fs::set_permissions(&binary, std::fs::Permissions::from_mode(0o755)).expect("an executable script");
        Self { dir, binary }
    }

    /// A runtime whose ultimate checkout is the directory of the script, with the areas of bt.
    fn runtime(&self) -> FakeRuntime {
        let fake = FakeRuntime::on(Platform::Darwin, self.root(), [("community/MODULE.bazel", "")]);
        for (path, text) in area_files() {
            fake.put(&path, &text);
        }
        fake
    }

    fn root(&self) -> &str {
        self.dir.path().to_str().expect("a UTF-8 temporary directory")
    }

    /// The refusal of a run of the script, in the checkout of the script, without a command.
    fn refused_run(&self) -> HostRefusal {
        let runtime = self.runtime();
        let link = BrdHost::with_binary(&runtime, Some(self.binary.clone()));
        link.run("studio", &run_request(self.dir.path(), &[], &[])).expect_err("a refusal")
    }

    /// The arguments of the last call.
    fn argv(&self) -> Vec<String> {
        let text = std::fs::read_to_string(self.dir.path().join("argv")).expect("the arguments of brd-host");
        text.lines().map(str::to_owned).collect()
    }
}

fn run_request<'a>(checkout: &'a Path, command: &'a [String], fetch: &'a [String]) -> HostRun<'a> {
    HostRun { checkout, command, fetch }
}

/// The body of a script that writes `report` to the descriptor 3, `stdout` to the stdout, a line of its own to the
/// stderr, and exits with `exit`.
fn answering(report: &str, stdout: &str, exit: i32) -> String {
    format!("echo 'brd-host: run 1-2 of {COMMIT} on studio' >&2\nprintf '%s' '{stdout}'\nprintf '%s\\n' '{report}' >&3\nexit {exit}")
}

fn report(exit: i32, command_exit: Option<i32>, refusal: Option<(&str, &str)>) -> String {
    serde_json::json!({
        "schema": 1,
        "alias": "studio",
        "commit": COMMIT,
        "exit": exit,
        "command_exit": command_exit,
        "refusal": refusal.map(|(code, message)| serde_json::json!({ "code": code, "message": message })),
        "phases": [{ "name": "total", "ms": 10 }],
        "fetched": ["out/bt-runs/1/shard-1/idea.log"],
    })
    .to_string()
}

#[test]
fn a_run_passes_the_contract_arguments_and_answers_the_stdout_and_the_report() {
    let fake = FakeBrdHost::new(&answering(&report(3, Some(3), None), "FAIL  1 of 3 tests failed\n", 3));
    let runtime = fake.runtime();
    let link = BrdHost::with_binary(&runtime, Some(fake.binary.clone()));
    let command = ["./community/tools/bt.cmd".to_owned(), "FooTest".to_owned()];
    let fetch = ["out/bt-runs".to_owned()];
    let ran = link
        .run("studio", &run_request(fake.dir.path(), &command, &fetch))
        .expect("a run to its end");
    assert_eq!(
        ran,
        HostOutcome {
            code: 3,
            stdout: "FAIL  1 of 3 tests failed\n".to_owned(),
            fetched: vec!["out/bt-runs/1/shard-1/idea.log".to_owned()],
        },
        "the stdout holds only the stdout of the command; the line of brd-host went to the stderr"
    );
    assert_eq!(
        fake.argv(),
        [
            "run",
            "studio",
            "--nice",
            "0",
            "--no-outputs",
            "--fetch",
            "out/bt-runs",
            "--report-fd",
            "3",
            "--",
            "./community/tools/bt.cmd",
            "FooTest"
        ]
    );
}

/// The exit code of the command is the exit code of bt, and the run directory that came back is named.
#[test]
fn the_exit_code_of_the_command_passes_through_bt() {
    let fake = FakeBrdHost::new(&answering(&report(3, Some(3), None), "FAIL  1 of 3 tests failed\n", 3));
    let runtime = fake.runtime();
    let link = BrdHost::with_binary(&runtime, Some(fake.binary.clone()));
    let answer = execute_with(["--host", "studio", "FooTest"], &runtime, &link).expect("an answer of the host");
    assert_eq!(answer.exit_code, exit::TEST_FAILED);
    assert_eq!(
        answer.text,
        format!(
            "FAIL  1 of 3 tests failed\ncopied {}/out/bt-runs/1  (the kept logs of the run on studio)",
            fake.root()
        )
    );
    assert_eq!(
        fake.argv(),
        [
            "run",
            "studio",
            "--nice",
            "0",
            "--no-outputs",
            "--fetch",
            "out/bt-runs",
            "--report-fd",
            "3",
            "--",
            "./community/tools/bt.cmd",
            "FooTest"
        ]
    );
}

#[test]
fn a_refusal_of_the_report_is_a_host_refusal_with_the_exit_of_brd_host() {
    let fake = FakeBrdHost::new(&answering(
        &report(75, None, Some(("superseded", "run 1-2 was superseded by run 1-3"))),
        "",
        75,
    ));
    assert_eq!(
        fake.refused_run(),
        HostRefusal::new("superseded", 75, "run 1-2 was superseded by run 1-3")
    );
}

#[test]
fn a_run_without_a_report_is_refused_with_the_exit_of_brd_host() {
    let refused = FakeBrdHost::new("echo 'brd-host: lost' >&2\nexit 1").refused_run();
    assert_eq!((refused.code.as_str(), refused.exit), (code::NO_REPORT, 1));
    assert_eq!(
        refused.message,
        "brd-host exited with 1 and wrote no report on the descriptor 3; its stderr is above"
    );
    assert_eq!(
        outcome_of(0, String::new(), r#"{"schema":2,"exit":0}"#)
            .expect_err("another schema")
            .message,
        "brd-host exited with 0 and wrote a report of schema 2, and bt reads 1; its stderr is above"
    );
}

/// Without `brd-host`, the host did not run the command (75), and the message names the install.
#[test]
fn a_missing_brd_host_is_not_run_with_the_install_hint() {
    let fake = FakeBrdHost::new("exit 0");
    let runtime = fake.runtime();
    let link = BrdHost::with_binary(&runtime, None);
    let refused = link.run("studio", &run_request(fake.dir.path(), &[], &[])).expect_err("a refusal");
    assert_eq!((refused.code.as_str(), refused.exit), (code::NOT_INSTALLED, NOT_RUN));
    assert!(refused.message.contains("`brd install`"), "{}", refused.message);

    let failure = refusal(execute_with(["--host", "studio", "FooTest"], &runtime, &link));
    assert_eq!((failure.code.as_ref(), failure.exit), ("host_not_installed", exit::INFRA));
    assert_eq!(failure.details_json_text(), Some(r#"{"brd_host_exit":75}"#));
}

/// The Ctrl+C of the terminal reaches bt and `brd-host` together. bt lives on, waits for the end, and answers the
/// refusal of the report. The script sends SIGINT to bt, its parent, and to itself, as the terminal does.
#[test]
fn a_ctrl_c_reaches_brd_host_and_bt_waits_for_its_report() {
    let interrupted = report(
        130,
        None,
        Some(("interrupted", "a second Ctrl+C stopped the follow of the run 1-2")),
    );
    let fake = FakeBrdHost::new(&format!(
        "report='{interrupted}'\ntrap 'printf \"%s\\n\" \"$report\" >&3; exit 130' INT\nkill -INT \"$PPID\"\nkill -INT $$\nsleep 5\nexit 0"
    ));
    assert_eq!(
        fake.refused_run(),
        HostRefusal::new(code::INTERRUPTED, 130, "a second Ctrl+C stopped the follow of the run 1-2")
    );
}

#[test]
fn the_golden_report_of_the_spec_parses() {
    let ran = outcome_of(0, "PASS\n".to_owned(), GOLDEN_REPORT).expect("a run to its end");
    assert_eq!(
        ran,
        HostOutcome {
            code: 0,
            stdout: "PASS\n".to_owned(),
            fetched: vec!["out/bt-runs/20261028-100000-0001/summary.json".to_owned()],
        }
    );
}

#[test]
fn brd_host_comes_from_the_path_else_from_the_local_bin() {
    let files: BTreeSet<PathBuf> = ["/opt/brd/brd-host", "/home/me/.local/bin/brd-host", "/rel/brd-host"]
        .into_iter()
        .map(PathBuf::from)
        .collect();
    let is_file = |path: &Path| files.contains(path);
    let home = Some(Path::new("/home/me"));
    assert_eq!(
        find_binary(Some(OsStr::new("relative:/usr/bin:/opt/brd")), home, is_file),
        Some(PathBuf::from("/opt/brd/brd-host"))
    );
    assert_eq!(
        find_binary(Some(OsStr::new("/usr/bin")), home, is_file),
        Some(PathBuf::from("/home/me/.local/bin/brd-host"))
    );
    assert_eq!(find_binary(None, None, is_file), None);
}

/// The lines of the host command pass, and of the lines of `brd-host` only a wait, a refusal, an error and the last
/// lines of a failed command do. The progress of a run stays out.
#[test]
fn only_the_lines_of_brd_host_that_a_reader_acts_on_are_forwarded() {
    for line in [
        "PASS  2 tests  5.0s  //p:t",
        "  … still running, 30.0s elapsed",
        "brd-host: 1 run 7 waits for the heavy turn of app30, 2 runs ahead: `brd-host runs app30` names the runs that hold it",
        "brd-host: run 7 in the group session-e1 waits 3 min for the heavy turn of the host, all its 32 cores",
        "brd-host: refused: host_behind",
        "brd-host: cannot start the command",
        "brd-host: its last 20 lines:",
        "brd-host: still_running: the run 7 goes on on app30 after a wait of 10m00s",
    ] {
        assert!(forwards_host_line(line), "{line}");
    }
    for line in [
        "brd-host: 1 run 7 checks out its commit and prepares on app30",
        "brd-host: 1 run 7 runs its command on app30",
        "brd-host: running in /data/pool/idea-1 (slot 3): load 2 on 32 cores, nice 0, 10 open files",
        "brd-host: the command used 4 cores on average and 9 at its peak, of the 32 of the host",
        "brd-host: phases: slot 1s, pack_wait 0s, checkout 3s, prepare 2s, command 1m05s, measure 0s, stage 0s, fetch 1s",
        "brd-host: app30 runs another build of brd-host (1.2.3 abc, this client def); runs work across builds, so this is no error",
        "brd-host: copied 3 files of the run 7 into /Users/x/idea-1",
        "brd-host: TMPDIR on the RAM disk of the host: /x (2 GiB free of 8 GiB)",
    ] {
        assert!(!forwards_host_line(line), "{line}");
    }
}
