//! The descriptor of the live and the light lanes, and a run of several lanes.

use pretty_assertions::assert_eq;

use super::*;

/// One green `run` of `argv` under `receipt`, which must build the guest descriptor `label` last.
async fn run_builds(fixture: &Fixture, argv: &[&str], receipt: &Path, label: &str) {
    let (result, _) = run_for_verdict(fixture, argv, Some(receipt)).await;
    result.unwrap();
    assert_eq!(fixture.bazel.built_labels().last().map(String::as_str), Some(label));
}

fn lanes_data(value: &Value) -> RunLanesData {
    serde_json::from_value(value.clone()).unwrap_or_else(|error| panic!("not lanes data ({error}): {value}"))
}

/// The committed lane document of the live lane `ui-live`, where the catalog of the fixture checkout puts the lane
/// documents.
fn commit_live_lane_document(fixture: &Fixture) {
    let document = json!({
        "schemaVersion": 2, "lane": "UI_LIVE", "launchProperties": [], "requirements": [], "agents": [],
        "registryAgents": [], "disabledPluginIds": [], "cliRuntimes": [],
        "services": {"jetBrainsCloud": "jba-jcp-emulator-1"},
        "live": {"loginInput": "AIR_LIVE_CENTRAL_LOGIN", "loginSource": "air login export", "proxyHosts": ["api.example.com"], "centralRuntime": "central",
            "centralPort": 19516, "centralAgents": ["codex", "claude-code", "junie"],
            "runtimes": [{"name": "claude", "environment": {"DISABLE_AUTOUPDATER": "1"}}, {"name": "junie", "environment": {}}],
            "projectUnpackRoot": "/tmp/air-ui-live/project"},
    });
    let root = crate::lane::lane_document_root(&fixture.settings)
        .unwrap()
        .expect("the Air lane table names a catalog");
    let directory = root.join(avl_wire::program::LANE_DOCUMENT_DIRECTORY);
    std::fs::create_dir_all(&directory).unwrap();
    std::fs::write(directory.join("ui-live.json"), document.to_string()).unwrap();
}

/// The refusal of a run of `ui-live` without the run input of its Central login, as the window of the live lane
/// compares it.
const LIVE_LOGIN_REFUSAL: &str = "the lane ui-live runs real agents on the JetBrains Central login, and the run has no run \
                                  input AIR_LIVE_CENTRAL_LOGIN; pipe the login into the run: `air login export | vm.cmd \
                                  run --lane ui-live --test-env AIR_LIVE_CENTRAL_LOGIN=@-`";

// The live lane runs on the Central login that the run hands its guest. A run of it without that run input is refused
// before the build, the lease and any guest command, under a receipt and self-leased, and the refusal names the
// command that pipes the login. Another secret is no login. With the login the same run reaches the daemon.
#[tokio::test]
async fn a_live_run_without_its_login_input_is_refused_before_any_build() {
    let (fixture, receipt) = run_outcome_fixture(passing_run_lines("it-31")).await;
    commit_live_lane_document(&fixture);
    let builds = fixture.bazel.build_calls();
    fixture.forget_calls();
    let other = fixture.settings.runtime_root.join("other");
    std::fs::write(&other, "another-secret-of-the-run-0123456789").unwrap();
    let other = format!("AIR_OTHER_SECRET=@{}", other.display());
    for argv in [vec!["--lane", "ui-live"], vec!["--lane", "ui-live", "--test-env", &other]] {
        let (result, verdict) = run_for_verdict(&fixture, &argv, Some(&receipt)).await;
        let failure = refusal(result);
        assert_eq!((failure.code.as_ref(), failure.exit), ("lane_live_input", Exit::USAGE), "{argv:?}");
        assert_eq!(failure.message, LIVE_LOGIN_REFUSAL);
        assert!(verdict.is_none());
    }
    assert_eq!(fixture.bazel.build_calls(), builds, "the refusal costs no build");
    assert_eq!(fixture.channel().lines(), Vec::<String>::new());
    assert!(!fixture.daemon.saw_request("POST /run"));

    fixture.stdin.feed(b"central-login-export-from-a-pipe-0123456789\n");
    let (result, _) = run_for_verdict(
        &fixture,
        &["--lane", "ui-live", "--test-env", "AIR_LIVE_CENTRAL_LOGIN=@-"],
        Some(&receipt),
    )
    .await;
    result.unwrap();
    assert!(fixture.daemon.saw_request("POST /run"), "a run with its login reaches the daemon");

    let fixture = self_leased_fixture(Vec::new()).await;
    commit_live_lane_document(&fixture);
    let (result, _) = run_for_verdict(&fixture, &["--lane", "ui-live"], None).await;
    assert_eq!(refusal(result).message, LIVE_LOGIN_REFUSAL);
    require_unleased(&fixture);
    assert!(!fixture.daemon.saw_request("/run"), "a refused live run reached the daemon");
}

