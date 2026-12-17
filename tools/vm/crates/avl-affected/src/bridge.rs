//! Where BT's crates meet the controller: the Air area, and a refusal of the shared `refusal` crate as the
//! controller's.
//!
//! BT builds in the community module, with its own builds of `serde` and `serde_json`, so a value of one side is no
//! value of the other. The refusal details cross as JSON text for that reason.
//!
//! The Air area comes from `bt.json` of the checkout at run time, as `bt` reads it, and the suite catalog table from
//! [`crate::AIR_CATALOG_FILE`]. Each program calls [`install`] once, before it resolves a selector or prints the lanes. A
//! test calls [`install_fixture`], which installs the copies of the Air lane table and of the suite catalog table in
//! `testdata`.

use std::path::Path;
use std::sync::OnceLock;

use avl_base::{Exit, Refusal};
use bt_core::OsRuntime;
use bt_core::areas::{AREAS_FILE, Area, Areas};
use bt_core::lanes::Lanes;

use crate::catalog_table::CatalogTable;

/// The directory of the Air area.
pub const AIR_DIR: &str = "plugins/air";

/// The Air lane table, relative to the repository root.
pub const AIR_LANES_FILE: &str = "plugins/air/tests/integration/lanes.json";

/// The Air area alone and the suite catalog table, set once by [`install`] or [`install_air`].
static AIR: OnceLock<(&'static Areas, &'static CatalogTable)> = OnceLock::new();

/// The fixture copy of [`AIR_LANES_FILE`]. A contract test of the ultimate root keeps it equal to the real table.
pub const LANES_FIXTURE_TEXT: &str = include_str!("../testdata/lanes.json");

/// The fixture copy of [`crate::AIR_CATALOG_FILE`]. A contract test of the ultimate root keeps it equal to the real table.
pub const CATALOG_FIXTURE_TEXT: &str = include_str!("../testdata/suite-catalog.json");

/// Reads `bt.json` of the checkout at `root`, and installs the Air area that it names. When the areas are installed
/// already, it reads nothing.
///
/// `bt.json` and every lane table that it names must be valid, as `bt` requires, and the suite catalog table must be
/// valid too. The installed areas hold the Air area alone, because the controller resolves only in the Air area.
///
/// # Errors
///
/// A BT refusal when `bt.json`, a lane table that it names or the suite catalog table cannot be read or is malformed,
/// and `air_area_missing` when `bt.json` names no Air area.
pub fn install(root: &Path) -> Result<(), Refusal> {
    if AIR.get().is_some() {
        return Ok(());
    }
    let runtime = OsRuntime::resolver(root, |_| {});
    let areas = Areas::load(&runtime).map_err(refusal)?;
    let lanes_file = air_area_of(&areas)?.lanes_file().to_owned();
    let lanes = Lanes::load(&runtime, &lanes_file).map_err(refusal)?;
    let area = Area::new(AIR_DIR, lanes_file, lanes);
    let catalog = CatalogTable::load(&runtime, &area).map_err(refusal)?;
    install_air(Box::leak(Box::new(Areas::new(vec![area]))), Box::leak(Box::new(catalog)))
}

/// Installs `areas`, which hold the Air area, and the suite catalog table. The first call wins, and a later call keeps
/// the values of the first.
///
/// # Errors
///
/// `air_area_missing` when `areas` has no area with the directory [`AIR_DIR`].
pub fn install_air(areas: &'static Areas, catalog: &'static CatalogTable) -> Result<(), Refusal> {
    air_area_of(areas)?;
    AIR.get_or_init(|| (areas, catalog));
    Ok(())
}

/// The area with the directory [`AIR_DIR`], or the refusal `air_area_missing`.
fn air_area_of(areas: &Areas) -> Result<&Area, Refusal> {
    areas.iter().find(|area| area.dir() == AIR_DIR).ok_or_else(|| {
        Refusal::new(
            "air_area_missing",
            Exit::DATA_ERR,
            format!("`<root>/{AREAS_FILE}` names no area `{AIR_DIR}`; the controller runs in an ultimate checkout"),
        )
    })
}

