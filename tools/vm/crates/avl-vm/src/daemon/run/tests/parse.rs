//! The parse of the run verb: the usage, the changed paths, the flows, the filters and the run plan.

use pretty_assertions::assert_eq;

use super::*;

// --- selection parsing -------------------------------------------------------------------------------------------

// The usage ladder. What is a matter of spelling - a flag without its value, an unknown option, a filter the daemon
// cannot apply, a timeout that is not a positive whole number - is refused by the grammar itself; what needs the
// arguments together is refused by the parse, as a usage refusal at 2.
#[tokio::test]
async fn parse_run_refuses_the_usage_ladder() {
    for (argv, fragment) in [
        (&["--lane"][..], "--lane <LANE>"),
        (&["--frobnicate"], "unexpected argument '--frobnicate'"),
        (&["--filter"], "--filter <OPTION=VALUE>"),
        (&["--filter", "include-classname"], "expects <option>=<value>"),
        (&["--filter", "=x"], "expects <option>=<value>"),
        (&["--lane", "ui", "--filter", "include-engine=x"], "not one the daemon applies"),
        (
            &["--lane", "ui", "--filter", "include-tag=air-flow-ui"],
            "not one the daemon applies",
        ),
        (
            &["--lane", "ui", "--timeout", "8.0"],
            "--timeout expects positive per-execution seconds",
        ),
        (
            &["--lane", "ui", "--progress-timeout", "0"],
            "--progress-timeout expects positive seconds",
        ),
        (&["--changed"], "--changed <PATH>"),
        (&["--base", "HEAD~1", "rename-session"], "--changed <PATH>"),
    ] {
        let message = rejected(argv);
        assert!(message.contains(fragment), "{argv:?}: {message}");
    }

    let fixture = Fixture::new().await;
    for (argv, fragment) in [
        (&[][..], "usage:"),
        (&["--lane", "ui", "SomeTest"], "usage:"),
        (&["OneTest", "TwoTest"], "pass exactly one test selector"),
        (&["--lane", "warp"], "not an IDE UI lane"),
        (&["--changed", ""], "--changed requires a path"),
    ] {
        let failure = refused_usage(&fixture, argv, "usage").await;
        assert!(failure.message.contains(fragment), "{argv:?}: {:?}", failure.message);
    }
}

/// The refusal of the parse of `run` with `argv`, which must have `code` and the usage exit.
async fn refused_usage(fixture: &Fixture, argv: &[&str], code: &str) -> Refusal {
    let failure = refusal(fixture.host.parse_run(&Ctx::background(), &parsed(argv)).await);
    assert_eq!(
        (failure.code.as_ref(), failure.exit),
        (code, Exit::USAGE),
        "{argv:?}: {:?}",
        failure.message
    );
    failure
}

/// One `ui` suite of `flow-preset`, and one source file per name that the flow tag reaches. The tag is what these
/// cases select by, so the suite reaches nothing else.
fn write_preset_suite(fixture: &Fixture, sources: &[&str]) {
    write(
        fixture.root(),
        &format!("{FLOW_PROFILE_DIR}/preset.json"),
        &suite_document("preset", "UI", "AirPresetGeneratedFlowUiTest", "flow-preset", ""),
    );
    for name in sources {
        write(
            fixture.root(),
            &format!("plugins/air/frontend/src/{name}"),
            "package air\n\n/**\n * @flow flow-preset\n */\nclass Preset\n",
        );
    }
}

// `--changed` is the lane plus one class filter per suite the change reaches, resolved from the checkout the
// fixture owns. What is pinned here is that a parsed `--changed` reaches the daemon as an ordinary selection and says
// what it selected; the refusals belong to the `lane` module, which owns the join.
#[tokio::test]
async fn parse_run_turns_a_changed_path_into_its_suites_class_filters() {
    let fixture = Fixture::new().await;
    write_preset_suite(&fixture, &["Preset.kt"]);
    let parsed_run = fixture
        .host
        .parse_run(&Ctx::background(), &parsed(&["--changed", "plugins/air/frontend/src/Preset.kt"]))
        .await
        .unwrap();
    assert_eq!(
        parsed_run.selection.junit5_filters,
        [r"include-classname=(^|.*\.)AirPresetGeneratedFlowUiTest$"]
    );
    // The description is what a false-green verdict prints, so it names the classes it selected.
    assert_eq!(
        parsed_run.selection.description,
        "1 changed path(s) -> lane ui: AirPresetGeneratedFlowUiTest"
    );
}