// A host-only worker has no network, so a live run on it serves the proxy socket that the worker mounts and says at its
// end what the guest asked for. A run of another lane serves nothing. The socket file stays in both cases.
#[cfg(unix)]
#[tokio::test]
async fn a_live_run_on_a_host_only_worker_serves_the_proxy_until_its_end() {
    let fixture = Fixture::over_apple_container(&[("USER", "suite-user")]).await;
    let (fixture, receipt) = warm_run_fixture(fixture, passing_run_lines("it-41")).await;
    commit_live_lane_document(&fixture);
    let socket = fixture.settings.container_proxy_socket_path(&fixture.worker);
    assert!(
        std::os::unix::net::UnixStream::connect(&socket).is_err(),
        "nothing serves the socket before the run"
    );
    fixture.stdin.feed(b"central-login-export-from-a-pipe-0123456789\n");

    let (result, _) = run_for_verdict(
        &fixture,
        &["--lane", "ui-live", "--test-env", "AIR_LIVE_CENTRAL_LOGIN=@-"],
        Some(&receipt),
    )
    .await;

    result.unwrap();
    let note = "live proxy: the guest reached no host";
    assert!(fixture.stderr.text().contains(note), "{}", fixture.stderr.text());
    assert!(socket.exists() && std::os::unix::net::UnixStream::connect(&socket).is_err());

    let fixture = Fixture::over_apple_container(&[("USER", "suite-user")]).await;
    let (fixture, receipt) = warm_run_fixture(fixture, passing_run_lines("it-42")).await;
    commit_live_lane_document(&fixture);
    run_for_verdict(&fixture, &["--lane", "ui"], Some(&receipt)).await.0.unwrap();
    assert!(!fixture.stderr.text().contains("live proxy"), "{}", fixture.stderr.text());
}

// A run that holds the live lane builds the descriptor of the live lane, which adds its CLIs, and a run of another lane
// builds the one of the lanes. The live CLIs are a target and not a build option, so neither build needs an option of
// its own.
#[tokio::test]
async fn a_live_run_builds_the_live_descriptor_and_another_run_the_one_of_the_lanes() {
    let (fixture, receipt) = run_outcome_fixture(Vec::new()).await;
    assert_eq!(fixture.settings.guest_os, GuestOs::Linux);
    commit_live_lane_document(&fixture);
    fixture.queue_runs(vec![passing_run_lines("it-36"), passing_run_lines("it-37")]);
    fixture.stdin.feed(b"central-login-export-from-a-pipe-0123456789\n");
    run_builds(
        &fixture,
        &["--lane", "ui-live", "--test-env", "AIR_LIVE_CENTRAL_LOGIN=@-"],
        &receipt,
        avl_wire::daemon::LINUX_GUEST_LIVE_LABEL,
    )
    .await;
    run_builds(&fixture, &["--lane", "ui"], &receipt, avl_wire::daemon::LINUX_GUEST_LABEL).await;
}

// A run of the light lane builds the descriptor of JetBrains Focus, and a run of another lane builds the one of the
// lanes. The distribution is a target and not a build option, so neither build needs an option of its own.
#[tokio::test]
async fn a_light_run_builds_the_light_descriptor_and_another_run_the_one_of_the_lanes() {
    let (fixture, receipt) = run_outcome_fixture(Vec::new()).await;
    assert_eq!(fixture.settings.guest_os, GuestOs::Linux);
    fixture.queue_runs(vec![passing_run_lines("it-38"), passing_run_lines("it-39")]);
    run_builds(
        &fixture,
        &["--lane", avl_wire::daemon::LIGHT_LANE],
        &receipt,
        avl_wire::daemon::LINUX_GUEST_LIGHT_LABEL,
    )
    .await;
    run_builds(&fixture, &["--lane", "ui"], &receipt, avl_wire::daemon::LINUX_GUEST_LABEL).await;
}

