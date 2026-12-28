//! The plan of a class: its suites, the VM line, the explicit-only lane, the login, a program id and the symbol calls.

use pretty_assertions::assert_eq;

use super::*;

/// The guest input that the committed lane document of `lane` states: the Central login of the live lane alone.
fn committed_input(lane: &str) -> Option<GuestInput> {
    (lane == "ui-live").then(|| GuestInput {
        input: "AIR_LIVE_CENTRAL_LOGIN".to_owned(),
        source: "air login export".to_owned(),
    })
}

/// A lane document of the live lane whose live context names the run input `input` and its host command `source`.
fn live_lane_document(input: &str, source: &str) -> String {
    json!({
        "schemaVersion": 2, "lane": "UI_LIVE", "launchProperties": [], "requirements": [], "agents": [],
        "registryAgents": [], "disabledPluginIds": [], "cliRuntimes": [],
        "services": {"jetBrainsCloud": "jba-jcp-emulator-1"},
        "live": {"loginInput": input, "loginSource": source, "proxyHosts": ["api.example.com"], "centralRuntime": "central", "centralPort": 19516,
            "centralAgents": ["codex", "claude-code", "junie"],
            "runtimes": [{"name": "claude", "environment": {}}, {"name": "junie", "environment": {}}],
            "projectUnpackRoot": "/tmp/air-ui-live/project"},
    })
    .to_string()
}

// --- names ---------------------------------------------------------------------------------------------------

/// A generated class plans every scenario of its suite, in its own lane, with the VM sequence and the host run, and a
/// class of the live lane with no host run. Asked of every committed suite, so a document the reader misreads is found
/// by name.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn every_committed_class_plans_its_suites_scenarios() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let mut qualified_lanes = BTreeSet::new();
    for document in suite_documents(&documents) {
        let suite = &document.suite;
        let result = plan(&repo.root, vec![text(&document.test_class_name)]);
        let want = every_key(&document);
        assert_eq!(scenario_keys(&result), want, "{suite}: the class planned the wrong scenarios");
        let lane = lane_word(&document);
        assert_eq!(result.lanes, [lane], "{suite}");
        assert_eq!(result.classes, vec![document.test_class_name.clone()], "{suite}");
        let vm = command_of(&result, CommandKind::Vm, lane);
        let input = committed_input(lane);
        assert_eq!(
            vm.lines,
            vec![vm_run(lane, &[&document.test_class_name], input.as_ref())],
            "{suite}"
        );
        if lane == "ui-live" {
            assert!(
                !result.commands.iter().any(|command| command.kind == CommandKind::Host),
                "{suite}: the live lane got a host run"
            );
            continue;
        }
        let host = command_of(&result, CommandKind::Host, lane);
        assert_eq!(host.lines, vec![host_line(lane, document.test_class())], "{suite}");
        // A suite of an explicit-only lane is planned when its own class names it, with the warning of its lane.
        let warning = if explicit_only(lane) {
            format!("{HOST_WARNING}; {}", explicit_warning(lane))
        } else {
            HOST_WARNING.to_owned()
        };
        assert_eq!(host.warning.as_deref(), Some(warning.as_str()), "{suite}");
        assert!(HOST_WARNING.contains("takes your screen"));
        // The fully qualified spelling is the same class. The planner cuts the package before it reads a document, so one
        // class of a lane is enough: each plan reads every document again.
        if !qualified_lanes.insert(lane) {
            continue;
        }
        let qualified = plan(
            &repo.root,
            vec![text(&format!("com.intellij.air.tests.{}", document.test_class_name))],
        );
        assert_eq!(scenario_keys(&qualified), want, "{suite}: the FQN planned the wrong scenarios");
    }
}

/// The host line of one class of a lane that has no passthrough: the label of the lane and the FQN of the class.
fn host_line(lane: &str, fqn: &str) -> String {
    let label = avl_affected::ui_lane(lane).expect("a lane of the controller").label;
    format!("./community/tools/bt.cmd {label} --filter {fqn}")
}

