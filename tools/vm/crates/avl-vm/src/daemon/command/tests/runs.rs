//! The run verb: the secrets, the stdin, a run in flight and a passed iteration.

use pretty_assertions::assert_eq;

use super::*;

// A `--test-env` file that cannot be read refuses the run before the plan, the build or any guest command.
#[tokio::test]
async fn command_run_refuses_an_unreadable_secret_before_any_work() {
    let (fixture, receipt) = run_outcome_fixture(passing_run_lines("it-25")).await;
    fixture.forget_calls();
    let missing = format!(
        "AIR_LIVE_CENTRAL_LOGIN=@{}",
        fixture.settings.runtime_root.join("nowhere").display()
    );
    let (result, verdict) = run_for_verdict(&fixture, &["--lane", "ui", "--test-env", &missing], Some(&receipt)).await;
    let refusal = result.unwrap_err();
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("run_secret_unreadable", Exit::NO_INPUT));
    assert!(verdict.is_none());
    assert_eq!(fixture.channel().lines(), Vec::<String>::new());
    assert!(!fixture.daemon.saw_request("POST /run"));
}

// A green run with a secret answers its verdict, and its journal, which records every published line, holds no value.
#[tokio::test]
async fn command_run_with_a_secret_journals_no_value() {
    let (fixture, receipt) = run_outcome_fixture(passing_run_lines("it-26")).await;
    let secret = "central-login-export-0123456789abcdef";
    let file = fixture.settings.runtime_root.join("login");
    std::fs::write(&file, secret).unwrap();
    let option = format!("AIR_LIVE_CENTRAL_LOGIN=@{}", file.display());
    let (result, verdict) = run_for_verdict(&fixture, &["--lane", "ui", "--test-env", &option], Some(&receipt)).await;
    let outcome = result.unwrap();
    assert_eq!(verdict.expect("a verdict is published").status, Status::Passed);
    assert!(!outcome.data.to_string().contains(secret));
    let runs = fixture.settings.runtime_root.join(avl_trace_tools::discover::VM_RUNS_DIR);
    let journals: Vec<PathBuf> = std::fs::read_dir(&runs)
        .unwrap()
        .map(|entry| entry.unwrap().path().join(avl_base::journal::FILE_NAME))
        .collect();
    assert_eq!(journals.len(), 1, "{journals:?}");
    let journal = std::fs::read_to_string(&journals[0]).unwrap();
    assert!(journal.contains("run secrets: AIR_LIVE_CENTRAL_LOGIN"), "{journal}");
    assert!(!journal.contains(secret), "{journal}");
    assert!(
        !journal.contains(&file.display().to_string()),
        "the journal names no secret file: {journal}"
    );
    assert!(fixture.channel().saw_call_containing("/bin/rm -f --"));
}

// `--test-env NAME=@-` reads the pipe once and hands the guest exactly its bytes, on the write's stdin; no argv, no
// journal line and no answer carries them, and no host file is named.
#[tokio::test]
async fn command_run_hands_the_guest_the_bytes_of_its_stdin() {
    let (fixture, receipt) = run_outcome_fixture(passing_run_lines("it-27")).await;
    let export = "central-login-export-from-a-pipe-0123456789\n";
    fixture.stdin.feed(export.as_bytes());
    let (result, verdict) = run_for_verdict(
        &fixture,
        &["--lane", "ui", "--test-env", "AIR_LIVE_CENTRAL_LOGIN=@-"],
        Some(&receipt),
    )
    .await;
    let outcome = result.unwrap();
    assert_eq!(verdict.expect("a verdict is published").status, Status::Passed);
    assert_eq!(fixture.stdin.reads(), 1);
    let directory = &fixture.settings.vm_run_secrets;
    let written = fixture
        .channel()
        .options_for_call_containing(&format!("exec cat > \"$1\" sh {directory}/AIR_LIVE_CENTRAL_LOGIN"))
        .expect("the secret is written");
    assert_eq!(written.stdin.as_deref(), Some(export.as_bytes()));
    let secret = export.trim();
    for line in fixture.channel().lines() {
        assert!(!line.contains(secret), "{line}");
    }
    assert!(!outcome.data.to_string().contains(secret));
    assert!(
        fixture
            .channel()
            .saw_call_containing(&format!("/bin/rm -f -- {directory}/AIR_LIVE_CENTRAL_LOGIN"))
    );
}