// One build names one IDE distribution. So a plan that holds the light lane beside another lane is refused, and a plan
// of the light lane alone builds its descriptor.
#[test]
fn a_plan_of_the_light_lane_beside_another_lane_is_refused() {
    let iteration = |lane: &str| LaneIteration {
        lane: Some(lane.to_owned()),
        classes: Vec::new(),
        selection: RunSelection {
            lane: Some(lane.to_owned()),
            ..RunSelection::default()
        },
    };
    let plan = |lanes: &[&str]| RunPlan {
        iterations: lanes.iter().map(|lane| iteration(lane)).collect(),
        policy: WatchdogPolicy {
            active_execution: Duration::from_secs(1),
            progress_gap: Duration::from_secs(1),
        },
        fresh_ide: false,
        remote_project: false,
    };
    assert_eq!(light_lane_target(&plan(&["ui", "gui-chat"]), "vm").unwrap(), DaemonTarget::Lanes);
    assert_eq!(light_lane_target(&plan(&["ui-light"]), "vm").unwrap(), DaemonTarget::LightLane);
    let refused = light_lane_target(&plan(&["ui", "ui-light"]), "vm").unwrap_err();
    assert_eq!(
        (refused.code.as_ref(), refused.exit),
        ("light_lane_beside_other_lanes", Exit::USAGE)
    );
    assert_eq!(
        refused.message,
        "the selection reaches the lane ui-light, which runs JetBrains Focus, and the lanes ui, which run IDEA; one run \
         builds one IDE, so run the selection twice: `vm run ... --lane ui-light`, then the same run with --lane and \
         each other lane"
    );
}

// Only a Linux guest runs the live lane, and no macOS guest has its descriptor. So a live run on a macOS guest is
// refused before the build and the lease, and a wrong backend costs seconds.
#[tokio::test]
async fn a_live_run_on_a_macos_guest_is_refused_before_the_build_and_the_lease() {
    let fixture = Fixture::tart_macos().await;
    assert_eq!(fixture.settings.guest_os, GuestOs::Macos);
    commit_live_lane_document(&fixture);
    let builds = fixture.bazel.build_calls();
    fixture.stdin.feed(b"central-login-export-from-a-pipe-0123456789\n");
    let (result, verdict) = run_for_verdict(&fixture, &["--lane", "ui-live", "--test-env", "AIR_LIVE_CENTRAL_LOGIN=@-"], None).await;
    let failure = refusal(result);
    assert_eq!((failure.code.as_ref(), failure.exit), ("lane_live_input", Exit::USAGE));
    assert_eq!(
        failure.message,
        "the lane ui-live runs only in a Linux guest, and the backend tart has macOS guests; run it with --backend docker"
    );
    assert!(verdict.is_none());
    assert_eq!(fixture.bazel.build_calls(), builds, "the refusal costs no build");
    require_unleased(&fixture);
}

// --- a run of every reached lane ---------------------------------------------------------------------------------

// Every reached lane runs on one worker, one after the other, and answers one envelope with a verdict per lane.
#[tokio::test]
async fn a_run_of_several_lanes_answers_one_envelope_with_a_verdict_per_lane() {
    let (fixture, receipt) = run_outcome_fixture(Vec::new()).await;
    three_lane_catalog(fixture.root());
    fixture.queue_runs(vec![
        passing_run_lines("it-60"),
        passing_run_lines("it-61"),
        passing_run_lines("it-62"),
    ]);
    let (result, published) = run_for_verdict(&fixture, &["flow-three-lanes"], Some(&receipt)).await;
    let data = lanes_data(&result.unwrap().data);
    assert_eq!(data.worker, fixture.worker);
    assert!(!data.has_failures);
    assert_eq!(data.not_run, []);
    let lanes: Vec<_> = data
        .lanes
        .iter()
        .map(|lane| {
            (
                lane.lane.as_str(),
                lane.exit_code,
                lane.code.clone(),
                lane.run.as_ref().map(|run| run.iteration_id.as_str()),
            )
        })
        .collect();
    assert_eq!(
        lanes,
        [
            ("ui", 0, None, Some("it-60")),
            ("ui-real", 0, None, Some("it-61")),
            ("gui-chat", 0, None, Some("it-62")),
        ]
    );
    assert_eq!(data.lanes[2].message, "1 test(s) passed");
    // One verdict for the run, with a lane entry for each lane, and the lane's message is its one line.
    let published = published.expect("a verdict is published");
    assert_eq!(published.summary, "3 test(s) passed in 3 lanes");
    assert_eq!(published.lanes.len(), 3);
    assert_eq!(published.lanes[1].lane, "ui-real");
    assert_eq!(published.lanes[1].summary, "1 test(s) passed");
    assert_eq!(
        published.lanes[1].report.as_deref(),
        data.lanes[1].run.as_ref().map(|run| run.report_path.as_str())
    );
    assert_eq!(published.counts.started, 3);
    let last: Value = serde_json::from_slice(&fixture.daemon.script().run_body).unwrap();
    assert_eq!(last["lane"], "gui-chat", "the last iteration asked for {last}");
}