/// A VM line is one self-leased run: `vm.cmd run` without a receipt warms the analysis, takes a lease and releases
/// it, so the plan spells no lease script. A GUI-chat line names the Parallels guest, because that lane belongs on
/// the guest the user chose, and every other lane runs on the default Linux pool. No line names a runner, because the
/// lane daemon runs every lane.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn a_vm_line_is_one_self_leased_run_on_the_lanes_guest() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let mut seen = BTreeSet::new();
    for document in suite_documents(&documents) {
        let lane = lane_word(&document);
        if !seen.insert(lane) {
            continue;
        }
        let result = plan(&repo.root, vec![text(&document.test_class_name)]);
        let vm = command_of(&result, CommandKind::Vm, lane);
        let want = match lane {
            "gui-chat" => format!("./community/tools/vm.cmd --backend parallels run {}", document.test_class_name),
            // The guest run of the live lane needs the developer's own Central session, piped in (decision 2026-10-04-the-live-lane-runs-real-agents-in-a-linux-guest).
            "ui-live" => format!(
                "air login export | ./community/tools/vm.cmd run {} --test-env AIR_LIVE_CENTRAL_LOGIN=@-",
                document.test_class_name
            ),
            _ => format!("./community/tools/vm.cmd run {}", document.test_class_name),
        };
        assert_eq!(vm.lines, vec![want], "the {lane} lane's VM line");
        for line in &vm.lines {
            for script in ["lease acquire", "lease release", "--lease-file", "daemon warm", "jq"] {
                assert!(!line.contains(script), "a self-leased line spells {script:?}: {line}");
            }
        }
    }
    assert!(
        seen.len() >= 2,
        "the committed suites cover {} lane(s); the case needs a GUI-chat lane beside another",
        seen.len()
    );
}

/// Plans classes by lane with no catalog, the way a resolved class name adds one, and answers the plan.
fn plan_classes(classes: &[(&str, &str)]) -> PlanResult {
    plan_classes_with(classes, &[])
}

/// [`plan_classes`] in a checkout that also holds the lane documents `lanes`, each a file name and its text.
fn plan_classes_with(classes: &[(&str, &str)], lanes: &[(&str, &str)]) -> PlanResult {
    let repo = tempfile::TempDir::new().expect("a temporary checkout");
    for (name, content) in lanes {
        let path = repo.path().join(fixture::lane_document_path(name));
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(path, content).unwrap();
    }
    let notes = BtNotes::default();
    let runtime = bt_runtime(repo.path(), notes.clone());
    let selectors = ResolutionInputs::new(&runtime, air_areas());
    let mut planner = Planner::new(
        repo.path(),
        &runtime,
        &selectors,
        notes,
        Box::new(|_: &Path, _: &str| Ok::<_, Refusal>(Vec::new())),
    );
    for (class, lane) in classes {
        planner.add_class(class, lane, &format!("com.example.{class}"));
    }
    planner.finish();
    planner.result
}

/// An explicit-only lane spends a billed turn per scenario, and its guest run needs the Central login piped in. The
/// plan says both: the VM line pipes the developer's own session, and the live lane gets no host run, because
/// `lane-run` refuses it on a host. A lane with a catalog lane keeps its plain lines.
#[test]
fn an_explicit_only_class_plans_the_piped_guest_run_and_no_host_run_of_the_live_lane() {
    let live = live_lane_document("AIR_LIVE_CENTRAL_LOGIN", "air login export");
    let result = plan_classes_with(
        &[("AirLiveLaneEnvironmentUiTest", "ui-live"), ("AirFlowSessionUiTest", "ui")],
        &[("ui-live.json", &live)],
    );

    let vm = command_of(&result, CommandKind::Vm, "ui-live");
    assert_eq!(
        vm,
        &Command {
            kind: CommandKind::Vm,
            title: "the ui-live lane on a Linux VM worker, explicit-only (1 class(es))".to_owned(),
            lines: vec![
                "air login export | ./community/tools/vm.cmd run AirLiveLaneEnvironmentUiTest --test-env \
                 AIR_LIVE_CENTRAL_LOGIN=@-"
                    .to_owned()
            ],
            warning: Some(BILLED_WARNING.to_owned()),
        }
    );
    assert!(
        !result
            .commands
            .iter()
            .any(|command| command.kind == CommandKind::Host && command.title.starts_with("the ui-live lane")),
        "the live lane got a host run: {:?}",
        result.commands
    );
    assert!(BILLED_WARNING.contains("billed turn"), "{BILLED_WARNING}");
    let text = render(&result);
    assert!(
        text.contains(
            "vm: the ui-live lane on a Linux VM worker, explicit-only (1 class(es))\n  # explicit-only: every scenario \
             spends a billed turn on a real account, so no --changed, suites, shard or flake runs it\n  air login export \
             | ./community/tools/vm.cmd run AirLiveLaneEnvironmentUiTest --test-env AIR_LIVE_CENTRAL_LOGIN=@-\n"
        ),
        "{text}"
    );

    let perf = plan_classes(&[("AirLongSessionPerformanceUiTest", "ui-perf")]);
    let perf_host = command_of(&perf, CommandKind::Host, "ui-perf");
    assert_eq!(
        perf_host.warning.as_deref(),
        Some(format!("{HOST_WARNING}; {EXPLICIT_WARNING}").as_str()),
        "the perf lane is explicit-only, and its scenarios spend no billed turn"
    );

    let ui = command_of(&result, CommandKind::Vm, "ui");
    assert_eq!(ui.title, "the ui lane on a Linux VM worker (1 class(es))");
    assert_eq!(ui.lines, vec!["./community/tools/vm.cmd run AirFlowSessionUiTest".to_owned()]);
    assert_eq!(ui.warning, None);
    let ui_host = command_of(&result, CommandKind::Host, "ui");
    assert_eq!(
        ui_host.lines,
        vec![
            "./community/tools/bt.cmd //plugins/air/tests/integration/ui:ui_lane_test --filter com.example.AirFlowSessionUiTest".to_owned()
        ]
    );
    assert_eq!(ui_host.warning.as_deref(), Some(HOST_WARNING));
}