// The command line's own mistakes about stdin cost nothing: no read, no guest command, no daemon request.
#[tokio::test]
async fn command_run_refuses_stdin_misuse_before_any_work() {
    let (fixture, receipt) = run_outcome_fixture(passing_run_lines("it-28")).await;
    fixture.forget_calls();
    fixture.stdin.feed(b"central-login-export-from-a-pipe-0123456789");
    let twice = ["--lane", "ui", "--test-env", "FIRST=@-", "--test-env", "SECOND=@-"];
    let (result, verdict) = run_for_verdict(&fixture, &twice, Some(&receipt)).await;
    let refusal = result.unwrap_err();
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("usage", Exit::USAGE));
    assert!(refusal.message.contains("@- once"), "{}", refusal.message);
    assert!(verdict.is_none());
    fixture.stdin.set_terminal(true);
    let (result, _) = run_for_verdict(&fixture, &["--lane", "ui", "--test-env", "LOGIN=@-"], Some(&receipt)).await;
    let refusal = result.unwrap_err();
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("usage", Exit::USAGE));
    assert!(
        refusal.message.contains("| vm.cmd run ... --test-env LOGIN=@-"),
        "{}",
        refusal.message
    );
    assert_eq!(fixture.stdin.reads(), 0);
    assert_eq!(fixture.channel().lines(), Vec::<String>::new());
    assert!(!fixture.daemon.saw_request("POST /run"));
}

// A run of another process holds the lifecycle lock only at its two ends. While its iteration is in flight, `daemon
// status` and `daemon log` answer. `daemon restart` and a lease release refuse `lease_busy`, and they name the run.
#[tokio::test]
async fn a_run_in_flight_lets_the_reads_answer_and_refuses_the_operations() {
    let (fixture, receipt) = run_outcome_fixture(passing_run_lines("it-30")).await;
    fixture.on(
        "log",
        handler(|argv, _| {
            Ok(agent_reply(
                "log",
                &json!({"runId": argv_value(argv, "--run"), "logPath": "/vm/log", "content": "line1\n", "truncated": false}),
            ))
        }),
    );
    let parked = tokio_util::sync::CancellationToken::new();
    fixture.daemon.script().block = Some(parked.clone());
    let another = fixture.another_controller();
    let args = run_command_args(&["--lane", "ui"]);
    let ctx = Ctx::background();
    let run = another.command_run(&ctx, &args, Some(&receipt));
    let observe = async {
        // The iteration is in flight once the daemon double holds its `/run`.
        while !fixture.daemon.saw_request("POST /run") {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        let marker = read_run_marker(&fixture.settings, &fixture.worker)
            .unwrap()
            .expect("the run marks its worker");
        let status = fixture.host.command_daemon(&ctx, DaemonVerb::Status, Some(&receipt)).await;
        let log = fixture.host.command_daemon(&ctx, DaemonVerb::Log, Some(&receipt)).await;
        let restart = fixture.host.command_daemon(&ctx, DaemonVerb::Restart, Some(&receipt)).await;
        let release = command_lease(
            &ctx,
            &fixture.manager,
            &LeaseCommand::Release,
            Some(&receipt),
            &FakeProbe::default(),
        )
        .await;
        parked.cancel();
        (marker, status, log, restart, release)
    };
    let (ran, (marker, status, log, restart, release)) =
        tokio::time::timeout(Duration::from_secs(120), async { tokio::join!(run, observe) })
            .await
            .expect("the run settles");
    assert!(marker.run_id.starts_with("suite-user-run-"), "{marker:?}");
    assert_eq!(status.unwrap().data["reachable"], json!(true));
    assert_eq!(log.unwrap().text, "line1");
    for refused in [restart, release] {
        let refusal = refusal(refused);
        assert_eq!((refusal.code.as_ref(), refusal.exit), ("lease_busy", Exit::TEMP_FAIL));
        assert!(
            refusal.message.contains(&format!("has run {} in flight", marker.run_id)),
            "{refusal}"
        );
    }
    ran.unwrap();
    assert_eq!(
        read_run_marker(&fixture.settings, &fixture.worker).unwrap(),
        None,
        "the end of the run removes its marker"
    );
    assert!(fixture.settings.lease_path(&fixture.worker).exists(), "the caller's lease stays");
}

#[tokio::test]
async fn command_run_reports_a_passed_iteration() {
    let (fixture, receipt) = run_outcome_fixture(passing_run_lines("it-20")).await;
    fixture.daemon.script().ide_running = true;
    let (result, verdict) = run_for_verdict(&fixture, &["--lane", "ui"], Some(&receipt)).await;
    let outcome = result.unwrap();
    // The verdict is the answer every human form renders, so the outcome carries no text of its own.
    assert_eq!(outcome.text, "");
    let verdict = verdict.expect("a verdict is published");
    assert_eq!(verdict.status, Status::Passed);
    assert_eq!(verdict.summary, "1 test(s) passed");
    assert_eq!(verdict.counts.started, 1);
    assert!(verdict.timing.as_deref().is_some_and(|timing| timing.starts_with("build ")));
    let data = run_data(&outcome.data);
    assert_eq!(data.iteration_id, "it-20");
    assert_eq!(data.tests_started, 1);
    assert!(!data.has_failures);
    assert_eq!(data.ide_action, "reuse");
    assert_eq!(data.selection, "lane ui");
    assert_eq!(data.lease, None, "a run under the caller's receipt reports no lease of its own");
    assert_eq!(verdict.report.as_deref(), Some(data.report_path.as_str()));
    // A lane that recorded nothing has no traces at all.
    assert_eq!(verdict.traces, None);
}