// The exit is the worst of the lanes, so a red middle lane is still exit 6, and the green lanes are still in the
// details.
#[tokio::test]
async fn a_red_lane_makes_the_whole_run_red() {
    let (fixture, receipt) = run_outcome_fixture(Vec::new()).await;
    three_lane_catalog(fixture.root());
    fixture.queue_runs(vec![passing_run_lines("it-63"), failing_run("it-64"), passing_run_lines("it-65")]);
    let (result, published) = run_for_verdict(&fixture, &["flow-three-lanes"], Some(&receipt)).await;
    let failure = refusal(result);
    assert_eq!((failure.code.as_ref(), failure.exit), ("tests_failed", Exit::TESTS_FAILED));
    let published = published.expect("a verdict is published");
    assert_eq!(published.status, Status::Failed);
    assert_eq!(published.code.as_deref(), Some("tests_failed"));
    assert_eq!(published.summary, failure.message);
    assert_eq!(published.lanes[0].status, Status::Passed);
    let data = lanes_data(&details(&failure));
    assert!(data.has_failures);
    let exits: Vec<_> = data.lanes.iter().map(|lane| lane.exit_code).collect();
    assert_eq!(exits, [0, 6, 0]);
    assert_eq!(data.lanes[1].code.as_deref(), Some("tests_failed"));
    assert_eq!(
        data.lanes[1].run.as_ref().map(|run| run.reproduce.clone()),
        Some(vec!["run com.example.MyTest".to_owned()])
    );
    assert!(
        failure.message.contains("lane ui-real: 1 test(s) and 0 container(s) failed"),
        "{:?}",
        failure.message
    );
}

// An iteration that produced no report stops the run, and the refusal names each lane it did not reach.
#[tokio::test]
async fn an_iteration_with_no_report_stops_the_run() {
    let (fixture, receipt) = run_outcome_fixture(Vec::new()).await;
    three_lane_catalog(fixture.root());
    fixture.daemon.script().conflict = Some(json!({"reason": "busy"}));
    let (result, published) = run_for_verdict(&fixture, &["flow-three-lanes"], Some(&receipt)).await;
    // An iteration with no report is no verdict on the tests, so the refusal keeps every line.
    assert_eq!(published, None);
    let failure = refusal(result);
    assert_eq!((failure.code.as_ref(), failure.exit), ("daemon_busy", Exit::TEMP_FAIL));
    let data = lanes_data(&details(&failure));
    assert_eq!(data.lanes.len(), 1);
    assert_eq!(data.lanes[0].run, None);
    let not_run: Vec<_> = data
        .not_run
        .iter()
        .map(|left| (left.lane.as_str(), left.reason.as_str(), left.suites.len()))
        .collect();
    let reason = "not reached: the ui iteration failed with daemon_busy";
    assert_eq!(not_run, [("ui-real", reason, 1), ("gui-chat", reason, 1)]);
    assert!(
        failure.message.contains(&format!("\nnot run: gui-chat (1 suite(s)): {reason}")),
        "{:?}",
        failure.message
    );
    let requests = fixture.daemon.script().requests.join("\n");
    assert_eq!(requests.matches("/run").count(), 1, "the run went on after the refusal: {requests}");
}

// A self-leased run of several lanes holds one lease for every iteration, and gives it back once.
#[tokio::test]
async fn a_self_leased_run_of_several_lanes_holds_one_lease() {
    let fixture = self_leased_fixture(Vec::new()).await;
    three_lane_catalog(fixture.root());
    fixture.queue_runs(vec![
        passing_run_lines("it-66"),
        passing_run_lines("it-67"),
        passing_run_lines("it-68"),
    ]);
    let (result, published) = run_for_verdict(&fixture, &["flow-three-lanes"], None).await;
    let data = lanes_data(&result.unwrap().data);
    assert_eq!(data.lanes.len(), 3);
    let lease = data.lease.expect("the payload names the lease");
    assert_eq!(lease.disposition, LeaseDisposition::Released);
    for lane in &data.lanes {
        assert_eq!(
            lane.run.as_ref().map(|run| run.worker.as_str()),
            Some(lease.worker.as_str()),
            "lane {}",
            lane.lane
        );
    }
    let taken = published.and_then(|verdict| verdict.lease).expect("the verdict names the lease");
    assert!(taken.released());
    assert_eq!(taken.workers, std::slice::from_ref(&lease.worker));
    require_unleased(&fixture);
}

// The records a run publishes carry the kind a reader filters on.
#[tokio::test]
async fn a_run_publishes_its_plan_before_its_iterations() {
    let (fixture, receipt) = run_outcome_fixture(passing_run_lines("it-70")).await;
    let recorded = Recorded::start(&fixture.host.reporter);
    fixture
        .host
        .command_run(&Ctx::background(), &run_command_args(&["--lane", "ui"]), Some(&receipt))
        .await
        .unwrap();
    let planned: Vec<RunPlanned> = recorded.data_of(Kind::RunPlanned);
    assert_eq!(planned.len(), 1);
    assert_eq!(planned[0].iterations[0].selection, "lane ui");
    assert_eq!(planned[0].iterations[0].lane, None);
}
