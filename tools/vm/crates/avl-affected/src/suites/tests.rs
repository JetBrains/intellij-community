use bt_core::fake::{FakeRuntime, refusal};
use pretty_assertions::assert_eq;

use super::*;
use crate::fixture::{SuiteFixture, area, catalog_table, classes_of, document_path, flow_catalog_tree, reaching};

fn catalog() -> FakeRuntime {
    FakeRuntime::with_tree(&flow_catalog_tree())
}

fn selector(raw: &str) -> NamedSelector {
    NamedSelector::classify(raw)
        .unwrap_or_else(|failure| panic!("{raw} refused: {failure}"))
        .unwrap_or_else(|| panic!("{raw} is no flow or suite id"))
}

/// The details of a refusal, parsed from their JSON text.
fn parsed_details(failure: &Refusal) -> Option<serde_json::Value> {
    failure
        .details_json_text()
        .map(|text| serde_json::from_str(text).expect("the details are JSON text"))
}

/// A flow id and a suite id are read from their spelling alone; any other selector is no named selector, and neither
/// takes a method.
#[test]
fn a_flow_id_and_a_suite_id_are_read_from_their_spelling() {
    assert_eq!(
        NamedSelector::classify("flow-rename-session"),
        Ok(Some(NamedSelector::new(NamedKind::Flow, "flow-rename-session")))
    );
    assert_eq!(
        NamedSelector::classify("rename-session"),
        Ok(Some(NamedSelector::new(NamedKind::Suite, "rename-session")))
    );
    for other in [
        "RenameSessionTest",
        "a.b.RenameSessionTest",
        "plugins/air",
        "//a:b",
        "rename",
        "flow",
    ] {
        assert_eq!(NamedSelector::classify(other), Ok(None), "{other}");
    }
    let failure = refusal(NamedSelector::classify("flow-rename-session#one"));
    assert_eq!(failure.message, "A flow selector cannot carry a #method");
}

/// A flow names the suites whose scenarios walk it, each with its lane and one class filter.
#[test]
fn a_flow_names_the_suites_that_walk_it() {
    let affected = named_suites(&catalog(), catalog_table(), &selector("flow-new-session-terminal")).expect("named");
    assert_eq!(classes_of(&affected), "ui-real/AirNewSessionTerminalGeneratedFlowUiTest");
    assert_eq!(affected.suites[0].via, ["flow:flow-new-session-terminal"]);
    assert_eq!(
        suite_class_filters(&classes_of_lane(&affected, "ui-real"), "ui-real"),
        Ok(vec![
            r"include-classname=(^|.*\.)AirNewSessionTerminalGeneratedFlowUiTest$".to_owned()
        ])
    );
}

/// Two lanes are one refusal, the same one `run --changed` gives, and `--lane` settles it. The refusal names every
/// lane and chooses none, because a GUI-chat suite may drive the physical pointer.
#[test]
fn a_flow_of_two_lanes_is_refused_until_lane_settles_it() {
    let flow = selector("flow-manage-launch-preset");
    let affected = named_suites(&catalog(), catalog_table(), &flow).expect("named");
    let subject = describe_named(&flow);
    let failure = refusal(choose_lane(area(), &affected, None, &subject));
    assert_eq!((failure.code.as_ref(), failure.exit), ("affected_lanes_ambiguous", exit::USAGE));
    assert!(
        failure
            .message
            .contains("the scenarios of flow-manage-launch-preset reach 2 suite(s): ui 1, gui-chat 1"),
        "{}",
        failure.message
    );
    assert!(
        failure.message.contains("pass --lane with one of ui, gui-chat"),
        "{}",
        failure.message
    );

    assert_eq!(choose_lane(area(), &affected, Some("ui"), &subject), Ok("ui".to_owned()));
    assert_eq!(
        classes_of_lane(&affected, "ui"),
        ["AirManageLaunchPresetQuickStartGeneratedFlowUiTest"]
    );

    let unreached = refusal(choose_lane(area(), &affected, Some("ui-real"), &subject));
    assert_eq!(unreached.code, "no_affected_suite");
    assert!(
        unreached
            .message
            .contains("no ui-real suite covers the scenarios of flow-manage-launch-preset"),
        "{}",
        unreached.message
    );
}

/// A suite id names that one suite, on its own lane, whatever else its flow reaches.
#[test]
fn a_suite_id_names_its_one_suite() {
    let affected = named_suites(&catalog(), catalog_table(), &selector("manage-launch-preset")).expect("named");
    assert_eq!(classes_of(&affected), "gui-chat/AirManageLaunchPresetGeneratedFlowUiTest");
    assert_eq!(affected.suites[0].via, ["suite:manage-launch-preset"]);
}