// `--base` names the run in its argv, so the journal and the history tell it from a run against the upstream. A path
// outside the test bridge does not read the base, so the selection stays the same.
#[tokio::test]
async fn parse_run_keeps_the_base_of_a_changed_run() {
    let fixture = Fixture::new().await;
    write_preset_suite(&fixture, &["Preset.kt"]);
    let args = parsed(&["--changed", "plugins/air/frontend/src/Preset.kt", "--base", "HEAD~3"]);
    assert_eq!(args.base.as_deref(), Some("HEAD~3"));
    assert_eq!(args.argv(), ["--changed", "plugins/air/frontend/src/Preset.kt", "--base", "HEAD~3"]);
    let parsed_run = fixture.host.parse_run(&Ctx::background(), &args).await.unwrap();
    assert_eq!(
        parsed_run.selection.junit5_filters,
        [r"include-classname=(^|.*\.)AirPresetGeneratedFlowUiTest$"]
    );
}

// With `--changed`, every bare argument is a changed path. One `--changed` before three paths and one `--changed`
// per path are the same run.
#[tokio::test]
async fn parse_run_reads_every_bare_argument_as_a_changed_path() {
    let fixture = Fixture::new().await;
    write_preset_suite(&fixture, &["A.kt", "B.kt", "C.kt"]);
    let [a, b, c] = [
        "plugins/air/frontend/src/A.kt",
        "plugins/air/frontend/src/B.kt",
        "plugins/air/frontend/src/C.kt",
    ];
    for argv in [
        vec!["--changed", a, b, c],
        vec!["--changed", a, "--changed", b, "--changed", c],
        vec!["--lane", "ui", "--changed", a, b, "--fresh-ide", c],
    ] {
        let parsed_run = fixture
            .host
            .parse_run(&Ctx::background(), &parsed(&argv))
            .await
            .unwrap_or_else(|refusal| panic!("{argv:?}: {refusal:?}"));
        assert!(
            parsed_run
                .selection
                .description
                .starts_with("3 changed path(s) -> lane ui: AirPresetGeneratedFlowUiTest"),
            "{argv:?}: {}",
            parsed_run.selection.description
        );
    }
}

// A lane is its JUnit filter plus whatever `--filter` added, and the description says what narrowed it.
#[tokio::test]
async fn parse_run_composes_a_lanes_filters() {
    let fixture = Fixture::new().await;
    let parsed_run = fixture
        .host
        .parse_run(
            &Ctx::background(),
            &parsed(&[
                "--lane",
                "ui",
                "--filter",
                "exclude-classname=.*Slow.*",
                "--timeout",
                "600",
                "--fresh-ide",
                "--remote-project",
            ]),
        )
        .await
        .unwrap();
    assert!(
        parsed_run.selection.selectors.is_empty(),
        "a lane selects by filter, never by selector"
    );
    assert_eq!(parsed_run.selection.junit5_filters, ["exclude-classname=.*Slow.*"]);
    assert_eq!(parsed_run.selection.description, "lane ui (filters: exclude-classname=.*Slow.*)");
    // The requested timeout wins and the gap falls back to the environment's.
    assert_eq!(
        parsed_run.policy,
        WatchdogPolicy {
            active_execution: Duration::from_secs(600),
            progress_gap: Duration::from_secs(300),
        }
    );
    assert!(parsed_run.fresh_ide);
    assert!(parsed_run.remote_project);
    let plain = fixture
        .host
        .parse_run(&Ctx::background(), &parsed(&["--lane", "ui"]))
        .await
        .unwrap();
    assert!(!plain.remote_project, "a run starts no remote container unless it asks for one");
}

