//! A full start: its interrupt, its state file, its IDE garbage collection, the parity layout and the guest disk.

use pretty_assertions::assert_eq;

use super::*;

/// Checks that a start kept the lane IDE of the product of `prep` and refreshed no share.
fn assert_kept_the_ide_of_the_product(fixture: &Fixture, prep: &PreparedBuild, ides: &IdeGcResult) {
    fixture.assert_one_ide_gc(&format!("--keep-product {}", prep.product_digest));
    assert_eq!((ides.kept.len(), ides.stopped.len()), (1, 0));
    assert_eq!(remounts(fixture), 0);
}

// An interrupt after the supervisor start is `daemon_start_interrupted`, whichever poll it landed in, and skips the
// cancel the interrupt would fail too.
#[tokio::test]
async fn an_interrupted_start_is_daemon_start_interrupted() {
    // In the boot poll: no state file yet, so no record either.
    let (fixture, prep) = start_ready().await;
    let interrupts = fixture.interrupts.clone();
    fixture.on(
        "cat",
        handler(move |_, _| {
            interrupts.deliver(Signal::Interrupt);
            Ok(Captured {
                exit_code: 1,
                ..Captured::default()
            })
        }),
    );
    let failure = refusal(
        fixture
            .host
            .start_daemon(&fixture.interrupts.context(), &fixture.worker, &prep)
            .await,
    );
    assert_eq!((failure.code.as_ref(), failure.exit), ("daemon_start_interrupted", Exit::SOFTWARE));
    assert!(
        failure.message.contains("SIGINT") && failure.message.contains("daemon stop"),
        "{}",
        failure.message
    );
    assert!(
        details_of(&failure)["runId"]
            .as_str()
            .is_some_and(|run| run.starts_with("run-ui-daemon-"))
    );
    assert_eq!(cancels(&fixture), Vec::<String>::new());
    assert_eq!(fixture.channel().calls_containing("vm-guest-agent log"), Vec::<String>::new());
    assert_eq!(HostState::read(&fixture.settings, &fixture.worker), None);

    // In the health poll: the record is written, and it stays for `daemon stop`.
    let (fixture, prep) = start_ready().await;
    fixture.daemon.script().status_code = Some(500);
    let interrupter = {
        let daemon = Arc::clone(&fixture.daemon);
        let interrupts = fixture.interrupts.clone();
        tokio::spawn(async move {
            while !daemon.saw_request("GET /status") {
                tokio::task::yield_now().await;
            }
            interrupts.deliver(Signal::Interrupt);
        })
    };
    let failure = refusal(
        fixture
            .host
            .start_daemon(&fixture.interrupts.context(), &fixture.worker, &prep)
            .await,
    );
    interrupter.await.unwrap();
    assert_eq!(failure.code, "daemon_start_interrupted", "{}", failure.message);
    assert!(HostState::read(&fixture.settings, &fixture.worker).is_some());
    assert_eq!(cancels(&fixture), Vec::<String>::new());
}