/// Installs the Air area over [`LANES_FIXTURE_TEXT`] and the suite catalog table [`CATALOG_FIXTURE_TEXT`]. For tests
/// only, and a second call changes nothing.
///
/// # Panics
///
/// When a fixture table is malformed, which a unit test rules out.
pub fn install_fixture() {
    if AIR.get().is_some() {
        return;
    }
    let lanes = Lanes::parse(LANES_FIXTURE_TEXT).expect("the fixture lane table parses");
    let areas = Areas::new(vec![Area::new(AIR_DIR, AIR_LANES_FILE, lanes)]);
    let catalog = CatalogTable::parse(CATALOG_FIXTURE_TEXT).expect("the fixture catalog table parses");
    install_air(Box::leak(Box::new(areas)), Box::leak(Box::new(catalog))).expect("the fixture areas hold the Air area");
}

/// The files that `bt.json`, the Air lane table and the suite catalog table add to a checkout, as their fixture copies.
/// For a test that reads them from a checkout on disk.
pub fn fixture_files() -> [(&'static str, String); 3] {
    [
        (
            AREAS_FILE,
            format!(r#"{{ "areas": [ {{ "dir": "{AIR_DIR}", "lanes": "{AIR_LANES_FILE}" }} ] }}"#),
        ),
        (AIR_LANES_FILE, LANES_FIXTURE_TEXT.to_owned()),
        (crate::AIR_CATALOG_FILE, CATALOG_FIXTURE_TEXT.to_owned()),
    ]
}

/// The areas of the checkout, for the selector resolution of the controller and the trace planner.
///
/// # Panics
///
/// When no program installed the areas: call [`install`] first.
pub fn air_areas() -> &'static Areas {
    AIR.get().expect("call `avl_affected::bridge::install` first").0
}

/// The Air area.
///
/// # Panics
///
/// When no program installed the areas: call [`install`] first.
pub fn air_area() -> &'static Area {
    air_area_of(air_areas()).expect("`install_air` checks the Air area")
}

/// The suite catalog table.
///
/// # Panics
///
/// When no program installed it: call [`install`] first.
pub fn air_catalog() -> &'static CatalogTable {
    AIR.get().expect("call `avl_affected::bridge::install` first").1
}

/// A BT exit code as the controller's [`Exit`] of the same meaning.
///
/// The two tools number their outcomes differently, so the map goes by the name and never by the number: BT's 6 is
/// an infrastructure failure, and the controller's 6 is a red lane. A BT infrastructure refusal of the crates that the
/// controller links is a repository document that BT cannot read: the lane table, a suite document, a `BUILD.bazel`
/// with two unfiltered tests. That is the controller's [`Exit::DATA_ERR`]. Zero tests is a red lane for the
/// controller, as its own `no_tests_discovered` is. A number that BT does not name is a plain failure.
pub const fn exit(code: u8) -> Exit {
    match code {
        bt_core::exit::GREEN => Exit::OK,
        bt_core::exit::USAGE => Exit::USAGE,
        bt_core::exit::TEST_FAILED | bt_core::exit::NO_TESTS => Exit::TESTS_FAILED,
        bt_core::exit::BUILD_FAILED => Exit::BUILD_FAILED,
        bt_core::exit::INFRA => Exit::DATA_ERR,
        _ => Exit::FAILURE,
    }
}

/// A refusal of BT's crates as the controller's, with the code, the message and the details kept, and the exit
/// mapped by [`exit`].
///
/// A function and not a `From`: both types are foreign to this crate, so Rust's orphan rule forbids the impl here.
pub fn refusal(refused: refusal::Refusal) -> Refusal {
    let details = refused.details_json_text().map(str::to_owned);
    let converted = Refusal::new(refused.code, exit(refused.exit), refused.message);
    match details {
        Some(text) => converted.with_details_json_text(text),
        None => converted,
    }
}

#[cfg(test)]
mod tests;
