use std::fs;
use std::path::Path;

use pretty_assertions::assert_eq;
use serde_json::json;
use tempfile::TempDir;

use avl_wire::daemon::LaneClass;

use super::*;

/// A suite document of `lane` with the test class `class` and `scenarios` scenarios that run nothing.
fn suite(name: &str, lane: &str, class: &str, scenarios: usize) -> String {
    let profiles: Vec<_> = (0..scenarios)
        .map(|index| {
            json!({"name": format!("scenario {index}"), "fixture": "fixture", "flow": "flow-one", "flags": {},
                "followsLastUsedPreset": false, "requiresPromptProbe": false, "setups": [], "steps": []})
        })
        .collect();
    json!({
        "schemaVersion": 2, "suite": name, "lane": lane, "testClassName": class, "restartsIde": false,
        "labels": [{"name": "testClass", "value": format!("com.intellij.air.integration.flow.generated.ui.{class}")}],
        "modules": [], "implementationFlows": [],
        "vocabulary": {"runnerAnswers": [], "actions": {}, "assertions": {}},
        "profiles": profiles,
    })
    .to_string()
}

/// The flow vocabulary file of [`documents`], and its digest.
const VOCABULARY: &str = "{\"actions\":{\n}}\n";
const VOCABULARY_DIGEST: &str = "9a94d68734a668df684ca70106e71aed9da1748f2bacabd12481cd152595f675";

/// A resource root with the committed lane document of the lane `UI`, a flow vocabulary file, and three suite
/// documents: two of `UI`, one of `GUI_CHAT`.
fn documents() -> TempDir {
    let root = TempDir::new().unwrap();
    let lanes = root.path().join(avl_wire::program::LANE_DOCUMENT_DIRECTORY);
    let suites = root.path().join(avl_wire::program::SUITE_DOCUMENT_DIRECTORY);
    fs::create_dir_all(&lanes).unwrap();
    fs::create_dir_all(&suites).unwrap();
    let lane = avl_testkit::crate_path!("testdata/lane-context/ui.json");
    fs::copy(&lane, lanes.join("ui.json")).unwrap();
    fs::write(root.path().join(avl_wire::program::FLOW_VOCABULARY_FILE), VOCABULARY).unwrap();
    for (name, lane, class, scenarios) in [
        ("rename-session", "UI", "AirRenameSessionGeneratedFlowUiTest", 2),
        ("add-to-agent-context", "UI", "AirAddToAgentContextGeneratedFlowUiTest", 3),
        ("chat-reply", "GUI_CHAT", "AirChatReplyGeneratedFlowUiTest", 1),
    ] {
        fs::write(suites.join(format!("{name}.json")), suite(name, lane, class, scenarios)).unwrap();
    }
    root
}

fn selected(root: &Path, lane: &str, selectors: &[&str]) -> Result<Selection, String> {
    filtered(root, lane, selectors, &[])
}

fn filtered(root: &Path, lane: &str, selectors: &[&str], filters: &[&str]) -> Result<Selection, String> {
    planned(root, lane, selectors, filters, &[])
}

fn planned(root: &Path, lane: &str, selectors: &[&str], filters: &[&str], lane_classes: &[LaneClass]) -> Result<Selection, String> {
    let owned = |texts: &[&str]| texts.iter().map(|text| (*text).to_owned()).collect::<Vec<String>>();
    select(&SelectionInputs {
        lane,
        lane_documents: root,
        suite_documents: root,
        selectors: &owned(selectors),
        junit5_filters: &owned(filters),
        lane_classes,
        split: &RunnerSplit::WHOLE,
        remote_project: false,
    })
}

/// The share of the runner `index` of `count` runners of the lane `ui` of `root`, in a run with a remote container.
fn remote_share(root: &Path, index: u32, count: u32) -> Result<Selection, String> {
    select(&SelectionInputs {
        lane: "ui",
        lane_documents: root,
        suite_documents: root,
        selectors: &[],
        junit5_filters: &[],
        lane_classes: &[],
        split: &RunnerSplit {
            index,
            count,
            durations: None,
        },
        remote_project: true,
    })
}

