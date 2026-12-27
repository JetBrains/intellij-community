use pretty_assertions::assert_eq;

use super::*;
use crate::GENUI_APP_SERVER_ARG;

fn count(messages: &Value) -> usize {
    messages.as_array().unwrap().len()
}

/// The names and the counts that a scenario reads. A Kotlin test compares this golden with `GenUiFixtureAppProtocol`,
/// so the two sides cannot drift.
#[test]
fn the_names_that_a_scenario_reads_are_the_golden() {
    let state = ViewState::default();
    let names = json!({
        "a2uiUri": A2UI_URI,
        "bumpLabel": BUMP_LABEL,
        "bumpPatchMessages": count(&bump_patch(&state, 0)),
        "deathLine": DEATH_LINE,
        "dieLabel": DIE_LABEL,
        "documentMessages": count(&document(&state)),
        "freshStatus": FRESH_STATUS,
        "pageGreeting": PAGE_GREETING,
        "pageUri": PAGE_URI,
        "pongPrefix": PONG_PREFIX,
        "refreshPatchMessages": count(&refresh_patch()),
        "rowIds": ROW_IDS,
        "serverArgument": GENUI_APP_SERVER_ARG,
        "slowButtonMs": SLOW_BUTTON_MS,
        "slowLabel": SLOW_LABEL,
    });
    let text = format!("{}\n", serde_json::to_string_pretty(&names).unwrap());
    expect_test::expect_file![avl_testkit::testdata_path!("genui-server.json")].assert_eq(&text);
}

#[test]
fn the_death_line_has_the_prefix_of_each_line() {
    assert_eq!(
        DEATH_LINE.strip_prefix(STDERR_PREFIX),
        Some(" the process ends in this call, as die asked")
    );
}

#[test]
fn a_call_has_a_base_only_when_the_surface_or_the_tail_stands_for_a_revision_that_did_not_fail() {
    let has_base = |session: Value| CallMeta(&json!({ "session": session })).has_base();
    assert!(has_base(json!({ "revision": 1, "status": "RENDERED", "surface": {} })));
    assert!(has_base(json!({ "revision": 1, "tail": [{}] })));
    assert!(!has_base(json!({ "revision": 1, "surface": null, "tail": [] })));
    assert!(!has_base(json!({ "revision": 0, "surface": {} })));
    assert!(!has_base(json!({ "revision": 1, "status": "FAILED", "surface": {} })));
    assert!(!CallMeta(&Value::Null).has_base());
}