// The VM line of the live lane pipes the login that the live context of its committed lane document names, so the
// planner keeps no copy of the run input or of its host command. A lane document that is not there leaves the line
// without a pipe. One that does not read gives a note too, and the guest run then fails and names its input.
#[test]
fn the_vm_line_pipes_the_login_that_the_lane_document_names() {
    let class = [("AirLiveLaneEnvironmentUiTest", "ui-live")];
    let qa = live_lane_document("AIR_QA_CENTRAL_LOGIN", "air login export --account qa");

    let named = plan_classes_with(&class, &[("ui-live.json", &qa)]);
    let without = plan_classes(&class);
    let broken = plan_classes_with(&class, &[("ui-live.json", "{\"lane\": \"UI_LIVE\"")]);

    assert_eq!(
        command_of(&named, CommandKind::Vm, "ui-live").lines,
        [
            "air login export --account qa | ./community/tools/vm.cmd run AirLiveLaneEnvironmentUiTest --test-env \
          AIR_QA_CENTRAL_LOGIN=@-"
        ]
    );
    assert_eq!(notes_of(&named), notes_of(&without));
    let plain = ["./community/tools/vm.cmd run AirLiveLaneEnvironmentUiTest".to_owned()];
    assert_eq!(command_of(&without, CommandKind::Vm, "ui-live").lines, plain);
    assert_eq!(command_of(&broken, CommandKind::Vm, "ui-live").lines, plain);
    let notes = notes_of(&broken);
    assert!(
        notes.contains("the lane document ")
            && notes.contains("ui-live.json")
            && notes.contains("the VM line of ui-live names no guest input"),
        "{notes}"
    );
}

/// A scenario name, a suite id, a step id and a check id each reach the scenarios that carry them, and a class
/// that runs more scenarios than were asked for says so, because `run` cannot select one of them.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn a_program_id_reaches_the_scenarios_that_run_it() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let Some(widest) = widest(&suite_documents(&documents)) else {
        return;
    };
    let first = &widest.profiles[0];
    let key = format!("{}/{}@{}", widest.test_class_name, first.name, lane_word(&widest));

    let result = plan(&repo.root, vec![text(&first.name)]);
    assert!(
        scenario_keys(&result).contains(&key),
        "the scenario name planned {:?}",
        scenario_keys(&result)
    );
    let wider = format!("{} runs {} scenarios", widest.test_class_name, widest.profiles.len());
    assert!(
        notes_of(&result).contains(&wider),
        "a class wider than the ask is not noted: {:?}",
        result.notes
    );

    let suite = plan(&repo.root, vec![text(&widest.suite)]);
    assert!(
        suite.scenarios.len() >= widest.profiles.len(),
        "the suite id planned {:?}",
        scenario_keys(&suite)
    );

    for step in &first.steps {
        let reached = plan(&repo.root, vec![text(&step.step)]);
        assert!(
            scenario_keys(&reached).contains(&key),
            "the step {} did not reach the scenario that walks it: {:?}",
            step.step,
            scenario_keys(&reached)
        );
        for instruction in step.operations.iter().flat_map(|operation| &operation.instructions) {
            if instruction.assertion.is_empty() {
                continue;
            }
            let checked = plan(&repo.root, vec![text(&instruction.assertion)]);
            assert!(
                scenario_keys(&checked).contains(&key),
                "the check {} did not reach its scenario: {:?}",
                instruction.assertion,
                scenario_keys(&checked)
            );
        }
    }
}