/// Writes `lines` as the remote project skip list of `root`, after a comment line.
fn write_skips(root: &Path, lines: &[&str]) {
    let text = format!(
        "# The scenarios that a run with a remote project does not run.\n{}\n",
        lines.join("\n")
    );
    fs::write(root.join(REMOTE_PROJECT_SKIPS_FILE), text).unwrap();
}

/// The names of the scenarios of each suite of `selection`, by test class.
fn scenarios(selection: &Selection) -> Vec<(&str, Vec<&str>)> {
    selection
        .suites
        .iter()
        .map(|suite| {
            (
                suite.program.test_class_name.as_str(),
                suite.program.profiles.iter().map(|profile| profile.name.as_str()).collect(),
            )
        })
        .collect()
}

/// The test class and the scenario of each skipped case of `selection`.
fn skipped(selection: &Selection) -> Vec<(&str, &str)> {
    selection
        .skipped
        .iter()
        .map(|(case, _)| (case.class_name.rsplit('.').next().unwrap(), case.name.as_str()))
        .collect()
}

// A scenario of the remote project skip list fails in each run with a remote container. A run reruns a failed scenario
// only when few scenarios failed, so such a run must not run a listed scenario. It reports the scenario as skipped,
// with the reason of the list, and its plan counts only the scenarios that run. A suite whose scenarios are all listed
// leaves the run, so no IDE launches for it. A run without a remote container runs each scenario.
#[test]
fn only_a_run_with_a_remote_container_skips_the_scenarios_of_the_remote_project_skip_list() {
    let root = documents();
    write_skips(
        root.path(),
        &[
            "AirRenameSessionGeneratedFlowUiTest#scenario 1\tIJAI-9011: no session starts in air-mux.",
            "AirAddToAgentContextGeneratedFlowUiTest#scenario 0\tIJAI-9012: no air-ide.",
            "AirAddToAgentContextGeneratedFlowUiTest#scenario 1\tIJAI-9012: no air-ide.",
            "AirAddToAgentContextGeneratedFlowUiTest#scenario 2\tIJAI-9012: no air-ide.",
            "AirChatReplyGeneratedFlowUiTest#scenario 0\tIJAI-9013: a scenario of another lane.",
        ],
    );

    let remote = remote_share(root.path(), 0, 1).unwrap();
    assert_eq!(scenarios(&remote), [("AirRenameSessionGeneratedFlowUiTest", vec!["scenario 0"])]);
    assert_eq!(remote.suites[0].raw_profiles.len(), 1);
    assert_eq!(
        skipped(&remote),
        [
            ("AirAddToAgentContextGeneratedFlowUiTest", "scenario 0"),
            ("AirAddToAgentContextGeneratedFlowUiTest", "scenario 1"),
            ("AirAddToAgentContextGeneratedFlowUiTest", "scenario 2"),
            ("AirRenameSessionGeneratedFlowUiTest", "scenario 1"),
        ]
    );
    let (case, reason) = &remote.skipped[3];
    assert_eq!(
        (case.suite.as_str(), case.class_name.as_str()),
        (
            "rename-session",
            "com.intellij.air.integration.flow.generated.ui.AirRenameSessionGeneratedFlowUiTest"
        ),
        "a skipped case has the identity of the case of a run"
    );
    assert_eq!(
        reason,
        "scenario 'scenario 1' does not run with a remote project: IJAI-9011: no session starts in air-mux. \
         (remote-project-skips.tsv)"
    );
    let plan = plan_of(&remote, true);
    assert_eq!(plan.discovered_executions, 1);
    assert_eq!(plan.class_names, ["AirRenameSessionGeneratedFlowUiTest"]);
    assert_eq!(
        remote.notes("ui"),
        ["lane ui: 4 scenario(s) of remote-project-skips.tsv do not run with a remote project"]
    );

    let local = selected(root.path(), "ui", &[]).unwrap();
    assert_eq!(plan_of(&local, false).discovered_executions, 5);
    assert_eq!(local.skipped, []);
    assert_eq!(local.notes("ui"), Vec::<String>::new());
}

