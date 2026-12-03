//! The self-leased run: its lease, its receipt, its journal and its interrupt.

use pretty_assertions::assert_eq;

use super::*;

/// `run --lane ui` without a receipt, which must refuse with `code` and `exit`.
async fn refused_self_leased_ui_run(fixture: &Fixture, code: &str, exit: Exit) -> Refusal {
    let (result, _) = run_for_verdict(fixture, &["--lane", "ui"], None).await;
    refused_with(result, code, exit)
}

/// The regression of 2026-09-27: a run with no receipt whose daemon start never passes its health poll gives its
/// lease back, because the start retired the run it launched. Without that retire the slot keeps the run, the
/// release refuses, and the lease stays held with no verb that frees it.
#[tokio::test]
async fn a_self_leased_run_whose_daemon_never_answers_gives_its_lease_back() {
    let fixture = Fixture::with_environment(&[("USER", "suite-user")]).await;
    fixture.on("df", answer_text(PLENTIFUL_DF));
    let prep = fixture.prepared().await;
    fixture.install_happy_guest();
    fixture.install_slot_double(None);
    // No daemon is recorded, so the iteration starts one, and a start asks the readiness gate first.
    fixture.mark_ready().await;
    {
        let mut script = fixture.daemon.script();
        script.status_code = Some(500);
        script.launch_digest = prep.launch_digest.clone();
    }
    let recorded = Recorded::start(&fixture.host.reporter);
    refused_self_leased_ui_run(&fixture, "daemon_unreachable", Exit::UNAVAILABLE).await;
    // A start's refusal is the run's answer, so the release says what became of the lease in its own phase: a
    // release that failed would finish that phase with `release_failed`.
    let release: Vec<Value> = recorded
        .data_of::<Value>(Kind::Phase)
        .into_iter()
        .filter(|phase| phase["phase"] == json!("release"))
        .collect();
    assert!(
        release.last().is_some_and(|phase| phase["state"] == json!("finished")),
        "{release:?}"
    );
    require_unleased(&fixture);
    assert_eq!(fixture.channel().calls_containing("vm-guest-agent cancel").len(), 1);
}

// A run with no receipt leases a worker under `<user>-run-<uuid>`, runs the iteration on it, and gives it back. The
// verdict says so in the data and in the published verdict, because the lease is the one thing the caller did not
// hold.
#[tokio::test]
async fn a_run_without_a_receipt_leases_a_worker_and_gives_it_back() {
    let fixture = self_leased_fixture(passing_run_lines("it-40")).await;
    let (result, verdict) = run_for_verdict(&fixture, &["--lane", "ui"], None).await;
    let data = run_data(&result.unwrap().data);
    assert_eq!(data.iteration_id, "it-40");
    let lease = data.lease.expect("the data carries the lease");
    assert!(
        lease.holder.starts_with("suite-user-run-") && lease.holder.len() > "suite-user-run-".len(),
        "{}",
        lease.holder
    );
    assert_eq!(lease.worker, fixture.worker);
    assert_eq!(lease.disposition, LeaseDisposition::Released);
    assert_eq!(lease.lease_file, None);
    let taken = verdict.and_then(|verdict| verdict.lease).expect("the verdict names the lease");
    assert_eq!(taken.workers, std::slice::from_ref(&fixture.worker));
    assert!(taken.released());
    assert_eq!(taken.receipts, Vec::<String>::new());
    require_unleased(&fixture);
}

// A run keeps a journal under `runs/<runId>`, named by the holder of its lease, from `runStarted` to `runFinished`,
// with the phases and the daemon's records in between, in order.
#[tokio::test]
async fn a_run_keeps_a_journal_named_by_its_holder() {
    let fixture = self_leased_fixture(passing_run_lines("it-42")).await;
    let (result, _) = run_for_verdict(&fixture, &["--lane", "ui"], None).await;
    let holder = run_data(&result.unwrap().data).lease.unwrap().holder;
    let journal = std::fs::read_to_string(fixture.settings.runtime_root.join("runs").join(&holder).join("events.ndjson"))
        .unwrap_or_else(|error| panic!("no journal for {holder}: {error}"));
    let kinds: Vec<String> = journal
        .lines()
        .map(|line| {
            let record: Value = serde_json::from_str(line).unwrap_or_else(|_| panic!("a torn record {line:?}"));
            let kind = record["event"].as_str().unwrap().to_owned();
            if kind == "phase" {
                format!(
                    "{kind}:{}:{}",
                    record["data"]["phase"].as_str().unwrap(),
                    record["data"]["state"].as_str().unwrap()
                )
            } else {
                kind
            }
        })
        .collect();
    let joined = kinds.join(" ");
    for want in [
        "runStarted runPlanned",
        "phase:lease:started",
        "phase:iteration:finished",
        "iterationReported",
        "phase:release:finished",
        "runFinished",
    ] {
        assert!(joined.contains(want), "the journal lacks {want:?}: {joined}");
    }
    assert!(joined.starts_with("runStarted") && joined.ends_with("runFinished"), "{joined}");
}

