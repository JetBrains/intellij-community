use std::collections::BTreeSet;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, SystemTime};

use ::http::{HeaderMap, Method, Request, StatusCode, header};
use avl_host_sys::viewer::probe_viewer;
use avl_testkit::traces::{copy_tree, example_bundle, example_file};
use avl_trace::bundle::{
    BundleStatus, IDEA_LOG_FILE, LOGS_FILE, MANIFEST_FILE, Manifest, ROOT_DIR_NAME, SPANS_FILE, StillEncoding, bundle_path,
    decode_manifest, snap_image_path, snap_tree_path,
};
use avl_trace::otlp::{attr, decode_logs_line, event, lookup_str};
use avl_trace_tools::discover::{Root, RootKind, SourceKind, bundle_id, default_roots};
use avl_trace_tools::pack::{PackOptions, pack};
use axum::body::Body;
use clap::Parser;
use futures::StreamExt;
use notify::event::{CreateKind, EventKind};
use pretty_assertions::assert_eq;
use serde_json::{Value, json};
use tempfile::TempDir;
use tokio::sync::mpsc;
use tokio_util::sync::CancellationToken;
use tower::ServiceExt;

use super::events::native_watch;
use super::http::router;
use super::state::{Server, Settings};
use super::*;
use crate::plan::{PlanResult, ScenarioRef};

mod bundles;
mod command_line;
mod plans;
mod service;
mod site_routes;
mod watch;

// --- fixtures ------------------------------------------------------------------------------------------------

/// Temporary directories that live as long as the test.
#[derive(Default)]
struct Scratch(Mutex<Vec<TempDir>>);

impl Scratch {
    fn dir(&self) -> PathBuf {
        let dir = TempDir::new().expect("a temporary directory");
        let path = dir.path().to_path_buf();
        self.0.lock().expect("the scratch lock").push(dir);
        path
    }
}

fn real(path: &Path) -> PathBuf {
    fscopy::resolve_links(path).unwrap_or_else(|error| panic!("resolve {}: {error}", path.display()))
}

fn example_manifest() -> Manifest {
    decode_manifest(&example_file(MANIFEST_FILE)).expect("the golden manifest decodes")
}

fn write_file(path: &Path, content: &[u8]) {
    fs::create_dir_all(path.parent().expect("a file has a parent")).expect("create directories");
    fs::write(path, content).expect("write a fixture file");
}

fn set_modified(path: &Path, time: SystemTime) {
    files::set_modified(path, time).unwrap_or_else(|error| panic!("touch {}: {error}", path.display()));
}

/// Two roots the way a machine has them.
///
/// - `dir_root` holds three directory bundles: the golden bundle under another run id with a failed status, a
///   running bundle that has only its first log line, and a stale one with no manifest.
/// - `zip_root` holds `outputs.zip`, the golden bundle packed under `air-traces/` the way Bazel zips a test's
///   undeclared outputs.
struct Fixture {
    scratch: Arc<Scratch>,
    dir_root: PathBuf,
    zip_root: PathBuf,
    zip_path: PathBuf,
    /// Only the symlink tests read it.
    #[cfg_attr(not(unix), expect(dead_code, reason = "the symlink case of the traversal test is Unix only"))]
    failed_dir: PathBuf,
    running_dir: PathBuf,
    manifest: Manifest,
}