// An explicit-only lane is one `run` of its documents, and `shard` and `flake`, which read one selection to repeat it,
// refuse it by name: `--lane` and its own target alike. A repeat would multiply its billed turns.
#[tokio::test]
async fn shard_and_flake_refuse_an_explicit_only_lane_that_run_takes() {
    let fixture = Fixture::new().await;
    let plan = fixture
        .host
        .plan_run(&Ctx::background(), &parsed(&["--lane", "ui-live"]))
        .await
        .unwrap();
    assert_eq!(plan.iterations.len(), 1);
    assert_eq!(plan.iterations[0].selection.junit5_filters, Vec::<String>::new());
    for argv in [
        &["--lane", "ui-live"][..],
        &["//plugins/air/tests/integration/ui-live:ui-live_lane_test"][..],
    ] {
        let failure = refused_usage(&fixture, argv, "explicit_only_lane").await;
        assert!(
            failure.message.contains(" run --lane ui-live`") && !failure.message.contains("--runner"),
            "{argv:?}: {:?}",
            failure.message
        );
    }
    // The lane daemon runs every lane, so no refusal names a runner.
    let perf = refused_usage(&fixture, &["--lane", "ui-perf"], "explicit_only_lane").await;
    assert!(
        perf.message.contains(" run --lane ui-perf`") && !perf.message.contains("--runner"),
        "{:?}",
        perf.message
    );
    // A repeatable lane still parses, so the refusal is the lane's and not the command's.
    fixture
        .host
        .parse_run(&Ctx::background(), &parsed(&["--lane", "ui-real"]))
        .await
        .unwrap();
}

// The watchdog budgets come from the settings when no flag asks otherwise.
#[tokio::test]
async fn watchdog_budgets_come_from_the_environment() {
    let fixture = Fixture::with_environment(&[("AIR_VM_DAEMON_EXECUTION_TIMEOUT", "900"), ("AIR_VM_DAEMON_PROGRESS_TIMEOUT", "60")]).await;
    let parsed_run = fixture
        .host
        .parse_run(&Ctx::background(), &parsed(&["--lane", "ui"]))
        .await
        .unwrap();
    assert_eq!(
        parsed_run.policy,
        WatchdogPolicy {
            active_execution: Duration::from_mins(15),
            progress_gap: Duration::from_secs(60),
        }
    );
}

// A `--filter` is typed at the parse, and the request spells it back as it was written.
#[test]
fn a_filter_is_typed_and_spelled_back_as_written() {
    let filter = parse_filter("exclude-package=com.example.slow").unwrap();
    assert_eq!(
        filter,
        Junit5Filter {
            kind: Junit5FilterKind::ExcludePackage,
            value: "com.example.slow".to_owned(),
        }
    );
    assert_eq!(filter.to_string(), "exclude-package=com.example.slow");
    assert_eq!(parse_filter("include-classname=a=b").unwrap().value, "a=b");
    // The documents carry no JUnit tag, so a tag filter is refused at the parse, before anything is built.
    for refused in ["include-method=x", "include-tag=air-flow-ui", "exclude-tag=slow"] {
        assert!(
            parse_filter(refused)
                .unwrap_err()
                .ends_with("accepted: include-classname, exclude-classname, include-package, exclude-package"),
            "{refused}"
        );
    }
}

// The four JUnit5 filter options are the list of the lane daemon, verbatim: `apply_filters` of `avl-guest`.
#[test]
fn junit5_filter_options_match_the_four_of_the_lane_daemon() {
    assert_eq!(
        Junit5FilterKind::ALL.map(Junit5FilterKind::as_str),
        ["include-classname", "exclude-classname", "include-package", "exclude-package",]
    );
}

