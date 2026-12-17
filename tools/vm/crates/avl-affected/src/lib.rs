//! The Air suite catalog and its join: the committed suite documents ([`catalog`]), the suites a flow or a suite id
//! names ([`suites`]), and which suites a changed path reaches, through the flow tags, the specs, the lane harness and
//! the JPS modules ([`affected`]). BT's own crates, in `community/tools/bt`, know no Air path and no suite, so all of
//! this lives here, and so does [`bridge`], where the controller meets BT. [`lanes`] holds the UI lanes a VM worker
//! runs, which the controller and the trace planner both read.

pub mod affected;
pub mod bridge;
pub mod catalog;
pub mod catalog_table;
pub mod checkout;
mod declarations;
pub mod fixture;
pub mod lanes;
mod specs;
pub mod suites;

/// A `&'static Regex` compiled once, on first use.
///
/// This crate's own and not `bt_core::regex!`: under Bazel BT's crates link another build of `regex`, so a pattern
/// that macro compiles is no `regex::Regex` of this crate. Cargo unifies the two builds and would not show it.
macro_rules! regex {
    ($pattern:literal) => {{
        static PATTERN: std::sync::LazyLock<regex::Regex> =
            // An invariant: the pattern is a literal, and every one is exercised by a test.
            std::sync::LazyLock::new(|| regex::Regex::new($pattern).expect("a literal pattern compiles"));
        &*PATTERN
    }};
}
pub(crate) use regex;

use bt_core::runtime::{DirEntry, Runtime, par_map, read_dir_or_none};

/// Walks the repo-relative directories breadth first, with one concurrent listing pass per level.
///
/// `visit` gets each readable directory with its entries, and pushes the subdirectories to walk into `next`. A
/// directory that cannot be read is skipped.
pub(crate) fn walk_dirs(runtime: &dyn Runtime, roots: Vec<String>, mut visit: impl FnMut(&str, Vec<DirEntry>, &mut Vec<String>)) {
    let mut frontier = roots;
    while !frontier.is_empty() {
        let listings = par_map(&frontier, |dir| read_dir_or_none(runtime, dir));
        let mut next = Vec::new();
        for (dir, entries) in frontier.iter().zip(listings) {
            if let Some(entries) = entries {
                visit(dir, entries, &mut next);
            }
        }
        frontier = next;
    }
}

pub use affected::{VIA_LANE_WIDE, affected_suites, reason};
pub use bridge::{air_area, air_areas, air_catalog, refusal};
pub use catalog_table::{AIR_CATALOG_FILE, CatalogLane, CatalogTable, DeclarationReach};
pub use checkout::{Checkout, DiskCheckout};
pub use declarations::{Baseline, DeclarationReport, VIA_DECLARATION, VIA_VOCABULARY};
pub use lanes::{UiLane, explicit_only_lane_names, ui_lane, ui_lane_names, ui_lane_of_label, ui_lanes};
pub use suites::{
    Affected, AffectedSuite, CHANGED_PATHS_SUBJECT, LaneCount, NamedKind, NamedSelector, REASON_NO_SUITE_TESTS_FLOW, ScenarioFlows,
    UnmappedPath, VIA_MODULE, affected_text, choose_lane, classes_of_lane, counted_lane_names, describe_named, lane_counts,
    lane_counts_text, named_suites, reached_by_module_only, suite_class_filters,
};