// The full start: agent installed, retired runtime generations removed, free space checked, state directory made,
// state file of the previous daemon removed, supervisor started, state file read, health proven, state recorded - with
// the phase table naming each step.
#[tokio::test]
async fn a_full_start_boots_polls_and_records_its_state() {
    let (fixture, prep) = start_ready().await;
    let timeline = Timeline::collecting();
    let ctx = Ctx::background().with_timeline(timeline.clone());
    let state = fixture.host.start_daemon(&ctx, &fixture.worker, &prep).await.unwrap();
    assert_eq!(
        (state.worker.as_str(), state.port, state.token.as_str()),
        (fixture.worker.as_str(), fixture.daemon.port(), fixture.daemon.token.as_str()),
        "the state aims at the daemon the guest named"
    );
    assert_eq!(
        (&state.launch_digest, &state.last_product_digest, &state.last_mount_digest),
        (&prep.launch_digest, &prep.product_digest, &prep.mount_digest)
    );
    assert_eq!(
        HostState::read(&fixture.settings, &fixture.worker).as_ref(),
        Some(&state),
        "the state is recorded for the next iteration"
    );
    // The start records the agent it installed, which a lane daemon runs from.
    let source = fixture.settings.vm_agent_source.as_ref().expect("the pool names the agent source");
    assert_eq!(
        state.agent_digest,
        avl_host_sys::guest::agent_digest(&std::fs::read(source).unwrap())
    );

    let channel = fixture.channel();
    // The supervisor start runs the lane-daemon verb of the installed agent under /usr/bin/env with the run environment.
    // The run starts in the state directory. The verb gets the home in the state directory and the IDE root, and its
    // boot makes them. No guest call of the controller prepares the launch.
    let starts = channel.calls_containing("vm-guest-agent start");
    assert_eq!(starts.len(), 1, "{starts:?}");
    for fragment in [
        " --cwd /vm/data/daemon -- ",
        " lane-daemon --state-dir /vm/data/daemon ",
        " LANG=C.UTF-8 ",
        " --home /vm/data/daemon/home",
        " --ide-root /vm/data/ide ",
    ] {
        assert!(starts[0].contains(fragment), "{fragment} missing from {}", starts[0]);
    }
    // The lane daemon is no Bazel test, so the start sets no variable of one.
    for bazel in [
        "TEST_TMPDIR=",
        "TEST_UNDECLARED_OUTPUTS_DIR=",
        "XML_OUTPUT_FILE=",
        "RUNFILES_DIR=",
        "SELF_LOCATION=",
    ] {
        assert!(!starts[0].contains(bazel), "{bazel} in {}", starts[0]);
    }
    assert_eq!(channel.calls_containing("vm-guest-agent launch-prep"), Vec::<String>::new());
    // The start stages no runtime generation and collects none. The agent has no verb for either, and no guest call
    // names one.
    for retired in ["vm-guest-agent stage", "vm-guest-agent gc "] {
        assert!(channel.calls_containing(retired).is_empty(), "{retired}");
    }
    // The start checks the free space of the guest once. Then it makes the state directory, which is the working
    // directory of the run, and the directory of the agent, before the supervisor starts the run.
    let calls = channel.calls();
    let at = |fragment: &str| position_of(&calls, fragment);
    assert_eq!(channel.calls_containing("/bin/df").len(), 1);
    let directories = at("/bin/mkdir -p /vm/data/daemon /vm/data/state");
    assert!(at("/bin/df") < directories && directories < at("vm-guest-agent start"));
    // Then it removes the state file that the previous daemon left, once, so the boot poll reads only the file of this
    // run.
    let state_file_removals = channel.calls_containing("/bin/rm -f ");
    assert_eq!(state_file_removals.len(), 1, "{state_file_removals:?}");
    let state_file_removal = at("/bin/rm -f /vm/data/daemon/daemon.json");
    assert!(directories < state_file_removal && state_file_removal < at("vm-guest-agent start"));
    // Before the free-space check the start removes the retired roots once, so the check counts their space.
    let retired = "/bin/rm -rf /vm/data/daemon-runtime /vm/data/out /vm/data/build-download";
    let removals = channel.calls_containing("/bin/rm -rf");
    assert_eq!(removals.len(), 1, "{removals:?}");
    assert!(removals[0].ends_with(retired), "{}", removals[0]);
    assert!(at(retired) < at("/bin/df"));
    // No argument names the checkout: the guest has none.
    assert!(
        !starts[0].contains(&fixture.root().display().to_string()),
        "the start names the checkout {}: {}",
        fixture.root().display(),
        starts[0]
    );

    // A start with no record of the daemon keeps no lane IDE.
    fixture.assert_one_ide_gc("--stop-all");

    // A green start cancels nothing.
    assert_eq!(cancels(&fixture), Vec::<String>::new());

    // The phase table names the fixed sequence, in order.
    let names: Vec<String> = timeline.take().into_iter().map(|timing| timing.name).collect();
    assert_eq!(names, PHASES);
}

// The previous daemon leaves its state file: a `/shutdown`, a cancel and a stop of the worker all keep it. The new
// daemon removes it only late in its boot, so the first read of the boot poll can come first. The start removes the
// file before the supervisor start, so the boot poll never records the token of the previous daemon. Here the old file
// names the pid of the new run, as after a restart of a container, so only the removal keeps the token apart.
#[tokio::test]
async fn the_start_removes_the_state_file_of_the_previous_daemon_before_the_supervisor_start() {
    let (fixture, prep) = start_ready().await;
    let mut previous: Value = serde_json::from_str(&fixture.daemon.state_file_json()).unwrap();
    previous["token"] = json!("token-of-the-previous-daemon");
    let guest_file = Arc::new(Mutex::new(Some(previous.to_string())));
    let removed = Arc::clone(&guest_file);
    fixture.on(
        "rm",
        handler(move |argv, _| {
            if has(argv, "/vm/data/daemon/daemon.json") {
                *lock(&removed) = None;
            }
            Ok(Captured::default())
        }),
    );
    // The first read finds what the guest holds, because the daemon is still in its boot. Each later read finds the
    // file that the boot of this run published.
    let held = Arc::clone(&guest_file);
    let published = fixture.daemon.state_file_json();
    let reads = Arc::new(AtomicUsize::new(0));
    let counted = Arc::clone(&reads);
    fixture.on(
        "cat",
        handler(move |_, _| {
            let file = if counted.fetch_add(1, Ordering::SeqCst) == 0 {
                lock(&held).clone()
            } else {
                Some(published.clone())
            };
            Ok(file.map_or_else(|| failed(1, "No such file or directory"), |document| said(&document)))
        }),
    );

    let state = start(&fixture, &prep).await.unwrap();
    assert_eq!(
        state.token, fixture.daemon.token,
        "the start records the token of the daemon of this run"
    );
    assert_eq!(reads.load(Ordering::SeqCst), 2, "the first read finds no file");
    let calls = fixture.channel().calls();
    let at = |fragment: &str| position_of(&calls, fragment);
    assert!(at("/bin/rm -f /vm/data/daemon/daemon.json") < at("vm-guest-agent start"));
}