// A flow id and a suite id reach the daemon as the selection `--changed` makes: the lane and one class filter
// per suite. The description names what was asked and what it selected, because a false-green verdict prints it.
#[tokio::test]
async fn parse_run_turns_a_flow_or_a_suite_into_its_suites_class_filters() {
    let fixture = Fixture::new().await;
    suite_catalog(fixture.root());
    let class = |name: &str| format!(r"include-classname=(^|.*\.){name}$");
    for (name, argv, filters, description) in [
        (
            "a flow",
            vec!["flow-rename-session"],
            vec![class("AirRenameSessionGeneratedFlowUiTest")],
            "flow-rename-session -> lane ui: AirRenameSessionGeneratedFlowUiTest",
        ),
        (
            "a suite",
            vec!["new-session-shell"],
            vec![class("AirNewSessionShellGeneratedFlowUiTest")],
            "new-session-shell -> lane ui: AirNewSessionShellGeneratedFlowUiTest",
        ),
        (
            "a two-lane flow settled by --lane",
            vec!["flow-new-session", "--lane", "ui"],
            vec![
                class("AirNewSessionNativeGeneratedFlowUiTest"),
                class("AirNewSessionShellGeneratedFlowUiTest"),
            ],
            "flow-new-session -> lane ui: AirNewSessionNativeGeneratedFlowUiTest, \
             AirNewSessionShellGeneratedFlowUiTest",
        ),
        (
            "a flow narrowed by --filter",
            vec!["flow-rename-session", "--filter", "exclude-classname=.*Slow.*"],
            vec![
                class("AirRenameSessionGeneratedFlowUiTest"),
                "exclude-classname=.*Slow.*".to_owned(),
            ],
            "flow-rename-session -> lane ui: AirRenameSessionGeneratedFlowUiTest (filters: exclude-classname=.*Slow.*)",
        ),
    ] {
        let parsed_run = fixture
            .host
            .parse_run(&Ctx::background(), &parsed(&argv))
            .await
            .unwrap_or_else(|refusal| panic!("{name}: {refusal:?}"));
        assert_eq!(parsed_run.selection.junit5_filters, filters, "{name}");
        assert_eq!(parsed_run.selection.description, description, "{name}");
        assert!(parsed_run.selection.selectors.is_empty(), "{name}");
    }
}

// Each refusal is decided from the checkout, so it costs no build and no worker, and none of them is an empty
// selection.
#[tokio::test]
async fn parse_run_refuses_a_flow_it_cannot_run() {
    let fixture = Fixture::new().await;
    suite_catalog(fixture.root());
    for (name, argv, code, fragment) in [
        (
            "a two-lane flow",
            vec!["flow-new-session"],
            "affected_lanes_ambiguous",
            "the scenarios of flow-new-session reach 3 suite(s): ui 2, gui-chat 1; one iteration runs one lane, so \
             pass --lane with one of ui, gui-chat",
        ),
        (
            "a lane the flow does not reach",
            vec!["flow-new-session", "--lane", "ui-real"],
            "no_affected_suite",
            "no ui-real suite covers the scenarios of flow-new-session; they reach gui-chat, ui",
        ),
        (
            "a story flow no suite covers",
            vec!["flow-java-to-kotlin"],
            "no_affected_suite",
            "flow-java-to-kotlin: no e2e suite tests this flow",
        ),
        (
            "a flow id with a typo",
            vec!["flow-rename-sesion"],
            "usage",
            "did you mean  flow-rename-session",
        ),
        (
            "a suite id with a typo",
            vec!["rename-sesion"],
            "usage",
            "did you mean  rename-session",
        ),
        (
            "a flow with a method",
            vec!["flow-rename-session#one"],
            "usage",
            "cannot carry a #method",
        ),
        ("a class beside --lane", vec!["SomeTest", "--lane", "gui-chat"], "usage", "usage:"),
    ] {
        let failure = refused_usage(&fixture, &argv, code).await;
        assert!(failure.message.contains(fragment), "{name}: {:?}", failure.message);
    }
    assert_eq!(fixture.bazel.build_calls(), 0, "a refused selection built");
}