// The runners of a split report into one build. So the list applies after the split, and each runner reports the
// skipped scenarios of its own share only.
#[test]
fn each_runner_of_a_split_skips_the_listed_scenarios_of_its_own_share() {
    let root = documents();
    write_skips(
        root.path(),
        &[
            "AirRenameSessionGeneratedFlowUiTest#scenario 1\tIJAI-9011",
            "AirAddToAgentContextGeneratedFlowUiTest#scenario 0\tIJAI-9012",
        ],
    );
    let first = remote_share(root.path(), 0, 2).unwrap();
    assert_eq!(skipped(&first), [("AirAddToAgentContextGeneratedFlowUiTest", "scenario 0")]);
    assert_eq!(
        scenarios(&first),
        [("AirAddToAgentContextGeneratedFlowUiTest", vec!["scenario 1", "scenario 2"])]
    );
    let second = remote_share(root.path(), 1, 2).unwrap();
    assert_eq!(skipped(&second), [("AirRenameSessionGeneratedFlowUiTest", "scenario 1")]);
    assert_eq!(scenarios(&second), [("AirRenameSessionGeneratedFlowUiTest", vec!["scenario 0"])]);
    let notes = second.notes("ui");
    assert_eq!(
        (notes.len(), notes.first().map(String::as_str), notes.last()),
        (
            2,
            Some("lane ui: 1 scenario(s) of remote-project-skips.tsv do not run with a remote project"),
            second.split_note.as_ref()
        ),
        "the note of the list, then the note of the split"
    );
}

// A list that cannot be read would run the scenarios that it means to stop. So a run with a remote container refuses
// it before the IDE launches, and the refusal names the file and the line. A run without a remote container does not
// read the list.
#[test]
fn a_remote_project_skip_list_that_cannot_be_read_refuses_only_a_run_with_a_remote_container() {
    let root = documents();
    write_skips(root.path(), &["AirRenameSessionGeneratedFlowUiTest#scenario 1 IJAI-9011"]);
    assert_eq!(
        remote_share(root.path(), 0, 1).unwrap_err(),
        format!(
            "remote-project-skips.tsv of {}: line 2 has no tab between the scenario and its reason",
            root.path().display()
        )
    );
    assert_eq!(selected(root.path(), "ui", &[]).unwrap().suites.len(), 2);
}

fn lane_class(suite: &str, test_class_name: &str) -> LaneClass {
    LaneClass {
        suite: suite.to_owned(),
        test_class_name: test_class_name.to_owned(),
    }
}

// The bridge of the lane must serve the vocabulary of the documents, so the selection carries the digest of the file. A
// root without the file is refused, so a stale documents jar fails before the IDE launches.
#[test]
fn the_selection_carries_the_digest_of_the_flow_vocabulary_file_and_a_root_without_it_is_refused() {
    let root = documents();
    assert_eq!(selected(root.path(), "ui", &[]).unwrap().vocabulary_digest, VOCABULARY_DIGEST);

    fs::remove_file(root.path().join(avl_wire::program::FLOW_VOCABULARY_FILE)).unwrap();
    assert_eq!(
        selected(root.path(), "ui", &[]).unwrap_err(),
        format!("{} holds no flow-vocabulary.json", root.path().display())
    );
}

// A build server knows a test by its name, and a run with a remote container runs the scenarios of a run without one.
// So only the plan of a run with a remote container holds the case label, which ends the name of each of its cases.
#[test]
fn only_the_plan_of_a_run_with_a_remote_container_holds_the_case_label() {
    let root = documents();
    let selection = selected(root.path(), "ui", &[]).unwrap();
    let remote = plan_of(&selection, true);
    assert_eq!(remote.case_label.as_deref(), Some("remote project"));
    assert_eq!(remote.discovered_executions, 5);
    assert_eq!(remote.executions.len(), 5);
    assert_eq!(remote.executions[0].display_name, "scenario 0");

    let local = plan_of(&selection, false);
    assert_eq!(local.case_label, None);
    assert_eq!((local.class_names, local.executions), (remote.class_names, remote.executions));
}