fn new_fixture() -> Fixture {
    let scratch = Arc::new(Scratch::default());
    let manifest = example_manifest();
    let dir_root = scratch.dir();
    let zip_root = scratch.dir();

    let failed_dir = dir_root.join("run-dir").join(&manifest.test_class).join(&manifest.scenario);
    copy_tree(&example_bundle(), &failed_dir);
    let failed = Manifest {
        run_id: "run-dir".to_owned(),
        status: BundleStatus::Failed,
        ..manifest.clone()
    };
    write_file(
        &failed_dir.join(MANIFEST_FILE),
        &serde_json::to_vec(&failed).expect("a manifest serializes"),
    );

    let running_dir = dir_root.join("run-live").join("AirLiveTest").join("live-scenario");
    let logs = example_file(LOGS_FILE);
    let first_line = logs.split_inclusive(|byte| *byte == b'\n').next().expect("a first line");
    write_file(&running_dir.join(LOGS_FILE), first_line);
    write_file(&running_dir.join(SPANS_FILE), b"");

    let stale_dir = dir_root.join("run-stale").join("AirStaleTest").join("stale-scenario");
    write_file(&stale_dir.join(SPANS_FILE), b"");
    let hour_ago = SystemTime::now() - Duration::from_hours(1);
    for path in [stale_dir.join(SPANS_FILE), stale_dir] {
        set_modified(&path, hour_ago);
    }

    let zip_path = zip_root.join("outputs.zip");
    pack_golden_bundle(&scratch, &manifest, &zip_path);
    Fixture {
        scratch,
        dir_root,
        zip_root,
        zip_path,
        failed_dir,
        running_dir,
        manifest,
    }
}

/// Packs the golden bundle into `zip`, at the bundle path of `manifest` under the outputs root.
fn pack_golden_bundle(scratch: &Scratch, manifest: &Manifest, zip: &Path) {
    let outputs = scratch.dir();
    let placed = bundle_path(&manifest.run_id, &manifest.test_class, &manifest.scenario)
        .split('/')
        .fold(outputs.join(ROOT_DIR_NAME), |path, segment| path.join(segment));
    copy_tree(&example_bundle(), &placed);
    pack(&outputs, zip, &PackOptions::default()).expect("pack the golden bundle");
}

/// The plan of the scenario of `manifest` in the lane `UI`.
fn plan_of(manifest: &Manifest) -> PlanResult {
    PlanResult {
        lanes: vec!["UI".to_owned()],
        classes: vec![manifest.test_class.clone()],
        scenarios: vec![ScenarioRef {
            test_class: manifest.test_class.clone(),
            scenario: manifest.scenario.clone(),
            flow: manifest.flow.clone(),
            lane: "UI".to_owned(),
        }],
        ..PlanResult::default()
    }
}

fn fixture_roots(fixture: &Fixture) -> Vec<Root> {
    vec![
        Root::new(RootKind::Flag, &fixture.dir_root),
        Root::new(RootKind::BazelTestlogs, &fixture.zip_root),
    ]
}

/// A file watcher that sees nothing. FSEvents restarts a stream through fseventsd for every watch change, and a
/// score of test servers doing that at once on a loaded machine stalls each for tens of seconds. The tests that
/// wait for a file event take the platform's watcher back.
fn no_watch() -> state::Watch {
    Arc::new(|_| Ok(Box::new(notify::NullWatcher)))
}

/// A file watcher that the test drives. It keeps the directories that the server watches, and it delivers an event
/// the way a platform watcher that is not recursive does: only for a path in a watched directory. The test can hold
/// each change of the watched directories, the way a slow restart of an FSEvents stream holds it, and it can make the
/// watcher refuse a directory.
#[derive(Clone, Default)]
struct DrivenWatch {
    events: Arc<Mutex<Option<state::WatchEvents>>>,
    state: Arc<DrivenState>,
}

#[derive(Default)]
struct DrivenState {
    watched: Mutex<BTreeSet<PathBuf>>,
    refused: Mutex<BTreeSet<PathBuf>>,
    /// Each directory the server asked to watch, once for each time it asked.
    asked: Mutex<Vec<PathBuf>>,
    held: Mutex<bool>,
    released: Condvar,
    /// The changes that wait for the release.
    waiting: AtomicUsize,
}

impl DrivenWatch {
    fn watch(&self) -> state::Watch {
        let driven = self.clone();
        Arc::new(move |events| {
            *driven.events.lock().expect("the events lock") = Some(events);
            Ok(Box::new(DrivenWatcher(Arc::clone(&driven.state))))
        })
    }

