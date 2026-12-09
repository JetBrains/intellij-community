//! The suites of a variant of the lane, which run on the IDE of their variant after the suites of the IDE of the lane.

use avl_wire::program::lane::LaneVariant;
use pretty_assertions::assert_eq;

use super::bare::startup_class_loading;
use super::*;

/// The lane document of the tests with the variant `UPGRADED`.
fn upgraded_lane() -> LaneDocument {
    let mut document = lane_document();
    document.variants.push(LaneVariant {
        name: "UPGRADED".to_owned(),
        properties: BTreeMap::from([("intellij.platform.product.mode".to_owned(), "monolith".to_owned())]),
    });
    document
}

/// A story suite of the variant `variant` with one scenario for each of `names`, whose one instruction is the action
/// `rename-session-select`. Its test class is `class`.
fn variant_story(variant: &str, class: &str, names: &[&str]) -> Suite {
    let vocabulary = json!({"runnerAnswers": [], "actions": {"rename-session-select": ide(&[], &[], &[])}, "assertions": {}});
    let instructions = json!([{"action": "rename-session-select"}]);
    let profiles: Vec<Value> = names.iter().map(|name| scenario(name, &instructions)).collect();
    let mut document = story_document(&vocabulary, &Value::Array(profiles));
    document["suite"] = json!(format!("suite-{class}"));
    document["testClassName"] = json!(class);
    document["labels"][0]["value"] = json!(format!("com.intellij.air.integration.flow.generated.ui.{class}"));
    document["variant"] = json!(variant);
    suite_of(&document)
}

fn finished(name: &str, status: &str) -> (String, String) {
    (name.to_owned(), status.to_owned())
}

/// The pid of the IDE that got each `rename-session-select`, in order.
fn select_pids(fake: &Fake) -> Vec<u32> {
    fake.requests()
        .into_iter()
        .filter(|(_, kind)| kind == "action/rename-session-select")
        .map(|(pid, _)| pid)
        .collect()
}

// The run order: the suites of the IDE of the lane and their reruns, then the suites of the variant and their reruns on
// the IDE of the variant, then the bare suites. The runner switches to the variant once, whatever the order of the
// selection, and it ends the variant before the bare IDE launches.
#[test]
fn the_suites_of_a_variant_run_after_the_lane_suites_and_their_reruns_and_before_the_bare_suites() {
    let fake = Fake::new(Script::default());
    let rerun = rerun::from_environment(&|_| Some("first:lane;first:upgraded".to_owned())).unwrap();
    let ran = run_set(
        &fake,
        &[
            startup_class_loading(),
            variant_story("UPGRADED", "AirWorkflowGeneratedFlowUiTest", &["upgraded"]),
            select_story(&["lane"]),
            variant_story("UPGRADED", "AirSkillsGeneratedFlowUiTest", &["upgraded-second"]),
        ],
        &Setup {
            document: upgraded_lane(),
            rerun: Some(rerun),
            ..Setup::default()
        },
    );
    assert_eq!(
        ran.finished_statuses(),
        [
            finished("lane", "FAILED"),
            finished("lane", "SUCCESSFUL"),
            finished("upgraded", "FAILED"),
            finished("upgraded-second", "SUCCESSFUL"),
            finished("upgraded", "SUCCESSFUL"),
            finished("Air loads no more classes than its budget while a project opens", "SUCCESSFUL"),
        ]
    );
    assert_eq!(ran.counts.failed, 0);
    assert_eq!(*fake.variants.lock().unwrap(), ["launch UPGRADED", "end"]);
    assert_eq!(*fake.bare.lock().unwrap(), ["launch", "end"]);
    // The lane IDE is pid 1 and its recycle pid 2. The variant IDE is pid 3 and its recycle pid 4.
    assert_eq!(select_pids(&fake), [1, 2, 3, 3, 4]);
    assert_eq!(*fake.relaunches.lock().unwrap(), [Relaunch::Recycle, Relaunch::Recycle]);
    assert_eq!(
        ran.rerun_notes(),
        [
            "lane-run reruns 1 failed scenario(s) once on a recycled IDE: 'lane'",
            "lane-run rerun: 1 of 1 failed scenario(s) passed",
            "lane-run reruns 1 failed scenario(s) once on a recycled IDE: 'upgraded'",
            "lane-run rerun: 1 of 1 failed scenario(s) passed",
        ]
    );
}