// The plan names every suite of the lane that the controller names. A suite with no suite document is planned as an
// undocumented suite, and the selectors and the class filters narrow it as they narrow a document.
#[test]
fn a_lane_class_without_a_suite_document_is_planned_and_narrowed_like_a_document() {
    let root = documents();
    let lane_classes = [
        lane_class("add-to-agent-context", "AirAddToAgentContextGeneratedFlowUiTest"),
        lane_class("genui-host", "AirGenUiHostUiTest"),
    ];
    let undocumented =
        |selection: &Selection| -> Vec<String> { selection.undocumented.iter().map(|class| class.test_class_name.clone()).collect() };

    let all = planned(root.path(), "ui", &[], &[], &lane_classes).unwrap();
    assert_eq!(
        all.class_names(),
        [
            "AirAddToAgentContextGeneratedFlowUiTest",
            "AirGenUiHostUiTest",
            "AirRenameSessionGeneratedFlowUiTest"
        ]
    );
    assert_eq!(undocumented(&all), ["AirGenUiHostUiTest"]);

    let selected = planned(root.path(), "ui", &["com.intellij.air.AirGenUiHostUiTest"], &[], &lane_classes).unwrap();
    assert!(selected.suites.is_empty());
    assert_eq!(selected.class_names(), ["AirGenUiHostUiTest"]);

    let by_class = planned(
        root.path(),
        "ui",
        &[],
        &[r"include-classname=(^|.*\.)AirGenUiHostUiTest$"],
        &lane_classes,
    )
    .unwrap();
    assert!(by_class.suites.is_empty());
    assert_eq!(undocumented(&by_class), ["AirGenUiHostUiTest"]);

    let excluded = planned(
        root.path(),
        "ui",
        &[],
        &[r"exclude-classname=(^|.*\.)AirGenUiHostUiTest$"],
        &lane_classes,
    )
    .unwrap();
    assert_eq!(excluded.undocumented, []);
    assert_eq!(
        classes(&excluded),
        ["AirAddToAgentContextGeneratedFlowUiTest", "AirRenameSessionGeneratedFlowUiTest"]
    );
}

// A suite with no suite document fails as unsupported, and the reason says why the lane daemon cannot run it.
#[test]
fn an_undocumented_suite_fails_as_unsupported_with_its_reason() {
    let undocumented = undocumented_failure(&lane_class("composer", "AirComposerGeneratedFlowUiTest"), "ui").typed();
    assert_eq!(undocumented.kind.as_deref(), Some("lane_unsupported"));
    assert!(
        undocumented.message.as_deref().unwrap().contains("hold no document of it"),
        "{undocumented:?}"
    );
}

fn classes(selection: &Selection) -> Vec<&str> {
    selection
        .suites
        .iter()
        .map(|suite| suite.program.test_class_name.as_str())
        .collect()
}

// The class filter of a suite keeps the document whose class it matches as a whole, in any package. An exclude
// filter and a package filter narrow too. A tag filter and a filter that keeps nothing are refusals.
#[test]
fn the_junit5_filters_narrow_the_documents_by_their_class() {
    let root = documents();
    let suite = filtered(
        root.path(),
        "ui",
        &[],
        &[r"include-classname=(^|.*\.)AirRenameSessionGeneratedFlowUiTest$"],
    )
    .unwrap();
    assert_eq!(classes(&suite), ["AirRenameSessionGeneratedFlowUiTest"]);
    let shard = filtered(root.path(), "ui", &[], &["include-classname=.*(AirRename|AirAddToAgent).*"]).unwrap();
    assert_eq!(classes(&shard).len(), 2);
    let excluded = filtered(root.path(), "ui", &[], &["exclude-classname=.*AirRename.*"]).unwrap();
    assert_eq!(classes(&excluded), ["AirAddToAgentContextGeneratedFlowUiTest"]);
    let package = filtered(root.path(), "ui", &[], &["include-package=com.intellij.air.integration.flow"]).unwrap();
    assert_eq!(classes(&package).len(), 2);
    let other = filtered(root.path(), "ui", &[], &["include-package=com.intellij.air.integration.flo"]).unwrap_err();
    assert!(other.contains("select no suite document of the lane UI"), "{other}");
    let tag = filtered(root.path(), "ui", &[], &["include-tag=air-flow-ui"]).unwrap_err();
    assert!(tag.contains("reads no JUnit tag"), "{tag}");
    let simple = filtered(root.path(), "ui", &[], &["include-classname=AirRenameSessionGeneratedFlowUiTest"]).unwrap_err();
    assert!(simple.contains("select no suite document"), "{simple}");
}

