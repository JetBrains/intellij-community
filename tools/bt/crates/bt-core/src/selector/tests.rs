use super::*;
use crate::exit;

use crate::accio::ACCIO_FAILED;
use crate::areas::{Area, Areas};
use crate::fake::{
    AREA_DIR, FakeRuntime, LANES_FILE, LANES_TEXT, REPO_ROOT, air_tree, areas, document_path, fake_air_tree, jps_json, module_entry_json,
    refusal, target_json, tests_module_json,
};
use crate::lanes::Lanes;
use crate::modules::{MODULE_NOT_MIGRATED, MODULE_WITHOUT_TEST_TARGET};

mod classes;
mod directories;
mod filters;
mod kinds;
mod suite_documents;

fn classify(raw: &str) -> Selector {
    Selector::classify(raw).unwrap_or_else(|failure| panic!("{raw} refused: {failure}"))
}

fn resolve_in(fake: &FakeRuntime, raw: &str) -> Result<Resolution, Refusal> {
    let selector = Selector::classify(raw)?;
    resolve_selector(fake, &selector, &ResolutionInputs::new(fake, areas()))
}

fn resolve_tree(raw: &str) -> Result<Resolution, Refusal> {
    resolve_in(&fake_air_tree(), raw)
}

/// The arguments of the `symbol` call for one name.
fn symbol_call(name: &str) -> String {
    format!("symbol {name} --kind class --limit 200")
}
