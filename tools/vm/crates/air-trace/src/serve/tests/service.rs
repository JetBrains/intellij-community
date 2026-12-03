use std::io::{Read, Write};
use std::net::TcpStream;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};

use avl_base::journal::{FILE_NAME as JOURNAL_FILE, run_dir};
#[cfg(unix)]
use avl_host_sys::viewer::{DetachRequest, SERVE_LOG_FILE, SERVE_PID_FILE, viewer_dir};
#[cfg(unix)]
use avl_host_sys::{Interrupts, Runner};
use avl_trace_tools::viewer::RUNS_ROUTE;
use avl_wire::progress::{
    Event as Progress, IterationReported, Phase, PhaseChange, PhaseState, Record, RunFinished, RunStarted, TraceReady,
};
use notify::event::{DataChange, Flag, ModifyKind};

use super::super::journals::{RunsDir, STOPPED_AFTER};
use super::super::service::{
    KERNEL_SOURCES_DIRS, PATH_PNPM, SITE_SOURCES_DIR, SiteTools, site_installs, site_needs_build, site_source_dirs, site_steps,
};
#[cfg(unix)]
use super::super::service::{build_site_with, detach};
use super::super::state::BuildOutput;
use super::*;
use crate::{Exit, Refusal, code};
use pretty_assertions::assert_eq;

mod idle;
mod journals;
mod routes;
mod scans;
mod site;

/// A GET over a real socket, for a server that listens; answers the body.
pub(super) fn http_get(port: u16, route: &str) -> String {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).expect("connect to the server");
    write!(
        stream,
        "GET {route} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nConnection: close\r\n\r\n"
    )
    .expect("send");
    let mut answer = String::new();
    stream.read_to_string(&mut answer).expect("read the answer");
    let (head, body) = answer.split_once("\r\n\r\n").expect("an HTTP answer");
    assert!(head.starts_with("HTTP/1.1 200"), "{head}");
    body.to_owned()
}

// --- the controller's runs -----------------------------------------------------------------------------------

/// One record of a journal, the way the controller's journal writes it.
fn journal_line(event: &Progress, at: jiff::Timestamp) -> String {
    let record = Record::new(event, at, None);
    format!("{}\n", serde_json::to_string(&record).expect("a record serializes"))
}

fn run_started(run_id: &str, command: &str, args: &[&str]) -> Progress {
    Progress::RunStarted(RunStarted {
        run_id: run_id.to_owned(),
        command: command.to_owned(),
        args: args.iter().map(|arg| (*arg).to_owned()).collect(),
        checkout: None,
        process_started_at: None,
    })
}

/// Writes a run's journal, one record a second from 2026-09-24T10:00:00Z, and answers its path.
fn write_journal(runs_dir: &Path, run_id: &str, events: &[Progress]) -> PathBuf {
    let start: jiff::Timestamp = "2026-09-24T10:00:00Z".parse().expect("a timestamp");
    let content: String = events
        .iter()
        .enumerate()
        .map(|(index, event)| {
            let seconds = i64::try_from(index).expect("a small index");
            journal_line(event, start + jiff::SignedDuration::from_secs(seconds))
        })
        .collect();
    let path = runs_dir.join(run_id).join(JOURNAL_FILE);
    write_file(&path, content.as_bytes());
    path
}

fn append(path: &Path, content: &[u8]) {
    let mut file = fs::OpenOptions::new().append(true).open(path).expect("open the journal");
    file.write_all(content).expect("append to the journal");
}

/// The settings of a server over one runs directory whose watcher the test drives, with no poll and no periodic
/// scan: only an event that the test sends can make the server read the runs directory again.
/// The settings of a server that reads the runs of `runs_dir`, with the scratch as its one root.
fn runs_settings(scratch: &Scratch, runs_dir: &Path) -> Settings {
    let mut settings = test_settings(scratch, vec![Root::new(RootKind::Flag, scratch.dir())]);
    settings.runs_dirs = vec![local_runs(runs_dir)];
    settings
}

fn local_runs(path: &Path) -> RunsDir {
    RunsDir {
        path: path.to_path_buf(),
        exported: false,
    }
}

fn driven_settings(scratch: &Scratch, runs_dir: &Path, driven: &DrivenWatch) -> Settings {
    let mut settings = runs_settings(scratch, runs_dir);
    settings.watch = driven.watch();
    settings.tail_interval = Duration::from_hours(1);
    settings
}

// --- detaching -----------------------------------------------------------------------------------------------

/// Makes this test binary run `air-trace serve` when [detach] starts it again.
const CHILD_ENVIRONMENT: &str = "AIR_TRACE_SERVE_TEST_CHILD";