    /// Delivers an event and answers true, or answers false when a path of the event is in no watched directory. A
    /// rescan notice names no path, so it is always delivered.
    fn send(&self, event: notify::Event) -> bool {
        let covered = {
            let watched = self.state.watched.lock().expect("the watched lock");
            event
                .paths
                .iter()
                .all(|path| path.parent().is_some_and(|parent| watched.contains(parent)))
        };
        if covered {
            let events = self.events.lock().expect("the events lock");
            let events = events.as_ref().expect("the server started its watcher");
            events.send(Ok(event)).expect("the watch loop receives");
        }
        covered
    }

    fn watches(&self, dir: &Path) -> bool {
        self.state.watched.lock().expect("the watched lock").contains(dir)
    }

    /// Makes the watcher refuse the directory from now on.
    fn refuse(&self, dir: &Path) {
        self.state.refused.lock().expect("the refused lock").insert(dir.to_path_buf());
    }

    /// How many times the server asked to watch the directory.
    fn asked(&self, dir: &Path) -> usize {
        self.state
            .asked
            .lock()
            .expect("the asked lock")
            .iter()
            .filter(|asked| *asked == dir)
            .count()
    }

    /// Holds each later change of the watched directories until [DrivenWatch::release].
    fn hold(&self) {
        *self.state.held.lock().expect("the held lock") = true;
    }

    fn release(&self) {
        *self.state.held.lock().expect("the held lock") = false;
        self.state.released.notify_all();
    }

    /// Returns once a change of the watched directories waits for the release.
    async fn held_change(&self) {
        let deadline = tokio::time::Instant::now() + Duration::from_secs(15);
        while self.state.waiting.load(Ordering::SeqCst) == 0 {
            assert!(
                tokio::time::Instant::now() < deadline,
                "no change of the watched directories within 15 s"
            );
            tokio::time::sleep(Duration::from_millis(5)).await;
        }
    }
}

impl DrivenState {
    fn wait_while_held(&self) {
        let mut held = self.held.lock().expect("the held lock");
        if !*held {
            return;
        }
        self.waiting.fetch_add(1, Ordering::SeqCst);
        while *held {
            held = self.released.wait(held).expect("the held lock");
        }
        self.waiting.fetch_sub(1, Ordering::SeqCst);
    }
}

/// The watcher that [DrivenWatch] hands to the server.
struct DrivenWatcher(Arc<DrivenState>);

impl notify::Watcher for DrivenWatcher {
    fn new<F: notify::EventHandler>(_: F, _: notify::Config) -> notify::Result<Self> {
        Err(notify::Error::generic("a driven watcher is made by its test"))
    }

    fn watch(&mut self, path: &Path, _: notify::RecursiveMode) -> notify::Result<()> {
        self.0.wait_while_held();
        self.0.asked.lock().expect("the asked lock").push(path.to_path_buf());
        if self.0.refused.lock().expect("the refused lock").contains(path) {
            return Err(notify::Error::generic("the test refuses this directory"));
        }
        self.0.watched.lock().expect("the watched lock").insert(path.to_path_buf());
        Ok(())
    }

    fn unwatch(&mut self, path: &Path) -> notify::Result<()> {
        self.0.wait_while_held();
        self.0.watched.lock().expect("the watched lock").remove(path);
        Ok(())
    }

    fn kind() -> notify::WatcherKind {
        notify::WatcherKind::NullWatcher
    }
}

fn test_settings(scratch: &Scratch, roots: Vec<Root>) -> Settings {
    let mut settings = Settings::new(scratch.dir(), roots);
    settings.watch = no_watch();
    settings.repo_root = Some(scratch.dir());
    settings.site_dir = Some(scratch.dir().join("air-site"));
    settings.stale_after = Duration::from_secs(60);
    settings.debounce = Duration::from_millis(30);
    settings.rescan_interval = Duration::from_hours(1);
    settings.tail_interval = Duration::from_millis(50);
    settings
}

/// A server with its watch loop running, answering requests without a socket.
struct TestServer {
    server: Arc<Server>,
    cancel: CancellationToken,
}

impl Drop for TestServer {
    fn drop(&mut self) {
        self.cancel.cancel();
        self.server.scanner.close();
    }
}