/// The flow catalog tree with a suite of the explicit-only lane `ui-perf`, which walks the launch-preset flow and
/// lives in the module of the launch-preset suites.
fn catalog_with_a_perf_suite() -> FakeRuntime {
    let mut tree = flow_catalog_tree();
    let perf = SuiteFixture {
        suite: "long-session-performance",
        lane: "UI_PERF",
        class_name: "AirLongSessionPerformanceUiTest",
        flow: "flow-manage-launch-preset",
        modules: vec!["intellij.air.session"],
        implementation_flows: vec![],
    };
    tree.insert(document_path(perf.suite), perf.text());
    FakeRuntime::with_tree(&tree)
}

// A flow never reaches a suite of an explicit-only lane, though one of its scenarios walks the flow (decision
// 2026-10-04-the-live-lane-runs-real-agents-in-a-linux-guest). A suite id of that lane is refused, and the refusal
// names the lane that runs it.
#[test]
fn no_flow_or_suite_id_reaches_a_suite_of_an_explicit_only_lane() {
    let fake = catalog_with_a_perf_suite();
    let flow = named_suites(&fake, catalog_table(), &selector("flow-manage-launch-preset")).expect("the flow names suites");
    assert!(
        flow.suites.iter().all(|suite| suite.suite != "long-session-performance"),
        "{:?}",
        flow.suites
    );
    assert!(!flow.lanes.iter().any(|lane| lane == "ui-perf"), "{:?}", flow.lanes);
    let refused = refusal(named_suites(&fake, catalog_table(), &selector("long-session-performance")));
    assert_eq!(refused.code, "explicit_only_lane");
    assert_eq!(
        refused.message,
        "the suite long-session-performance belongs to the explicit-only lane ui-perf, which no suite id, flow or changed \
         path reaches; run it with --lane ui-perf"
    );
}

/// A `@flow` tag and a flow selector answer through one relation, so an implementation flow reaches the suites of
/// the story flows that implement it.
#[test]
fn an_implementation_flow_selects_the_suites_of_its_story_flows() {
    let mut tree = flow_catalog_tree();
    reaching(
        &mut tree,
        "new-session-terminal",
        &["intellij.air.terminal"],
        &["flow-new-session-launch"],
    );
    let affected = named_suites(
        &FakeRuntime::with_tree(&tree),
        catalog_table(),
        &NamedSelector::new(NamedKind::Flow, "flow-new-session-launch"),
    )
    .expect("named");
    assert_eq!(classes_of(&affected), "ui-real/AirNewSessionTerminalGeneratedFlowUiTest");
    assert_eq!(affected.suites[0].via, ["flow:flow-new-session-launch"]);
}

/// An id nothing knows names the nearest ids. A flow with committed story text and no suite is a different answer,
/// `no_affected_suite` with its own reason, because the next action is an authored suite, not a spelling fix.
#[test]
fn an_unknown_id_names_the_nearest_and_an_uncovered_flow_says_no_suite_tests_it() {
    let mut tree = flow_catalog_tree();
    let text_dir = catalog_table().flow_text_dir();
    tree.insert(format!("{text_dir}/flow-java-to-kotlin.txt"), "Java to Kotlin\n".to_owned());
    tree.insert(format!("{text_dir}/index.txt"), "flows\n".to_owned());
    let flow_hint = format!("(no similar id; a flow id is a story flow under {text_dir}");
    let suite_hint = format!(
        "(no similar id; a suite id is the name of a document under {}",
        catalog_table().flow_profile_dir()
    );
    for (raw, fragment) in [
        ("flow-manage-launch-prest", "did you mean  flow-manage-launch-preset"),
        ("flow-java-to-kotln", "did you mean  flow-java-to-kotlin"),
        ("manage-launch-prest", "did you mean  manage-launch-preset"),
        ("flow-nothing-like-it", flow_hint.as_str()),
        ("nothing-like-it", suite_hint.as_str()),
    ] {
        let fake = FakeRuntime::with_tree(&tree);
        let failure = refusal(named_suites(&fake, catalog_table(), &selector(raw)));
        assert_eq!((failure.code.as_ref(), failure.exit), ("usage", exit::USAGE), "{raw}");
        assert!(failure.message.contains(fragment), "{raw}: {}", failure.message);
    }

    let failure = refusal(named_suites(
        &FakeRuntime::with_tree(&tree),
        catalog_table(),
        &selector("flow-java-to-kotlin"),
    ));
    assert_eq!((failure.code.as_ref(), failure.exit), ("no_affected_suite", exit::USAGE));
    assert!(
        failure
            .message
            .contains(&format!("flow-java-to-kotlin: {REASON_NO_SUITE_TESTS_FLOW}")),
        "{}",
        failure.message
    );
    assert_eq!(
        parsed_details(&failure),
        Some(json!({"flow": "flow-java-to-kotlin", "reason": REASON_NO_SUITE_TESTS_FLOW}))
    );
}

