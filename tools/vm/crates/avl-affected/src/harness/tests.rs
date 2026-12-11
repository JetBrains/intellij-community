use pretty_assertions::assert_eq;

use bt_core::fake::area;

use super::*;

fn fixture() -> Harness {
    Harness::of(area()).expect("the fixture lane table holds valid keys of the join")
}

/// A harness directory holds itself and every path under it, but not a sibling that shares its name as a prefix. The
/// longer of two directories answers, and a table without the key has no harness directory.
#[test]
fn a_lane_wide_path_holds_its_directory_and_the_longer_directory_answers() {
    let harness = Harness::parse(
        r#"{
          "laneWidePaths": { "tools/vm": [], "tools/vm/crates/leaf": ["ui"] },
          "lanes": [ { "name": "ui", "target": "//ui:ui_test", "extra": [] } ]
        }"#,
    )
    .expect("the table parses");
    let lanes_of = |path: &str| {
        harness
            .lane_wide_path_lanes(path)
            .map(|(directory, lanes)| (directory, lanes.to_vec()))
    };
    assert_eq!(lanes_of("tools/vm"), Some(("tools/vm", vec![])));
    assert_eq!(lanes_of("tools/vm/crates/vm/src/lib.rs"), Some(("tools/vm", vec![])));
    assert_eq!(
        lanes_of("tools/vm/crates/leaf/src/lib.rs"),
        Some(("tools/vm/crates/leaf", vec!["ui".to_owned()]))
    );
    assert_eq!(lanes_of("tools/vm2/src/lib.rs"), None);
    assert_eq!(lanes_of("tools/bt/README.md"), None);
    let bare = Harness::parse(r#"{ "lanes": [ { "name": "ui", "target": "//ui:ui_test", "extra": [] } ] }"#).expect("the table parses");
    assert_eq!(bare.lane_wide_path_lanes("tools/vm/src/lib.rs"), None);
    assert_eq!(bare.lane_wide_paths().count(), 0);
}

/// The fixture table names the controller workspace as the harness of every lane, as the Air table does.
#[test]
fn the_fixture_names_the_controller_workspace_as_a_lane_wide_path() {
    assert_eq!(
        fixture().lane_wide_path_lanes("community/tools/vm/crates/avl-affected/src/affected.rs"),
        Some(("community/tools/vm", &[] as &[String]))
    );
}

/// A harness module that the join reads by declaration must be a harness module: the reach narrows a lane-wide answer
/// and adds no harness of its own.
#[test]
fn a_declaration_reach_narrows_a_lane_wide_module() {
    let table = |modules: &str| {
        Harness::parse(&format!(
            r#"{{
              "laneWideModules": {{ {modules} }},
              "declarationReach": {{
                "bridge": {{ "sources": ["bridge/tests"], "descriptors": ["bridge/plugin.xml"], "requestType": "Request" }}
              }},
              "lanes": [ {{ "name": "ui", "target": "//ui:ui_test", "extra": [] }} ]
            }}"#
        ))
    };
    let parsed = table(r#""bridge": []"#).expect("the table parses");
    let reach = parsed.declaration_reach("bridge").expect("the module is joined by declaration");
    assert_eq!(
        (reach.sources.clone(), reach.request_type.as_str(), reach.vocabulary.clone()),
        (vec!["bridge/tests".to_owned()], "Request", None)
    );
    assert_eq!(parsed.declaration_reach("other"), None);
    assert_eq!(
        table("").unwrap_err(),
        "declarationReach names bridge, which laneWideModules does not name: the reach narrows a harness module"
    );
}

/// A refusal names the lane table of the area.
#[test]
fn malformed_keys_of_the_join_refuse_with_the_lane_table() {
    let lanes = bt_core::lanes::Lanes::parse(r#"{ "laneWidePaths": [], "lanes": [] }"#).expect("bt reads none of the keys");
    let area = Area::new("plugins/air", "plugins/air/lanes.json", lanes);
    let refused = Harness::of(&area).expect_err("a list is no map of paths");
    assert!(
        refused.message.starts_with("the lane table plugins/air/lanes.json is malformed: "),
        "{}",
        refused.message
    );
}

/// The fixture table joins the sources of the bridge by declaration, as the Air table does.
#[test]
fn the_fixture_joins_the_bridge_sources_by_declaration() {
    let harness = fixture();
    let reach = harness
        .declaration_reach("intellij.air.integrationTests.bridge")
        .expect("the bridge is joined by declaration");
    assert_eq!(reach.request_type, "AirUiTestRequest");
    assert_eq!(
        reach.vocabulary.as_deref(),
        Some("plugins/air/tests/integration/bridge/resources/flow-vocabulary.json")
    );
}