// Without `--lane`, the plan holds one iteration per reached lane, in the declared lane order. A GUI-chat lane runs
// on the default Linux pool too, because the VM keeps its input off the host.
#[tokio::test]
async fn a_run_plan_holds_every_reached_lane() {
    let fixture = Fixture::new().await;
    three_lane_catalog(fixture.root());
    let ctx = Ctx::background();
    let plan = fixture.host.plan_run(&ctx, &parsed(&["flow-three-lanes"])).await.unwrap();
    let lanes: Vec<_> = plan
        .iterations
        .iter()
        .map(|iteration| iteration.lane.as_deref().unwrap_or_default())
        .collect();
    assert_eq!(lanes, ["ui", "ui-real", "gui-chat"]);
    let chat = &plan.iterations[2];
    assert_eq!(
        chat.selection.junit5_filters,
        [r"include-classname=(^|.*\.)AirThreeLanesChatGeneratedFlowUiTest$"]
    );
    assert_eq!(chat.classes, ["AirThreeLanesChatGeneratedFlowUiTest"]);

    // A suite of the GUI-chat lane alone is one iteration of that lane, and `--lane` keeps its meaning.
    let alone = fixture.host.plan_run(&ctx, &parsed(&["new-session-chat"])).await.unwrap();
    assert_eq!(alone.iterations.len(), 1);
    assert_eq!(alone.iterations[0].lane.as_deref(), Some("gui-chat"));
    let named = fixture
        .host
        .plan_run(&ctx, &parsed(&["flow-three-lanes", "--lane", "ui-real"]))
        .await
        .unwrap();
    assert_eq!(named.iterations.len(), 1);
    assert_eq!(named.iterations[0].lane.as_deref(), Some("ui-real"));

    // `shard` and `flake` still read one selection, so the same answer is still refused for them.
    let failure = refusal(fixture.host.parse_run(&ctx, &parsed(&["flow-three-lanes"])).await);
    assert_eq!(failure.code, "affected_lanes_ambiguous");
}

// The journal and the history of earlier runs name a run by its command line, so the same options spell the same
// line whichever order they were typed in.
#[test]
fn the_same_options_spell_the_same_command_line() {
    let typed = parsed(&[
        "--remote-project",
        "--fresh-ide",
        "--filter",
        "exclude-classname=.*Slow.*",
        "--lane",
        "ui",
    ]);
    let reordered = parsed(&[
        "--lane",
        "ui",
        "--filter",
        "exclude-classname=.*Slow.*",
        "--fresh-ide",
        "--remote-project",
    ]);
    assert_eq!(typed.argv().last().map(String::as_str), Some("--remote-project"));
    assert_eq!(typed.argv(), reordered.argv());
    assert_eq!(parsed(&typed.argv().iter().map(String::as_str).collect::<Vec<_>>()), typed);
}

// --- selectors ------------------------------------------------------------------------------------------------

#[test]
fn a_selector_becomes_either_a_selection_or_a_class_name_filter() {
    let cases: [(&str, &[&str], &[&str]); 3] = [
        ("com.example.AirSmokeTest", &["com.example.AirSmokeTest"], &[]),
        (
            "com.example.AirSmokeTest#opensAProject",
            &["com.example.AirSmokeTest#opensAProject"],
            &[],
        ),
        // No package to select by, so it travels as a pattern over the class names of the documents.
        ("AirSmokeTest", &[], &[r"include-classname=(^|.*\.)AirSmokeTest$"]),
    ];
    for (filter, want_selectors, want_filters) in cases {
        let (selectors, junit5_filters) = selector_to_run_request(filter);
        assert_eq!(selectors, want_selectors, "{filter}");
        assert_eq!(junit5_filters, want_filters, "{filter}");
        // Never null on the wire: the lane daemon reads these lists with no default.
        let encoded = serde_json::to_value(RunRequest {
            selectors: selectors.clone(),
            junit5_filters: junit5_filters.clone(),
            product_stamp: String::new(),
            launch_digest: String::new(),
            active_execution_timeout_sec: 0,
            progress_gap_timeout_sec: 0,
            run_budget_sec: None,
            ide_plugins: Vec::new(),
            lane: None,
            lane_inputs: None,
            lane_classes: Vec::new(),
            session_logs: Vec::new(),
            remote_container: None,
        })
        .unwrap();
        assert!(encoded["selectors"].is_array(), "{filter}: {encoded}");
        assert!(encoded["idePlugins"].is_array(), "{filter}: {encoded}");
        assert!(encoded["junit5Filters"].is_array(), "{filter}: {encoded}");
    }
}