/// Not a test: the server a detach test starts, by running this binary again with this function as its only test.
/// The serve arguments follow `--`, where libtest reads more name filters, which match no other test. Without the
/// environment the parent sets, it does nothing.
#[test]
#[ignore = "the detached server of detach_starts_one_server_that_stops_when_idle"]
fn serve_child() {
    if std::env::var_os(CHILD_ENVIRONMENT).is_none() {
        return;
    }
    let arguments: Vec<String> = std::env::args().skip_while(|arg| arg != "--").skip(1).collect();
    let args = serve_args(&arguments.iter().map(String::as_str).collect::<Vec<_>>()).expect("the arguments parse");
    let runtime = tokio::runtime::Builder::new_multi_thread().enable_all().build().expect("a runtime");
    let code = runtime.block_on(async {
        let cancel = CancellationToken::new();
        tokio::spawn(stop_on_signal(cancel.clone()));
        serve(args, &test_program(), Context::from_process(), cancel, Streams::stdio()).await
    });
    std::process::exit(i32::from(code));
}

#[cfg(unix)]
fn free_port() -> u16 {
    std::net::TcpListener::bind(("127.0.0.1", 0))
        .and_then(|listener| listener.local_addr())
        .expect("a free port")
        .port()
}

/// Stops the detached server a test left behind.
#[cfg(unix)]
struct KillOnDrop(PathBuf);

#[cfg(unix)]
impl Drop for KillOnDrop {
    fn drop(&mut self) {
        if let Some(pid) = fs::read_to_string(&self.0).ok().and_then(|pid| pid.trim().parse().ok()) {
            let _ = nix::sys::signal::kill(nix::unistd::Pid::from_raw(pid), nix::sys::signal::Signal::SIGTERM);
        }
    }
}

/// `--detach` starts one server in the background, finds it on the next call, and the server stops by itself once
/// idle, removing its pid file.
#[cfg(unix)]
#[test]
fn detach_starts_one_server_that_stops_when_idle() {
    let scratch = Scratch::default();
    let runtime_root = scratch.dir();
    let repo = scratch.dir();
    let request = DetachRequest {
        port: free_port(),
        site: None,
        roots: vec![scratch.dir()],
        no_default_roots: true,
        idle_exit: Duration::from_secs(2),
    };
    let pid_file = viewer_dir(&runtime_root).join(SERVE_PID_FILE);
    let _cleanup = KillOnDrop(pid_file.clone());
    let command: Vec<OsString> = [
        std::env::current_exe().expect("this test binary").into_os_string(),
        "serve::tests::service::serve_child".into(),
        "--exact".into(),
        "--ignored".into(),
        "--nocapture".into(),
        "--".into(),
    ]
    .into();
    let runner = Runner::new(
        std::env::vars().chain([
            (CHILD_ENVIRONMENT.to_owned(), "1".to_owned()),
            ("BUILD_WORKSPACE_DIRECTORY".to_owned(), repo.to_string_lossy().into_owned()),
        ]),
        Interrupts::detached(),
    );

    let (mut stdout, mut stderr) = (Vec::new(), Vec::new());
    let code = detach(&request, Ok(runtime_root.clone()), &runner, &command, &mut stdout, &mut stderr);
    let printed = String::from_utf8_lossy(&stdout).into_owned();
    assert_eq!(code, 0, "{printed}{}", String::from_utf8_lossy(&stderr));
    assert_eq!(
        printed,
        format!("air-trace serve: {}\n", avl_trace_tools::viewer::runs_url(request.port))
    );
    let content = fs::read_to_string(&pid_file).expect("the detached server wrote its pid file");
    let pid: u32 = content.trim().parse().expect("the pid file holds a pid");
    assert_ne!(pid, std::process::id());

    let mut again = Vec::new();
    let code = detach(&request, Ok(runtime_root.clone()), &runner, &command, &mut again, &mut stderr);
    let again = String::from_utf8_lossy(&again);
    assert!(
        code == 0 && again.contains("already running"),
        "a second detach exited {code} with {again}"
    );

    // A probe is a request too, so the wait watches the pid file and probes once at its end. The budget is the idle
    // stop, the grace for open connections, and room for a loaded machine.
    let deadline = std::time::Instant::now() + request.idle_exit + SHUTDOWN_GRACE + Duration::from_secs(10);
    while pid_file.exists() {
        assert!(std::time::Instant::now() < deadline, "the detached server did not stop when idle");
        std::thread::sleep(Duration::from_millis(100));
    }
    assert!(
        !probe_viewer(request.port, Duration::from_secs(1)),
        "the server removed its pid file and still answers"
    );
    let log = fs::read_to_string(viewer_dir(&runtime_root).join(SERVE_LOG_FILE)).unwrap_or_default();
    assert!(log.contains("stopping"), "the serve log says {log:?}");
}

#[tokio::test(flavor = "multi_thread")]
async fn detach_needs_a_fixed_port() {
    let scratch = Scratch::default();
    let root = scratch.dir().to_string_lossy().into_owned();
    let (out, err) = (Captured::default(), Captured::default());
    let code = run_serve(
        &["--detach", "--port", "0", "--root", &root],
        &scratch,
        CancellationToken::new(),
        &out,
        &err,
    )
    .await;
    assert_eq!(code, 2, "{:?}", err.lines());
}