/// Starts a server over the settings, and returns once its watcher thread watches what the first scan found.
async fn start_server(settings: Settings) -> TestServer {
    let server = Server::new(settings);
    let cancel = CancellationToken::new();
    tokio::spawn(Arc::clone(&server).watch_loop(cancel.clone()));
    let served = TestServer { server, cancel };
    served.settle().await;
    served
}

struct Answer {
    status: StatusCode,
    headers: HeaderMap,
    body: Vec<u8>,
}

impl Answer {
    fn text(&self) -> String {
        String::from_utf8_lossy(&self.body).into_owned()
    }

    fn header(&self, name: header::HeaderName) -> &str {
        self.headers.get(name).and_then(|value| value.to_str().ok()).unwrap_or_default()
    }

    fn json(&self) -> Value {
        serde_json::from_slice(&self.body).unwrap_or_else(|error| panic!("{} answered {}: {error}", self.status, self.text()))
    }
}

/// A request addressed to the loopback, as a browser on this machine sends it, with the given headers on top.
fn request(method: Method, uri: &str, headers: &[(&str, &str)], body: Body) -> Request<Body> {
    let mut builder = Request::builder().method(method).uri(uri);
    if !headers.iter().any(|(name, _)| name.eq_ignore_ascii_case("host")) {
        builder = builder.header(header::HOST, "127.0.0.1:7357");
    }
    for (name, value) in headers {
        builder = builder.header(*name, *value);
    }
    builder.body(body).expect("a well-formed request")
}

impl TestServer {
    async fn send(&self, request: Request<Body>) -> Answer {
        let response = router(Arc::clone(&self.server))
            .oneshot(request)
            .await
            .unwrap_or_else(|never| match never {});
        let status = response.status();
        let headers = response.headers().clone();
        let body = axum::body::to_bytes(response.into_body(), usize::MAX)
            .await
            .expect("read the body")
            .to_vec();
        Answer { status, headers, body }
    }

    async fn get(&self, uri: &str, headers: &[(&str, &str)]) -> Answer {
        self.send(request(Method::GET, uri, headers, Body::empty())).await
    }

    async fn list_runs(&self) -> Value {
        let answer = self.get(RUNS_ROUTE, &[]).await;
        assert_eq!(answer.status, StatusCode::OK, "{}", answer.text());
        answer.json()
    }

    async fn scan(&self) {
        self.server.blocking(Server::scan).await;
    }

    /// Returns once the watcher thread watches what the last scan asked for and owes no scan.
    async fn settle(&self) {
        while !self.server.watches_settled() {
            tokio::time::sleep(Duration::from_millis(5)).await;
        }
    }

    /// Opens the event stream and answers its events, after `ready`.
    async fn subscribe(&self) -> Events {
        let response = router(Arc::clone(&self.server))
            .oneshot(request(Method::GET, EVENTS_ROUTE, &[], Body::empty()))
            .await
            .unwrap_or_else(|never| match never {});
        assert_eq!(
            response.headers().get(header::CONTENT_TYPE).map(header::HeaderValue::as_bytes),
            Some(&b"text/event-stream"[..])
        );
        let status = response.status();
        let headers = response.headers().clone();
        let (sender, receiver) = mpsc::unbounded_channel();
        let mut body = response.into_body().into_data_stream();
        let reader = tokio::spawn(async move {
            let mut buffer = String::new();
            while let Some(Ok(chunk)) = body.next().await {
                buffer.push_str(&String::from_utf8_lossy(&chunk));
                while let Some(end) = buffer.find("\n\n") {
                    let frame: String = buffer.drain(..end + 2).collect();
                    let (mut name, mut data) = (String::new(), String::new());
                    for line in frame.lines() {
                        if let Some(value) = line.strip_prefix("event: ") {
                            name = value.to_owned();
                        } else if let Some(value) = line.strip_prefix("data: ") {
                            data = value.to_owned();
                        }
                    }
                    if !name.is_empty() && sender.send(SseEvent { name, data }).is_err() {
                        return;
                    }
                }
            }
        });
        let mut events = Events {
            receiver,
            reader,
            opened: Answer {
                status,
                headers,
                body: Vec::new(),
            },
            ready: None,
        };
        let ready = events.wait_for(&["ready"]).await;
        assert!(ready.data.contains("generation"), "ready carried {}", ready.data);
        events.ready = Some(ready);
        events
    }
}

