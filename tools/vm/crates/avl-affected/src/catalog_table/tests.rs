use pretty_assertions::assert_eq;

use bt_core::fake::FakeRuntime;

use super::*;
use crate::bridge::{air_catalog, install_fixture};
use crate::fixture::area;

fn fixture() -> &'static CatalogTable {
    install_fixture();
    air_catalog()
}

/// The smallest table: the three directories and nothing else.
const DIRS: &str = r#""flowProfileDir": "p", "flowTextDir": "t", "specDir": "s""#;

/// A harness directory holds itself and every path under it, but not a sibling that shares its name as a prefix. The
/// longer of two directories answers, and a table without the key has no harness directory.
#[test]
fn a_lane_wide_path_holds_its_directory_and_the_longer_directory_answers() {
    let table = CatalogTable::parse(&format!(
        r#"{{ {DIRS}, "laneWidePaths": {{ "tools/vm": [], "tools/vm/crates/leaf": ["ui"] }} }}"#
    ))
    .expect("the table parses");
    let lanes_of = |path: &str| {
        table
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
    let bare = CatalogTable::parse(&format!("{{ {DIRS} }}")).expect("the table parses");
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
        CatalogTable::parse(&format!(
            r#"{{
              {DIRS},
              "laneWideModules": {{ {modules} }},
              "declarationReach": {{
                "bridge": {{ "sources": ["bridge/tests"], "descriptors": ["bridge/plugin.xml"], "requestType": "Request" }}
              }}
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

/// A refusal names the table, and an unknown key is malformed.
#[test]
fn a_malformed_table_is_refused_by_its_path() {
    let fake = FakeRuntime::new([(AIR_CATALOG_FILE, r#"{ "flowProfileDir": "p", "laneWidePaths": [] }"#)]);
    let refused = CatalogTable::load(&fake, area()).expect_err("a list is no map of paths");
    assert!(
        refused
            .message
            .starts_with("the suite catalog table plugins/air/tests/integration/suite-catalog.json is malformed: "),
        "{}",
        refused.message
    );
    let unknown = CatalogTable::parse(&format!(r#"{{ {DIRS}, "flowProfileDirs": "p" }}"#)).expect_err("an unknown key");
    assert!(unknown.contains("flowProfileDirs"), "{unknown}");
}

/// The fixture table joins the sources of the bridge by declaration, as the Air table does.
#[test]
fn the_fixture_joins_the_bridge_sources_by_declaration() {
    let reach = fixture()
        .declaration_reach("intellij.air.integrationTests.bridge")
        .expect("the bridge is joined by declaration");
    assert_eq!(reach.request_type, "AirUiTestRequest");
    assert_eq!(
        reach.vocabulary.as_deref(),
        Some("plugins/air/tests/integration/bridge/resources/flow-vocabulary.json")
    );
}

/// The fixture names the directories that the generators write, and the suite lane of each UI lane with documents.
#[test]
fn the_fixture_names_the_catalog_and_the_suite_lanes() {
    let table = fixture();
    assert_eq!(
        (table.flow_profile_dir(), table.flow_text_dir(), table.spec_dir()),
        (
            "plugins/air/tests/integration/flow-profiles/resources/flow-profiles",
            "plugins/air/docs/flows",
            "plugins/air/openspec/specs"
        )
    );
    assert_eq!(table.catalog_lane_names(), ["GUI_CHAT", "UI", "UI_LIGHT", "UI_REAL"]);
    // The suites of ui-live and ui-perf have documents, so their lanes name the document lane; jcp has none.
    for (suite_lane, lane) in [
        ("UI_LIVE", Some("ui-live")),
        ("UI_PERF", Some("ui-perf")),
        ("JCP", None),
        ("UI", Some("ui")),
    ] {
        assert_eq!(table.lane_of_suite(suite_lane), lane, "{suite_lane}");
    }
    assert!(table.is_document_lane("UI_PERF"));
    assert!(!table.is_document_lane("UI"));
    assert_eq!(
        (table.catalog_lane("ui-real"), table.catalog_lane("ui-live")),
        (Some("UI_REAL"), None)
    );
}

/// A lane is reached through its catalog lane or explicit-only with a document lane, never both. A row states one
/// suite lane, no two rows name one suite lane, and a row names a lane of `bt` that launches an IDE.
#[test]
fn the_parser_refuses_a_suite_lane_that_contradicts_its_lane() {
    let refused = |rows: &str| CatalogTable::parse(&format!(r#"{{ {DIRS}, "lanes": [{rows}] }}"#)).expect_err("refused");
    assert_eq!(
        refused(r#"{ "lane": "ui-perf", "catalogLane": "UI_PERF", "documentLane": "UI_PERF" }"#),
        "the lane ui-perf states catalogLane and documentLane; a lane is reached or explicit-only, never both"
    );
    assert_eq!(refused(r#"{ "lane": "jcp" }"#), "the lane jcp states no suite lane");
    assert_eq!(
        refused(r#"{ "lane": "ui", "catalogLane": "UI_PERF" }, { "lane": "ui-perf", "documentLane": "UI_PERF" }"#),
        "two lanes name the suite lane UI_PERF"
    );
    let checked = |row: &str| {
        CatalogTable::parse(&format!(r#"{{ {DIRS}, "lanes": [{row}] }}"#))
            .expect("the table parses")
            .check_lanes(area().lanes())
    };
    assert_eq!(
        checked(r#"{ "lane": "fast", "documentLane": "UI_OTHER" }"#),
        Err("the lane fast states a suite lane and launches no IDE".to_owned())
    );
    assert_eq!(
        checked(r#"{ "lane": "nope", "catalogLane": "UI_OTHER" }"#),
        Err("the lane nope is no lane of the lane table".to_owned())
    );
    assert_eq!(checked(r#"{ "lane": "ui", "catalogLane": "UI" }"#), Ok(()));
}