// The boot poll accepts only the state file that names the pid of its run. A file of another pid is not the file of
// this run, so the poll goes on. A run that is still starting names no pid, so the poll waits for one. A budget that
// ends on a file of another pid refuses `daemon_state_file_foreign` and names both pids.
#[tokio::test]
async fn the_boot_poll_reads_only_the_state_file_of_the_process_of_its_run() {
    let (fixture, prep) = start_ready().await;
    let mut other: Value = serde_json::from_str(&fixture.daemon.state_file_json()).unwrap();
    other["token"] = json!("token-of-another-process");
    other["pid"] = json!(99);
    let other = other.to_string();
    let own = fixture.daemon.state_file_json();
    let reads = Arc::new(AtomicUsize::new(0));
    let counted = Arc::clone(&reads);
    let foreign = other.clone();
    fixture.on(
        "cat",
        handler(move |_, _| {
            let early = counted.fetch_add(1, Ordering::SeqCst) < 2;
            Ok(said(if early { &foreign } else { &own }))
        }),
    );
    let state = start(&fixture, &prep).await.unwrap();
    assert_eq!(state.token, fixture.daemon.token);
    assert_eq!(reads.load(Ordering::SeqCst), 3, "two files of another pid keep the poll going");

    // The first status names a run that is still starting.
    ready_again(&fixture, &prep);
    let probes = Arc::new(AtomicUsize::new(0));
    let counted = Arc::clone(&probes);
    fixture.on(
        "status",
        handler(move |argv, _| {
            let first = counted.fetch_add(1, Ordering::SeqCst) == 0;
            let phase = if first { "starting" } else { "running" };
            Ok(agent_reply("status", &daemon_run_state(argv_value(argv, "--run"), phase)))
        }),
    );
    let state = start(&fixture, &prep).await.unwrap();
    assert_eq!(state.token, fixture.daemon.token);
    assert_eq!(
        fixture.channel().calls_containing("/bin/cat").len(),
        2,
        "a run with no pid keeps the poll going"
    );

    // A file of another pid until the end of the budget.
    ready_again(&fixture, &prep);
    fixture.on("cat", answer_text(other));
    let failure = refusal(start(&fixture, &prep).await);
    assert_eq!(
        (failure.code.as_ref(), failure.exit),
        ("daemon_state_file_foreign", Exit::SOFTWARE),
        "{}",
        failure.message
    );
    assert!(
        failure.message.contains("names pid 99") && failure.message.contains(&format!("is pid {DAEMON_PID}")),
        "{}",
        failure.message
    );
    let details = details_of(&failure);
    assert_eq!(
        (&details["filePid"], &details["runPid"]),
        (&json!(99), &json!(DAEMON_PID)),
        "{details}"
    );
    assert_retired_without_a_record(&fixture, &failure);
}

/// An `ide-gc` double that keeps one IDE when it is asked to keep a product, and stops one otherwise.
fn answer_ide_gc(fixture: &Fixture) {
    fixture.on(
        "ide-gc",
        handler(|argv, _| {
            Ok(said(if has(argv, "--keep-product") {
                r#"{"stopped":[],"kept":[{"launchKey":"launch-key-1","runId":"run-ide-launch-key-1"}],"removed":[]}"#
            } else {
                r#"{"stopped":[{"launchKey":"launch-key-1","runId":"run-ide-launch-key-1"}],"kept":[],"removed":[]}"#
            }))
        }),
    );
}

