//! The fixtures of the suite catalog that the tests of this crate and of the crates that link it share: suite
//! documents in the shape the flow catalog generator writes, over the fixture copy of the Air lane table.

use std::collections::BTreeMap;

use crate::catalog_table::CatalogTable;
use crate::suites::Affected;

/// The `lane/class` of each affected suite, joined by commas.
pub fn classes_of(affected: &Affected) -> String {
    affected
        .suites
        .iter()
        .map(|suite| format!("{}/{}", suite.lane, suite.class))
        .collect::<Vec<_>>()
        .join(",")
}

// --- the suite catalog -----------------------------------------------------------------------------------------

/// A suite document in the shape `generateFlowCatalog.ts` writes, cut down to the fields the join reads: the
/// suite's identity, the flow of its one profile and step, and what its routes reach.
#[derive(Clone, Debug, Default)]
pub struct SuiteFixture {
    pub suite: &'static str,
    pub lane: &'static str,
    pub class_name: &'static str,
    pub flow: &'static str,
    pub modules: Vec<&'static str>,
    pub implementation_flows: Vec<&'static str>,
}

fn json_strings(values: &[&str]) -> String {
    values.iter().map(|value| format!("\"{value}\"")).collect::<Vec<_>>().join(", ")
}

impl SuiteFixture {
    /// The document. An empty `implementationFlows` is absent rather than `[]`, which is also how the controller
    /// meets a document an older generator wrote.
    pub fn text(&self) -> String {
        let mut reach = format!(r#"  "modules": [{}],"#, json_strings(&self.modules));
        if !self.implementation_flows.is_empty() {
            reach.push_str(&format!(
                "\n  \"implementationFlows\": [{}],",
                json_strings(&self.implementation_flows)
            ));
        }
        format!(
            r#"{{
  "suite": "{suite}",
  "lane": "{lane}",
  "testClassName": "{class}",
{reach}
  "profiles": [
    {{ "name": "{suite}-first", "flow": "{flow}",
      "steps": [ {{ "flow": "{flow}", "step": "one" }} ] }}
  ]
}}"#,
            suite = self.suite,
            lane = self.lane,
            class = self.class_name,
            flow = self.flow,
        )
    }
}

/// One document for a suite the base catalog does not state, so it reaches nothing.
pub fn suite_document_text(suite: &'static str, lane: &'static str, class_name: &'static str, flow: &'static str) -> String {
    SuiteFixture {
        suite,
        lane,
        class_name,
        flow,
        ..SuiteFixture::default()
    }
    .text()
}

/// The three suites of the base catalog, keyed by suite id so a test can restate what one reaches.
pub fn base_suite_fixtures() -> BTreeMap<&'static str, SuiteFixture> {
    [
        SuiteFixture {
            suite: "manage-launch-preset-quick-start",
            lane: "UI",
            class_name: "AirManageLaunchPresetQuickStartGeneratedFlowUiTest",
            flow: "flow-manage-launch-preset",
            modules: vec!["intellij.air.session"],
            implementation_flows: vec![],
        },
        SuiteFixture {
            suite: "manage-launch-preset",
            lane: "GUI_CHAT",
            class_name: "AirManageLaunchPresetGeneratedFlowUiTest",
            flow: "flow-manage-launch-preset",
            modules: vec!["intellij.air.session"],
            implementation_flows: vec![],
        },
        SuiteFixture {
            suite: "new-session-terminal",
            lane: "UI_REAL",
            class_name: "AirNewSessionTerminalGeneratedFlowUiTest",
            flow: "flow-new-session-terminal",
            modules: vec!["intellij.air.terminal"],
            implementation_flows: vec![],
        },
    ]
    .into_iter()
    .map(|fixture| (fixture.suite, fixture))
    .collect()
}

/// The fixture Air area, over the fixture copy of the Air lane table.
pub fn area() -> &'static bt_core::areas::Area {
    crate::bridge::install_fixture();
    crate::bridge::air_area()
}

/// The fixture suite catalog table, installed with the fixture areas.
pub fn catalog_table() -> &'static CatalogTable {
    crate::bridge::install_fixture();
    crate::bridge::air_catalog()
}

/// The path of a suite's document in the tree.
pub fn document_path(suite: &str) -> String {
    format!("{}/{suite}.json", catalog_table().flow_profile_dir())
}

/// Restates what one suite of the base catalog reaches. The generator writes both facts on the suite document, so
/// a test states them there too.
pub fn reaching(tree: &mut BTreeMap<String, String>, suite: &str, modules: &[&'static str], implementation_flows: &[&'static str]) {
    let mut fixture = base_suite_fixtures()
        .remove(suite)
        .unwrap_or_else(|| panic!("no base fixture for suite {suite}"));
    fixture.modules = modules.to_vec();
    fixture.implementation_flows = implementation_flows.to_vec();
    tree.insert(document_path(suite), fixture.text());
}

pub fn kdoc(tags: &[&str]) -> String {
    let mut lines = vec!["package air".to_owned(), String::new(), "/**".to_owned()];
    lines.extend(tags.iter().map(|tag| format!(" * {tag}")));
    lines.push(" */".to_owned());
    lines.push("class Subject".to_owned());
    lines.join("\n") + "\n"
}

/// The join under test has two halves that fail differently, so the fixture states both: a suite reached by its own
/// `[suite: …]` attribute, and a suite reached only because it walks a flow another file declares.
pub fn flow_catalog_tree() -> BTreeMap<String, String> {
    let mut tree = BTreeMap::new();
    // The declaring file of the launch-preset story: one profile naming its suite, and a second flow with no
    // scenario of its own.
    tree.insert(
        "plugins/air/frontend/src/Surfaces.kt".to_owned(),
        kdoc(&[
            "@flow flow-manage-launch-preset",
            "@flowStep manage-preset-start-last-used-session ext:user -> module:x : click",
            "@flow flow-new-session-launch New-session launch pipeline [kind: implementation]",
            "@flowTest manage-preset-quick-start [suite: manage-launch-preset-quick-start] [fixture: quick-start]",
        ]),
    );
    // A file that only walks the flow: no profile, no suite attribute.
    tree.insert(
        "plugins/air/frontend/src/Rows.kt".to_owned(),
        kdoc(&["@flow flow-manage-launch-preset"]),
    );
    // Production code the flow model does not name at all. This tree declares no `.iml`, so nothing above it says
    // which module it belongs to either.
    tree.insert(
        "plugins/air/frontend/src/Plain.kt".to_owned(),
        "package air\n\nclass Plain\n".to_owned(),
    );
    // The reach travels on each suite document. It deliberately reaches neither `Plain.kt` nor its directory.
    for (suite, fixture) in base_suite_fixtures() {
        tree.insert(document_path(suite), fixture.text());
    }
    tree
}
