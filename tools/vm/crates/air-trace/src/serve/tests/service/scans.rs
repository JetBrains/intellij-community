//! The scan of the runs directory: a run before its journal, a rescan, a removed watch, a refused directory and the VM runs root.

use pretty_assertions::assert_eq;

use super::*;

/// A server over the runs directory of a new scratch, which a driven watch observes, and a subscription to its events.
async fn driven_runs() -> (Scratch, PathBuf, DrivenWatch, TestServer, Events) {
    let scratch = Scratch::default();
    let runs_dir = scratch.dir();
    let driven = DrivenWatch::default();
    let served = start_server(driven_settings(&scratch, &runs_dir, &driven)).await;
    let events = served.subscribe().await;
    (scratch, runs_dir, driven, served, events)
}

/// The controller creates a run's directory before its journal, so a scan can see the directory alone. The directory
/// is then watched: the creation of the journal raises an event, and the run is announced.
#[tokio::test(flavor = "multi_thread")]
async fn a_run_directory_seen_before_its_journal_is_watched() {
    let (_scratch, runs_dir, driven, served, mut events) = driven_runs().await;

    fs::create_dir_all(runs_dir.join("run-2")).expect("create the run's directory");
    served.scan().await;
    served.settle().await;
    let journal = write_journal(&runs_dir, "run-2", &[run_started("run-2", "run", &[])]);
    assert!(
        driven.send(notify::Event::new(EventKind::Create(CreateKind::File)).add_path(journal)),
        "the run's directory without a journal is not watched"
    );
    events.wait_for_run("run-2").await;
}

/// A watcher that dropped events sends a rescan notice, which names no path. The notice starts a scan, and the scan
/// announces a run whose own event was lost.
#[tokio::test(flavor = "multi_thread")]
async fn a_rescan_notice_of_the_watcher_starts_a_scan() {
    let (_scratch, runs_dir, driven, _served, mut events) = driven_runs().await;

    write_journal(&runs_dir, "run-2", &[run_started("run-2", "run", &[])]);
    assert!(driven.send(notify::Event::new(EventKind::Other).set_flag(Flag::Rescan)));
    events.wait_for_run("run-2").await;
}

/// With no file event at all, the poll announces a new run: one whose journal comes with its directory, and one whose
/// directory a scan saw before its journal.
#[tokio::test(flavor = "multi_thread")]
async fn a_new_run_is_announced_without_a_file_event() {
    let scratch = Scratch::default();
    let runs_dir = scratch.dir();
    let served = start_server(runs_settings(&scratch, &runs_dir)).await;
    let mut events = served.subscribe().await;

    write_journal(&runs_dir, "run-2", &[run_started("run-2", "run", &[])]);
    events.wait_for_run("run-2").await;

    fs::create_dir_all(runs_dir.join("run-3")).expect("create the run's directory");
    served.scan().await;
    served.settle().await;
    write_journal(&runs_dir, "run-3", &[run_started("run-3", "run", &[])]);
    events.wait_for_run("run-3").await;
}

/// On macOS every change of the watched directories restarts the stream, a removal too, and a change made during the
/// restart raises no event. So a removal is followed by a scan, which announces a run whose journal came in that
/// window.
#[tokio::test(flavor = "multi_thread")]
async fn a_scan_follows_the_removal_of_a_watch() {
    let scratch = Scratch::default();
    let runs_dir = scratch.dir();
    let waiting = runs_dir.join("run-3");
    fs::create_dir_all(&waiting).expect("create a run's directory");
    let driven = DrivenWatch::default();
    let served = start_server(driven_settings(&scratch, &runs_dir, &driven)).await;
    assert!(driven.watches(&waiting), "a run directory without a journal is watched");
    let mut events = served.subscribe().await;

    driven.hold();
    fs::remove_dir(&waiting).expect("remove the run's directory");
    served.scan().await;
    driven.held_change().await;
    write_journal(&runs_dir, "run-2", &[run_started("run-2", "run", &[])]);
    driven.release();
    events.wait_for_run("run-2").await;
    assert!(!driven.watches(&waiting), "the removed directory is no longer watched");
}

/// A directory that the watcher refuses is not tried again while the scans want it, so it does not restart the stream
/// at every scan. Once a scan no longer wants it, a later scan tries it again.
#[tokio::test(flavor = "multi_thread")]
async fn a_refused_directory_is_not_tried_at_every_scan() {
    let scratch = Scratch::default();
    let runs_dir = scratch.dir();
    let refused = runs_dir.join("run-3");
    fs::create_dir_all(&refused).expect("create a run's directory");
    let driven = DrivenWatch::default();
    driven.refuse(&refused);
    let served = start_server(driven_settings(&scratch, &runs_dir, &driven)).await;
    for _ in 0..3 {
        served.scan().await;
        served.settle().await;
    }
    assert_eq!(driven.asked(&refused), 1, "the refused directory is tried once");
    assert!(!driven.watches(&refused));

    fs::remove_dir(&refused).expect("remove the run's directory");
    served.scan().await;
    served.settle().await;
    fs::create_dir_all(&refused).expect("create the run's directory again");
    served.scan().await;
    served.settle().await;
    assert_eq!(driven.asked(&refused), 2, "a directory that comes back is tried again");
}

/// A scenario's zip under `runs/<runId>/traces/<iterationId>/` is found under the id the controller computes for
/// it, and a zip that arrives while the server runs is announced. Only the iteration's directory raises an event, and
/// the zip is written while the watch of that directory is still in progress, so the scan that follows the new watch
/// must find the zip.
#[tokio::test(flavor = "multi_thread")]
async fn the_vm_runs_root_finds_per_scenario_zips() {
    let fixture = new_fixture();
    let runtime_root = fixture.scratch.dir();
    let zipped = fs::read(&fixture.zip_path).expect("read the zip");
    let traces = runtime_root.join(VM_RUNS_DIR).join("run-1").join("traces");
    let first = traces.join("iter-1").join("001.zip");
    write_file(&first, &zipped);
    let roots = default_roots(None, Ok(&runtime_root));
    let mut settings = test_settings(&fixture.scratch, roots);
    let driven = DrivenWatch::default();
    settings.watch = driven.watch();
    let served = start_server(settings).await;
    let found = scenario_by(&served.list_runs().await, |_| true);
    let want = bundle_id(SourceKind::Zip, &real(&first).to_string_lossy(), str_of(&found["source"]["entry"]));
    assert_eq!(found["id"], json!(want), "the id of its real zip and entry");
    let mut events = served.subscribe().await;

    // The scan watches the real paths of a root, as the platform's watcher reports them.
    let iteration = real(&traces).join("iter-2");
    driven.hold();
    fs::create_dir_all(&iteration).expect("create the iteration's directory");
    assert!(
        driven.send(notify::Event::new(EventKind::Create(CreateKind::Folder)).add_path(iteration.clone())),
        "the traces directory of a run is watched"
    );
    driven.held_change().await;
    write_file(&iteration.join("001.zip"), &zipped);
    driven.release();
    loop {
        events.wait_for(&["runs-changed"]).await;
        if served.server.current().map_or(0, |current| current.found.bundles.len()) == 2 {
            return;
        }
    }
}