// A suite of a variant that its lane document does not declare is a failed container, and the runner does not switch
// the IDE for it. The suites of the IDE of the lane run as before.
#[test]
fn a_suite_of_a_variant_that_the_lane_does_not_declare_is_a_failed_container() {
    let fake = Fake::new(Script::default());
    let ran = run(
        &fake,
        &[
            variant_story("UPGRADED", "AirWorkflowGeneratedFlowUiTest", &["upgraded"]),
            select_story(&["lane"]),
        ],
        None,
    );
    assert_eq!(ran.finished_statuses(), [finished("lane", "SUCCESSFUL")]);
    assert_eq!(*fake.variants.lock().unwrap(), Vec::<String>::new());
    let failed = ran.events("containerFailed");
    assert_eq!(failed.len(), 1, "{failed:?}");
    assert_eq!(failed[0]["type"], kind::DOCUMENT);
    assert_eq!(
        failed[0]["message"],
        "the suite document 'suite-AirWorkflowGeneratedFlowUiTest' does not fit its lane: the suite runs on the variant \
         'UPGRADED' of the lane IDE, and the lane document of UI declares the variants []"
    );
}

// An IDE of a variant that does not get ready fails each suite of the variant as a container, and the run ends the
// variant, so the next run launches the IDE of the lane again.
#[test]
fn a_variant_ide_that_does_not_get_ready_fails_each_suite_of_the_variant() {
    let fake = Fake::new(Script::default());
    fake.variant_launch_fails.store(true, Ordering::SeqCst);
    let ran = run_set(
        &fake,
        &[
            variant_story("UPGRADED", "AirWorkflowGeneratedFlowUiTest", &["upgraded"]),
            variant_story("UPGRADED", "AirSkillsGeneratedFlowUiTest", &["upgraded-second"]),
        ],
        &Setup {
            document: upgraded_lane(),
            ..Setup::default()
        },
    );
    assert_eq!(ran.finished_statuses(), Vec::<(String, String)>::new());
    assert_eq!(*fake.variants.lock().unwrap(), ["launch UPGRADED", "end"]);
    let failed = ran.events("containerFailed");
    assert_eq!(failed.len(), 2, "{failed:?}");
    assert_eq!(failed[0]["type"], kind::LAUNCH);
    assert_eq!(
        failed[0]["message"],
        "the IDE of the variant 'UPGRADED' of the suite 'suite-AirWorkflowGeneratedFlowUiTest' did not get ready: \
         lane_ide_not_ready: the IDE of 'air-ui-lane-upgraded' did not get ready"
    );
}

// The run order, which the plan names too: the suites of the IDE of the lane, then the suites of each variant with the
// variants in name order, then the bare suites. Each group keeps the order of the selection.
#[test]
fn the_run_order_is_the_lane_then_each_variant_by_name_then_the_bare_suites() {
    let suites = [
        startup_class_loading(),
        variant_story("UPGRADED", "AirWorkflowGeneratedFlowUiTest", &["upgraded"]),
        select_story(&["lane"]),
        variant_story("BASIC", "AirBasicGeneratedFlowUiTest", &["basic"]),
        variant_story("UPGRADED", "AirSkillsGeneratedFlowUiTest", &["upgraded-second"]),
    ];
    let order = RunOrder::of(&suites);
    let classes: Vec<&str> = order
        .suites()
        .into_iter()
        .map(|suite| suite.program.test_class_name.as_str())
        .collect();
    assert_eq!(
        classes,
        [
            "AirRenameSessionGeneratedFlowUiTest",
            "AirBasicGeneratedFlowUiTest",
            "AirWorkflowGeneratedFlowUiTest",
            "AirSkillsGeneratedFlowUiTest",
            "AirStartupClassLoadingBudgetUiTest",
        ]
    );
    assert_eq!(order.variants.keys().copied().collect::<Vec<_>>(), ["BASIC", "UPGRADED"]);
}