/// The listing shows every lane a flow reaches, before `--lane` narrows it.
#[test]
fn list_names_every_suite_of_a_flow() {
    let affected = named_suites(&catalog(), catalog_table(), &selector("flow-manage-launch-preset")).expect("named");
    let text = affected_text(&affected);
    for expected in [
        "gui-chat AirManageLaunchPresetGeneratedFlowUiTest (manage-launch-preset) via flow:flow-manage-launch-preset",
        "ui AirManageLaunchPresetQuickStartGeneratedFlowUiTest (manage-launch-preset-quick-start)",
    ] {
        assert!(text.contains(expected), "no {expected:?} in:\n{text}");
    }
}

/// A scenario walks a flow it does not tell when one of its steps belongs to that flow. The planner and the flow
/// selector both ask this rule.
#[test]
fn a_scenario_walks_the_flows_of_its_steps() {
    let scenario = ScenarioFlows {
        flow: "flow-add-to-agent-context".to_owned(),
        step_flows: vec![
            "flow-add-to-agent-context".to_owned(),
            "flow-send-message-with-context".to_owned(),
            String::new(),
        ],
    };
    assert!(scenario.walks("flow-add-to-agent-context") && scenario.walks("flow-send-message-with-context"));
    assert!(!scenario.walks("flow-rename-session") && !scenario.walks(""));
    assert_eq!(scenario.flows(), ["flow-add-to-agent-context", "flow-send-message-with-context"]);
}

/// A generated class name is embedded in the pattern unquoted, so a name that is not a plain identifier is refused
/// rather than allowed to widen or narrow the filter.
#[test]
fn a_suite_class_filter_accepts_only_a_plain_identifier() {
    assert_eq!(
        suite_class_filters(&["AirOneGeneratedFlowUiTest".to_owned()], "ui"),
        Ok(vec![r"include-classname=(^|.*\.)AirOneGeneratedFlowUiTest$".to_owned()])
    );
    for corrupt in ["a.B", "B$Nested", r"B\E", ""] {
        let failure = refusal(suite_class_filters(&[corrupt.to_owned()], "ui"));
        assert_eq!(failure.code, "affected_class_unpatternable", "{corrupt:?}");
    }
}

/// Past the first few unmapped paths the refusal counts the rest, and its details carry every one.
#[test]
fn the_no_suite_refusal_names_the_first_paths_and_counts_the_rest() {
    let affected = Affected {
        unmapped: (0..UNMAPPED_LINES_PER_REASON + 3)
            .map(|index| UnmappedPath {
                path: format!("plugins/air/notes/N{index}.kt"),
                reason: "module_not_walked".to_owned(),
                ..UnmappedPath::default()
            })
            .collect(),
        ..Affected::default()
    };
    let failure = refusal(choose_lane(area(), &affected, None, CHANGED_PATHS_SUBJECT));
    assert!(failure.message.contains("and 3 more"), "{}", failure.message);
    assert!(!failure.message.contains("N12.kt"), "{}", failure.message);
    assert!(failure.message.contains("[@test]"), "{}", failure.message);
    let details = parsed_details(&failure).expect("the details carry the answer");
    assert_eq!(details["affected"]["unmapped"].as_array().map(Vec::len), Some(13));
}

/// A settled answer is its one lane, and the counts follow the declared lane order rather than the sorted one.
#[test]
fn one_lane_is_chosen_and_the_counts_follow_the_declared_order() {
    let affected = named_suites(&catalog(), catalog_table(), &selector("flow-manage-launch-preset")).expect("named");
    assert_eq!(affected.lanes, ["gui-chat", "ui"]);
    let counts = lane_counts(area(), &affected);
    assert_eq!(lane_counts_text(&counts), "ui 1, gui-chat 1");
    assert_eq!(counted_lane_names(&counts), ["ui", "gui-chat"]);
    let single = named_suites(&catalog(), catalog_table(), &selector("new-session-terminal")).expect("named");
    assert_eq!(choose_lane(area(), &single, None, "x"), Ok("ui-real".to_owned()));
    assert_eq!(choose_lane(area(), &affected, Some("gui-chat"), "x"), Ok("gui-chat".to_owned()));
}

/// An answer reads back as the answer it was, so a caller that parses the JSON sees every field.
#[test]
fn an_answer_reads_back_from_its_json() {
    let affected = named_suites(&catalog(), catalog_table(), &selector("flow-manage-launch-preset")).expect("named");
    let read: Affected = serde_json::from_str(&serde_json::to_string(&affected).expect("serializes")).expect("reads back");
    assert_eq!(read, affected);
}