/// A checkout that the fake accio answers: one generated suite, so the catalog reads, and the authored class
/// `AirFlowSmokeTest` in the module of the jcp lane.
fn accio_runtime() -> bt_core::fake::FakeRuntime {
    let catalog = avl_affected::fixture::catalog_table();
    let fake = bt_core::fake::FakeRuntime::new([(
        format!("{}/rename-session.json", catalog.flow_profile_dir()).as_str(),
        avl_affected::fixture::suite_document_text("rename-session", "UI", "AirRenameSessionGeneratedFlowUiTest", "flow-rename-session")
            .as_str(),
    )]);
    let root = "plugins/air/tests/integration/jcp";
    fake.add_class(
        "plugins/air/tests/integration/jcp/testSrc/flow/AirFlowSmokeTest.kt",
        "com.intellij.air.integration.flow.AirFlowSmokeTest",
    );
    fake.add_module(bt_core::fake::module_entry_json(
        root,
        Some(&bt_core::fake::jps_json("intellij.air.jcp", root, &[("testSrc", true)], None)),
        &[],
        Some(&[
            bt_core::fake::target_json(root, "jvm_library", "jcp_test_lib", Some("intellij.air.jcp"), &[], &[]),
            bt_core::fake::target_json(root, "jps_test", "jcp_test", None, &[], &["jcp_test_lib"]),
        ]),
    ));
    fake
}

/// Plans `inputs` through the fake accio of `fake`.
fn plan_through(fake: &bt_core::fake::FakeRuntime, inputs: Vec<Input>) -> PlanResult {
    let selectors = ResolutionInputs::new(fake, air_areas());
    Planner::new(
        Path::new(bt_core::fake::REPO_ROOT),
        fake,
        &selectors,
        BtNotes::default(),
        Box::new(|_: &Path, _: &str| Ok::<_, Refusal>(Vec::new())),
    )
    .plan(inputs)
    .unwrap_or_else(|error| panic!("the planner refused: {error:#}"))
}

/// The unmapped entries of a plan, each as its path and its reason.
fn unmapped_reasons(result: &PlanResult) -> Vec<(&str, &str)> {
    result
        .unmapped
        .iter()
        .map(|entry| (entry.path.as_str(), entry.reason.as_str()))
        .collect()
}

/// The classes of a plan are resolved after the last input, with one `symbol` call of accio for all of them. A class
/// of a UI lane plans its lane, and a class that accio does not know is unmapped.
#[test]
fn the_classes_of_a_plan_cost_one_symbol_call() {
    let fake = accio_runtime();
    let result = plan_through(&fake, vec![text("AirFlowSmokeTest NoSuchUiTest")]);
    assert_eq!(result.classes, ["AirFlowSmokeTest"]);
    assert_eq!(result.lanes, ["jcp"]);
    assert_eq!(unmapped_reasons(&result), [("NoSuchUiTest", reason::UNKNOWN_NAME)]);
    let symbol_calls: Vec<String> = fake.accio_calls().into_iter().filter(|call| call.starts_with("symbol")).collect();
    assert_eq!(symbol_calls, ["symbol AirFlowSmokeTest NoSuchUiTest --kind class --limit 200"]);
}

/// A failed prefetch is the refusal of each name: each class is unmapped with the words of accio, the plan goes on,
/// and accio gets no second call.
#[test]
fn a_failed_prefetch_unmaps_each_class_without_a_second_call() {
    let fake = accio_runtime();
    fake.answer_accio(
        "symbol AirFlowSmokeTest NoSuchUiTest --kind class --limit 200",
        Err(bt_core::accio::accio_failed("accio exited with 1:\nno index")),
    );
    let result = plan_through(&fake, vec![text("AirFlowSmokeTest NoSuchUiTest")]);
    assert_eq!(result.classes, Vec::<String>::new());
    assert_eq!(
        unmapped_reasons(&result),
        [("AirFlowSmokeTest", reason::UNKNOWN_NAME), ("NoSuchUiTest", reason::UNKNOWN_NAME)]
    );
    assert!(
        result.unmapped[0].detail.as_deref().unwrap_or_default().contains("no index"),
        "{:?}",
        result.unmapped[0]
    );
    assert_eq!(
        fake.accio_calls(),
        ["symbol AirFlowSmokeTest NoSuchUiTest --kind class --limit 200"]
    );
}
