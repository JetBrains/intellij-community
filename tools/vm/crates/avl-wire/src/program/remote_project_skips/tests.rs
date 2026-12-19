use pretty_assertions::assert_eq;

use super::*;

fn line(test_class: &str, scenario: &str, reason: &str) -> RemoteProjectSkip {
    RemoteProjectSkip {
        test_class: test_class.to_owned(),
        scenario: scenario.to_owned(),
        reason: reason.to_owned(),
    }
}

// A person writes the file, so it has a comment that says how to work with it. A comment line and a blank line are no
// lines of the list, and the list keeps the order of the file.
#[test]
fn the_list_holds_each_line_in_file_order_without_the_comment_and_the_blank_lines() {
    let text = "# How to work with the list.\n\
                #\n\
                AirSessionHostUiTest#entered-worktree\tIJAI-9011: no session in air-mux.  \n\
                \n\
                AirJavaToKotlinGeneratedFlowUiTest#j2k-project-view\tIJAI-8693: fails without a remote project too.\r\n";
    assert_eq!(
        RemoteProjectSkips::parse(text).unwrap().lines(),
        [
            line("AirSessionHostUiTest", "entered-worktree", "IJAI-9011: no session in air-mux."),
            line(
                "AirJavaToKotlinGeneratedFlowUiTest",
                "j2k-project-view",
                "IJAI-8693: fails without a remote project too."
            ),
        ]
    );
    assert_eq!(RemoteProjectSkips::parse("").unwrap(), RemoteProjectSkips::default());
}

// A line names a scenario as a selector does: by the simple name of the test class, and by the key or the name of the
// scenario. A scenario of another class with the same key is not named.
#[test]
fn a_line_names_a_scenario_of_its_test_class_by_its_key_or_by_its_name() {
    let skips = RemoteProjectSkips::parse(
        "AirSessionHostUiTest#entered-worktree\tby key\n\
         AirRenameSessionGeneratedFlowUiTest#rename from tree\tby name\n",
    )
    .unwrap();
    assert_eq!(
        skips.reason(
            "AirSessionHostUiTest",
            "a session that moves into a worktree",
            Some("entered-worktree")
        ),
        Some("by key")
    );
    assert_eq!(
        skips.reason("AirRenameSessionGeneratedFlowUiTest", "rename from tree", None),
        Some("by name")
    );
    assert_eq!(
        skips.reason("AirGenUiHostUiTest", "another scenario", Some("entered-worktree")),
        None
    );
    assert_eq!(skips.reason("AirSessionHostUiTest", "entered", Some("worktree")), None);
}

// A line that skips nothing or that gives no reason is a mistake of its writer. The refusal names the number of the
// line in the file, so the comment lines count.
#[test]
fn a_line_with_no_scenario_with_no_reason_or_with_a_scenario_of_an_earlier_line_is_refused_by_its_number() {
    let refused = |text: &str| RemoteProjectSkips::parse(text).unwrap_err();
    assert_eq!(
        refused("# comment\nAirSessionHostUiTest#entered-worktree IJAI-9011\n"),
        "line 2 has no tab between the scenario and its reason"
    );
    assert_eq!(
        refused("AirSessionHostUiTest\tIJAI-9011\n"),
        "line 1 names no <test class>#<scenario>: \"AirSessionHostUiTest\""
    );
    assert_eq!(
        refused("AirSessionHostUiTest#\tIJAI-9011\n"),
        "line 1 names no <test class>#<scenario>: \"AirSessionHostUiTest#\""
    );
    assert_eq!(refused("AirSessionHostUiTest#entered-worktree\t \n"), "line 1 gives no reason");
    assert_eq!(
        refused("AirSessionHostUiTest#entered-worktree\tIJAI-9011\n\nAirSessionHostUiTest#entered-worktree\tIJAI-9012\n"),
        "line 3 names AirSessionHostUiTest#entered-worktree again"
    );
}