// A restart keeps the lane IDEs of its product only when it refreshes no VirtioFS share: a remount unmounts the share
// that the IDE runs from. The answer says what the gc did, which is what the timing line reads.
#[tokio::test]
async fn a_start_keeps_the_ides_of_its_product_only_when_it_does_not_remount() {
    let (fixture, prep) = ready(Fixture::tart_macos().await).await;
    answer_ide_gc(&fixture);
    let keep = IdeRetention::KeepProduct(&prep.product_digest);
    let ctx = Ctx::background();

    // No record: the start remounts, so it stops every IDE.
    let (_, ides) = fixture.host.start_daemon_keeping(&ctx, &fixture.worker, &prep, keep).await.unwrap();
    fixture.assert_one_ide_gc("--stop-all");
    assert_eq!((ides.kept.len(), ides.stopped.len()), (0, 1));
    assert_eq!(remounts(&fixture), 1);

    // A record of this launch and this mount: the start refreshes nothing, so the gc keeps the product.
    ready_again(&fixture, &prep);
    answer_ide_gc(&fixture);
    let mut previous = fixture.daemon.host_state("run-ui-daemon-previous", &prep.launch_digest);
    previous.last_mount_digest = prep.mount_digest.clone();
    previous.write(&fixture.settings, &fixture.worker).unwrap();
    let (_, ides) = fixture.host.start_daemon_keeping(&ctx, &fixture.worker, &prep, keep).await.unwrap();
    assert_kept_the_ide_of_the_product(&fixture, &prep, &ides);
}

// On Docker the refresh of the shares is a settle of the bind mounts and unmounts nothing. So a start without a record
// still keeps the lane IDEs of its product.
#[tokio::test]
async fn a_start_on_docker_keeps_the_ides_of_its_product_without_a_record() {
    let (fixture, prep) = start_ready().await;
    answer_ide_gc(&fixture);
    let keep = IdeRetention::KeepProduct(&prep.product_digest);
    let (_, ides) = fixture
        .host
        .start_daemon_keeping(&Ctx::background(), &fixture.worker, &prep, keep)
        .await
        .unwrap();
    assert_kept_the_ide_of_the_product(&fixture, &prep, &ides);
}

// An IDE that the gc could not stop holds the shares and the slot root of its context, so the start refuses before it
// remounts or starts anything.
#[tokio::test]
async fn a_failed_ide_gc_refuses_the_start() {
    let (fixture, prep) = start_ready().await;
    fixture.on("ide-gc", answer_exit(1));
    let failure = refusal(start(&fixture, &prep).await);
    assert_eq!(failure.code, "guest_agent_failed");
    assert_eq!(remounts(&fixture), 0);
    assert_eq!(fixture.channel().calls_containing("vm-guest-agent start"), Vec::<String>::new());
}

// A parity layout that does not show the descriptor refuses before the supervisor start, at 65.
#[tokio::test]
async fn a_stale_parity_layout_refuses_before_the_supervisor_start() {
    let (fixture, prep) = start_ready().await;
    fixture.on("test", answer_exit(1));
    let failure = refusal(start(&fixture, &prep).await);
    assert_eq!((failure.code.as_ref(), failure.exit), ("guest_runtime_unreachable", Exit::DATA_ERR));
    assert!(
        fixture.channel().calls_containing("vm-guest-agent start").is_empty(),
        "nothing may start over a stale layout"
    );
}

// A guest whose disk is full after the removal of the retired roots refuses the start in the `free-space` phase. The
// refusal comes before the supervisor start, so no daemon writes into a full disk. A removal of the retired roots that
// fails is a note, and the free-space check still decides.
#[tokio::test]
async fn a_full_guest_disk_refuses_the_start_before_the_supervisor_start() {
    let (fixture, prep) = start_ready().await;
    // 1 GiB free: below the floor of 5 GiB.
    fixture.on("df", answer_text(df_with_free_kib("1048576")));
    fixture.on("rm", answer_exit(1));
    let timeline = Timeline::collecting();
    let ctx = Ctx::background().with_timeline(timeline.clone());
    let failure = refusal(fixture.host.start_daemon(&ctx, &fixture.worker, &prep).await);
    assert_eq!((failure.code.as_ref(), failure.exit), ("guest_disk_full", Exit::UNAVAILABLE));
    assert!(
        fixture
            .stderr
            .text()
            .contains("keeps the retired roots /vm/data/daemon-runtime, /vm/data/out, /vm/data/build-download"),
        "{}",
        fixture.stderr.text()
    );
    let channel = fixture.channel();
    for retired in ["vm-guest-agent start", "/bin/mkdir -p /vm/data/daemon"] {
        assert!(channel.calls_containing(retired).is_empty(), "{retired}");
    }
    let names: Vec<String> = timeline.take().into_iter().map(|timing| timing.name).collect();
    assert_eq!(names.last().map(String::as_str), Some("free-space"), "{names:?}");
}
