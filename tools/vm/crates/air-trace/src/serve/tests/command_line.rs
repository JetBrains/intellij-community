//! The serve verb: its command line, its cancel and its idle exit.

use pretty_assertions::assert_eq;

use super::*;

/// It listens on the port it was given, prints where, serves, and exits 0 when its cancel ends, which is what
/// SIGINT does to it.
#[tokio::test(flavor = "multi_thread")]
async fn serve_serves_until_it_is_cancelled() {
    let scratch = Arc::new(Scratch::default());
    let traces = scratch.dir();
    let traces_arg = traces.to_string_lossy().into_owned();
    let cancel = CancellationToken::new();
    let (out, err) = (Captured::default(), Captured::default());
    let running = {
        let (scratch, cancel, out, err) = (Arc::clone(&scratch), cancel.clone(), out.clone(), err.clone());
        tokio::spawn(async move {
            run_serve(
                &["--port", "0", "--no-default-roots", "--root", &traces_arg],
                &scratch,
                cancel,
                &out,
                &err,
            )
            .await
        })
    };
    let first = tokio::time::timeout(Duration::from_secs(10), async {
        loop {
            if let Some(first) = out.lines().first().cloned() {
                return first;
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
    })
    .await
    .unwrap_or_else(|_| panic!("serve printed nothing; stderr {:?}", err.lines()));
    let address = first
        .strip_prefix("air-trace serve: ")
        .filter(|address| address.starts_with("http://127.0.0.1:") && address.ends_with("/air/runs"))
        .unwrap_or_else(|| panic!("serve announced {first:?}"));
    let port: u16 = address
        .trim_start_matches("http://127.0.0.1:")
        .trim_end_matches("/air/runs")
        .parse()
        .expect("a port");
    let answers = tokio::task::spawn_blocking(move || probe_viewer(port, Duration::from_secs(5)))
        .await
        .expect("the probe ran");
    assert!(answers, "the server does not answer");
    let body = tokio::time::timeout(
        Duration::from_secs(10),
        tokio::task::spawn_blocking(move || service::http_get(port, RUNS_ROUTE)),
    )
    .await
    .expect("the listing did not answer")
    .expect("the listing was read");
    let runs: Value = serde_json::from_str(&body).expect("the listing is JSON");
    assert_eq!(runs["roots"].as_array().map(Vec::len), Some(1), "{runs}");
    assert_eq!(runs["roots"][0]["path"], json!(traces.to_string_lossy()));
    cancel.cancel();
    let code = tokio::time::timeout(Duration::from_secs(10), running)
        .await
        .unwrap_or_else(|_| panic!("serve did not stop within 10 s of its cancel; the grace is {SHUTDOWN_GRACE:?}"))
        .expect("serve did not panic");
    assert_eq!(code, 0, "stderr {:?}", err.lines());
}

#[tokio::test(flavor = "multi_thread")]
async fn serve_refuses_a_malformed_command_line() {
    let scratch = Scratch::default();
    for arguments in [
        &["extra"][..],
        &["--no-default-roots"][..],
        &["--port", "x"][..],
        &["--idle-exit", "soon"][..],
    ] {
        let (out, err) = (Captured::default(), Captured::default());
        let code = run_serve(arguments, &scratch, CancellationToken::new(), &out, &err).await;
        assert_eq!(code, 2, "{arguments:?}");
    }
}

#[test]
fn an_idle_exit_reads_back_what_detach_writes() {
    for (given, want) in [
        ("30m", Duration::from_mins(30)),
        ("2s", Duration::from_secs(2)),
        ("0", Duration::ZERO),
    ] {
        let parsed = parse_duration(given).expect("a duration");
        assert_eq!(parsed, want, "{given}");
        assert_eq!(parse_duration(&format_duration(parsed)), Ok(parsed), "{given} written back");
    }
    assert_eq!(parse_duration("300ms"), Ok(Duration::from_millis(300)));
}