// A red run still gives the worker back: the lease is released before the verdict, and the verdict carries what
// became of it.
#[tokio::test]
async fn a_self_leased_run_releases_the_worker_when_the_tests_fail() {
    let fixture = self_leased_fixture(failing_run("it-41")).await;
    let failure = refused_self_leased_ui_run(&fixture, "tests_failed", Exit::TESTS_FAILED).await;
    assert_eq!(
        run_data(&details(&failure)).lease.map(|lease| lease.disposition),
        Some(LeaseDisposition::Released)
    );
    require_unleased(&fixture);
}

// An iteration that ends in a refusal of its own, here a busy daemon, releases the worker too.
#[tokio::test]
async fn a_self_leased_run_releases_the_worker_when_the_iteration_refuses() {
    let fixture = self_leased_fixture(Vec::new()).await;
    fixture.daemon.script().conflict = Some(json!({"reason": "busy"}));
    refused_self_leased_ui_run(&fixture, "daemon_busy", Exit::TEMP_FAIL).await;
    require_unleased(&fixture);
}

// A selection the controller refuses is refused before a worker is leased, so it costs the pool nothing.
#[tokio::test]
async fn a_self_leased_run_refuses_its_selection_before_it_leases() {
    let fixture = self_leased_fixture(Vec::new()).await;
    suite_catalog(fixture.root());
    let (result, _) = run_for_verdict(&fixture, &["flow-java-to-kotlin"], None).await;
    assert_eq!(refusal(result).code, "no_affected_suite");
    require_unleased(&fixture);
    assert!(!fixture.daemon.saw_request("/run"), "a refused selection reached the daemon");
}

// An interrupt while the iteration is in flight keeps the lease, as `shard` does: a release proves no run is active,
// which is not true here. The refusal names the receipt that frees the worker.
#[tokio::test]
async fn an_interrupted_self_leased_run_keeps_its_lease_and_names_the_receipt() {
    let fixture = self_leased_fixture(passing_run_lines("it-42")).await;
    let block = tokio_util::sync::CancellationToken::new();
    fixture.daemon.script().block = Some(block.clone());
    // The interrupt arrives once the iteration is in flight: the daemon holds the `/run` open until then.
    let interrupter = fixture.interrupt_after(&fixture.daemon, "POST /run");
    let (result, _) = run_for_verdict(&fixture, &["--lane", "ui"], None).await;
    interrupter.await.unwrap();
    block.cancel();
    let failure = refused_with(result, "run_interrupted", Exit::SOFTWARE);
    let held: RunLease = serde_json::from_value(details(&failure)["lease"].clone()).unwrap();
    assert_eq!(held.disposition, LeaseDisposition::Kept);
    let receipt = held.lease_file.expect("the kept lease names its receipt");
    assert!(
        failure.message.contains(&format!("--lease-file {receipt} lease release")),
        "{:?}",
        failure.message
    );
    assert!(failure.message.starts_with("SIGINT abandoned the run"), "{:?}", failure.message);
    assert!(
        fixture.settings.lease_path(&held.worker).exists(),
        "the worker is still leased so the caller can free it"
    );
}

// The interrupt drops the iteration in flight before its own removal, and the kept lease means no release follows;
// the secret file is removed all the same, before the refusal is answered.
#[tokio::test]
async fn an_interrupted_self_leased_run_still_removes_its_secret() {
    let fixture = self_leased_fixture(passing_run_lines("it-43")).await;
    let block = tokio_util::sync::CancellationToken::new();
    fixture.daemon.script().block = Some(block.clone());
    let interrupter = fixture.interrupt_after(&fixture.daemon, "POST /run");
    fixture.stdin.feed(b"central-login-export-from-a-pipe-0123456789");
    let (result, _) = run_for_verdict(&fixture, &["--lane", "ui", "--test-env", "AIR_LIVE_CENTRAL_LOGIN=@-"], None).await;
    interrupter.await.unwrap();
    block.cancel();
    let failure = refusal(result);
    assert_eq!(failure.code, "run_interrupted");
    let held: RunLease = serde_json::from_value(details(&failure)["lease"].clone()).unwrap();
    assert_eq!(held.disposition, LeaseDisposition::Kept);
    let directory = &fixture.settings.vm_run_secrets;
    let lines = fixture.channel().lines();
    let written = lines
        .iter()
        .position(|line| line.contains(&format!("exec cat > \"$1\" sh {directory}/AIR_LIVE_CENTRAL_LOGIN")))
        .unwrap_or_else(|| panic!("the secret was never written: {lines:#?}"));
    let removed = lines
        .iter()
        .position(|line| line.contains(&format!("/bin/rm -f -- {directory}/AIR_LIVE_CENTRAL_LOGIN")))
        .unwrap_or_else(|| panic!("the interrupt left the secret in the guest: {lines:#?}"));
    assert!(written < removed, "{lines:#?}");
    let removal = fixture
        .channel()
        .options_for_call_containing("/bin/rm -f --")
        .expect("the removal ran");
    assert!(
        removal.survives_interrupt(),
        "the interrupt service would signal the removal at once"
    );
    // No release ran: the lease is kept, so the whole directory is not removed.
    assert!(!fixture.channel().saw_call_containing("/bin/rm -rf --"), "{lines:#?}");
}