#[derive(Debug)]
struct SseEvent {
    name: String,
    data: String,
}

struct Events {
    receiver: mpsc::UnboundedReceiver<SseEvent>,
    reader: tokio::task::JoinHandle<()>,
    /// The head of the stream's response, with no body.
    opened: Answer,
    /// The first frame of the stream.
    ready: Option<SseEvent>,
}

impl Drop for Events {
    fn drop(&mut self) {
        self.reader.abort();
    }
}

impl Events {
    /// The next event that has one of the names.
    async fn wait_for(&mut self, names: &[&str]) -> SseEvent {
        let next = async {
            loop {
                match self.receiver.recv().await {
                    Some(event) if names.contains(&event.name.as_str()) => return event,
                    Some(_) => {}
                    None => panic!("the stream ended before {names:?}"),
                }
            }
        };
        tokio::time::timeout(Duration::from_secs(15), next)
            .await
            .unwrap_or_else(|_| panic!("none of {names:?} within 15 s"))
    }

    /// The next `run-appended` that names the run. A journal can grow in several writes, so the announcements of
    /// other runs are skipped.
    async fn wait_for_run(&mut self, run_id: &str) {
        let want = format!(r#"{{"runId":"{run_id}"}}"#);
        while self.wait_for(&["run-appended"]).await.data != want {}
    }
}

/// The scenario of the listing that matches.
fn scenario_by(runs: &Value, matches: impl Fn(&Value) -> bool) -> Value {
    runs["runs"]
        .as_array()
        .into_iter()
        .flatten()
        .flat_map(|run| run["scenarios"].as_array().into_iter().flatten())
        .find(|scenario| matches(scenario))
        .cloned()
        .unwrap_or_else(|| panic!("no scenario matches in {runs}"))
}

fn is_zip(scenario: &Value) -> bool {
    scenario["source"]["kind"] == "zip"
}

fn str_of(value: &Value) -> &str {
    value.as_str().unwrap_or_default()
}

// --- the command line ----------------------------------------------------------------------------------------

#[derive(Parser)]
struct ServeCli {
    #[command(flatten)]
    args: ServeArgs,
}

fn serve_args(arguments: &[&str]) -> Result<ServeArgs, clap::Error> {
    ServeCli::try_parse_from(std::iter::once("serve").chain(arguments.iter().copied())).map(|cli| cli.args)
}

/// Collects what the command line prints, a line at a time.
#[derive(Clone, Default)]
struct Captured(Arc<Mutex<Vec<String>>>);

impl Captured {
    fn log(&self) -> Log {
        let lines = Arc::clone(&self.0);
        Arc::new(move |line| {
            lines.lock().expect("the captured lock").push(line.to_owned());
        })
    }

    fn lines(&self) -> Vec<String> {
        self.0.lock().expect("the captured lock").clone()
    }
}

fn test_program() -> DetachProgram {
    DetachProgram {
        exe: PathBuf::from("/nonexistent/air-trace"),
        leading_args: vec!["serve".into()],
    }
}

/// Runs the command line over a checkout and a runtime root of the test's own, never the machine's.
async fn run_serve(arguments: &[&str], scratch: &Scratch, cancel: CancellationToken, out: &Captured, err: &Captured) -> u8 {
    let args = match serve_args(arguments) {
        Ok(args) => args,
        Err(error) => return u8::try_from(error.exit_code()).unwrap_or(1),
    };
    let context = Context {
        repo_root: Ok(scratch.dir()),
        runtime_root: Ok(scratch.dir()),
    };
    let streams = Streams {
        out: out.log(),
        err: err.log(),
    };
    serve(args, &test_program(), context, cancel, streams).await
}