// The lane document names the lane, and the suite documents of that lane are selected in class order. A selector
// narrows them by the test class, with or without a package, and a `#<scenario>` part keeps that scenario only.
#[test]
fn a_selection_is_the_documents_of_the_lane_narrowed_by_the_selectors() {
    let root = documents();
    let all = selected(root.path(), "ui", &[]).unwrap();
    assert_eq!(all.lane.lane, "UI");
    assert_eq!(
        all.suites
            .iter()
            .map(|suite| suite.program.test_class_name.as_str())
            .collect::<Vec<_>>(),
        ["AirAddToAgentContextGeneratedFlowUiTest", "AirRenameSessionGeneratedFlowUiTest"]
    );
    let one = selected(
        root.path(),
        "ui",
        &["com.intellij.air.integration.ui.AirRenameSessionGeneratedFlowUiTest#scenario 1"],
    )
    .unwrap();
    assert_eq!(
        one.suites.iter().map(|suite| suite.program.suite.as_str()).collect::<Vec<_>>(),
        ["rename-session"]
    );
    assert_eq!(
        one.suites[0]
            .program
            .profiles
            .iter()
            .map(|profile| profile.name.as_str())
            .collect::<Vec<_>>(),
        ["scenario 1"]
    );
    assert_eq!(one.suites[0].raw_profiles.len(), 1);
    assert!(one.suites[0].raw_profiles[0].get().contains("\"scenario 1\""));
    let whole = selected(
        root.path(),
        "ui",
        &[
            "AirRenameSessionGeneratedFlowUiTest#scenario 1",
            "AirRenameSessionGeneratedFlowUiTest",
        ],
    )
    .unwrap();
    assert_eq!(whole.suites[0].program.profiles.len(), 2);
    let other_lane = selected(root.path(), "ui", &["AirChatReplyGeneratedFlowUiTest"]).unwrap_err();
    assert!(other_lane.contains("no suite document of the lane UI"), "{other_lane}");
    let unknown = selected(root.path(), "ui-perf", &[]).unwrap_err();
    assert!(unknown.contains("hold no ui-perf.json"), "{unknown}");
}

// A TeamCity job splits a lane across its runners. Of the selected suites in the order of the lane, each runner takes
// each suite whose position is its index modulo the count. So the runners of one job run each selected suite once, and
// one runner runs the whole lane.
#[test]
fn the_runners_of_a_split_run_each_selected_suite_once_and_one_runner_runs_the_whole_lane() {
    let root = documents();
    let share = |index: u32, count: u32| {
        select(&SelectionInputs {
            lane: "ui",
            lane_documents: root.path(),
            suite_documents: root.path(),
            selectors: &[],
            junit5_filters: &[],
            lane_classes: &[],
            split: &RunnerSplit {
                index,
                count,
                durations: None,
            },
            remote_project: false,
        })
        .unwrap()
    };

    let whole = share(0, 1);
    assert_eq!(
        whole.class_names(),
        ["AirAddToAgentContextGeneratedFlowUiTest", "AirRenameSessionGeneratedFlowUiTest"]
    );
    assert_eq!(whole.class_names(), selected(root.path(), "ui", &[]).unwrap().class_names());
    for count in 1..=3 {
        let mut runs = Vec::new();
        for index in 0..count {
            let part = share(index, count);
            assert_eq!(part.split_note.is_some(), count > 1, "runner {index} of {count}");
            runs.extend(part.class_names());
        }
        runs.sort();
        assert_eq!(runs, whole.class_names(), "the {count} runner(s) run each suite once");
    }
    assert_eq!(share(0, 2).class_names(), ["AirAddToAgentContextGeneratedFlowUiTest"]);
    assert_eq!(share(1, 2).class_names(), ["AirRenameSessionGeneratedFlowUiTest"]);
    assert_eq!(
        share(2, 3).class_names(),
        Vec::<String>::new(),
        "a runner past the suites runs none"
    );
}
