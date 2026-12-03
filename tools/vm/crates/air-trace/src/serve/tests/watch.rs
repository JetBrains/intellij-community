//! The watch of the roots: the runs change, the platform watcher and the append of a running bundle.

use pretty_assertions::assert_eq;

use super::*;

// --- events --------------------------------------------------------------------------------------------------

/// A bundle appearing under a root is announced by the watcher alone: the periodic rescan is an hour away. It is
/// created the way a recorder creates one, a directory at a time and then its files. Only the first directory raises
/// an event, and its file is written while the watch of the new directories is still in progress. So the scan that
/// follows the new watch must find the bundle.
#[tokio::test(flavor = "multi_thread")]
async fn runs_changed_is_sent_when_a_bundle_appears() {
    let fixture = new_fixture();
    let driven = DrivenWatch::default();
    let mut settings = test_settings(&fixture.scratch, fixture_roots(&fixture));
    settings.watch = driven.watch();
    let served = start_server(settings).await;
    let before = served.list_runs().await["generation"].as_u64().expect("a generation");
    let mut events = served.subscribe().await;

    // The scan watches the real paths of a root, as the platform's watcher reports them.
    let run_dir = real(&fixture.dir_root).join("run-new");
    let fresh = run_dir.join("AirNewTest").join("new-scenario");
    driven.hold();
    fs::create_dir_all(&fresh).expect("create the bundle's directories");
    assert!(
        driven.send(notify::Event::new(EventKind::Create(CreateKind::Folder)).add_path(run_dir.clone())),
        "the root is watched"
    );
    driven.held_change().await;
    write_file(&fresh.join(SPANS_FILE), b"");
    driven.release();
    let id = bundle_id(SourceKind::Dir, &real(&fresh).to_string_lossy(), "");

    loop {
        let event = events.wait_for(&["runs-changed"]).await;
        let payload: Value = serde_json::from_str(&event.data).expect("runs-changed carries JSON");
        if served.server.current().is_some_and(|current| current.found.by_id.contains_key(&id)) {
            assert!(
                payload["generation"].as_u64() > Some(before),
                "runs-changed carried {payload}, not past {before}"
            );
            break;
        }
    }
    served.settle().await;
    for dir in [&run_dir, &run_dir.join("AirNewTest")] {
        assert!(driven.watches(dir), "{} is watched", dir.display());
    }
}

/// The platform's file watcher reports a directory created in a watched root, and the server announces the bundle in
/// it. FSEvents can deliver an event a minute late, or not at all, when much else changes files on the machine, so the
/// test is left out of the gate. Run it with `cargo test -p air-trace --lib serve:: -- --ignored`.
#[tokio::test(flavor = "multi_thread")]
#[ignore = "it waits for the platform's file watcher, which falls behind under file churn"]
async fn the_platform_watcher_announces_a_new_bundle() {
    let fixture = new_fixture();
    let mut settings = test_settings(&fixture.scratch, fixture_roots(&fixture));
    settings.watch = native_watch();
    let served = start_server(settings).await;
    let mut events = served.subscribe().await;

    let fresh = fixture.dir_root.join("run-new").join("AirNewTest").join("new-scenario");
    fs::create_dir_all(&fresh).expect("create the bundle's directories");
    write_file(&fresh.join(SPANS_FILE), b"");
    let id = bundle_id(SourceKind::Dir, &real(&fresh).to_string_lossy(), "");
    loop {
        events.wait_for(&["runs-changed"]).await;
        if served.server.current().is_some_and(|current| current.found.by_id.contains_key(&id)) {
            return;
        }
    }
}

/// Lines appended to a running bundle go out as `bundle-append`, which names the bundle and carries complete lines.
#[tokio::test(flavor = "multi_thread")]
async fn bundle_append_carries_the_new_lines_of_a_running_bundle() {
    let fixture = new_fixture();
    let served = start_server(test_settings(&fixture.scratch, fixture_roots(&fixture))).await;
    let running = scenario_by(&served.list_runs().await, |scenario| scenario["status"] == "running");
    let mut events = served.subscribe().await;

    let logs_path = fixture.running_dir.join(LOGS_FILE);
    let mut logs = fs::OpenOptions::new().append(true).open(&logs_path).expect("open the logs");
    // The second line arrives in two writes, so the first poll may see half of it; half a line is never sent.
    io::Write::write_all(&mut logs, b"{\"appended\":1}\n{\"appen").expect("append");
    tokio::time::sleep(Duration::from_millis(150)).await;
    io::Write::write_all(&mut logs, b"ded\":2}\n").expect("append");
    drop(logs);

    let mut lines = Vec::new();
    while lines.len() < 2 {
        let event = events.wait_for(&["bundle-append"]).await;
        let appended: Value = serde_json::from_str(&event.data).expect("bundle-append carries JSON");
        assert_eq!((&appended["id"], &appended["file"]), (&running["id"], &json!(LOGS_FILE)));
        assert!(appended.get("offset").is_none(), "no reader asks where a batch starts: {appended}");
        lines.extend(
            appended["lines"]
                .as_array()
                .into_iter()
                .flatten()
                .map(|line| str_of(line).to_owned()),
        );
    }
    assert_eq!(lines, vec![r#"{"appended":1}"#, r#"{"appended":2}"#]);
}
