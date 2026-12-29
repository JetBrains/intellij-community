//! The Air suite catalog table, `plugins/air/tests/integration/suite-catalog.json`: what the suite join reads beside
//! the lane table of `bt`. It names the directories of the catalog, the spec directory, the lane harness, the harness
//! modules that the join reads by declaration, and the catalog lane of each UI lane.

use std::collections::{BTreeMap, BTreeSet};

use bt_core::exit::fail_infra;
use bt_core::lanes::Lanes;
use bt_core::runtime::{Runtime, repo_file};
use bt_core::{Area, Refusal};
use serde::Deserialize;

/// The Air suite catalog table, relative to the repository root.
pub const AIR_CATALOG_FILE: &str = "plugins/air/tests/integration/suite-catalog.json";

/// The table, a flat object:
///
/// - `flowProfileDir`: where the flow catalog generator writes one document per suite.
/// - `flowTextDir`: where the flow text generator writes one plain-text rendering per story flow.
/// - `specDir`: the `specs` directory of the OpenSpec root, which holds one directory for each spec.
/// - `laneWideModules`: every JPS module that holds the lane harness, with the lanes it serves (`[]` is every lane).
/// - `laneWidePaths`: every harness file or directory that no module of the area holds, by its repo-relative path, in
///   the same shape.
/// - `declarationReach`: the harness modules whose Kotlin sources the join reads by declaration, each a
///   [`DeclarationReach`].
/// - `lanes`: the suite lane of each UI lane that has suite documents, each a [`CatalogLane`].
///
/// All paths are repo-relative.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct CatalogTable {
    flow_profile_dir: String,
    flow_text_dir: String,
    spec_dir: String,
    #[serde(default)]
    lane_wide_modules: BTreeMap<String, Vec<String>>,
    #[serde(default)]
    lane_wide_paths: BTreeMap<String, Vec<String>>,
    #[serde(default)]
    declaration_reach: BTreeMap<String, DeclarationReach>,
    #[serde(default)]
    lanes: Vec<CatalogLane>,
}

/// The suite lane of one UI lane of `bt`: the `lane` value of its suite documents.
#[derive(Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct CatalogLane {
    /// The name of the lane in the lane table of `bt`.
    pub lane: String,
    /// The suite lane of a lane that changed paths, flows and suite ids reach (`UI_REAL`).
    #[serde(default)]
    pub catalog_lane: Option<String>,
    /// The suite lane of an explicit-only lane (`UI_PERF`). A suite document of this lane belongs to the lane, and no
    /// changed path, flow or suite id reaches it (decision 2026-10-04-the-live-lane-runs-real-agents-in-a-linux-guest).
    /// A row states this or [`CatalogLane::catalog_lane`], never both.
    #[serde(default)]
    pub document_lane: Option<String>,
}

/// A harness module whose Kotlin sources the join reads by declaration: a changed declaration reaches the suites whose
/// requests reach it, and only a declaration that every suite reaches is lane-wide. All paths are repo-relative.
#[derive(Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct DeclarationReach {
    /// The source directories of the module, and those of the modules that call into it inside the IDE.
    pub sources: Vec<String>,
    /// The module descriptors whose classes the IDE creates by itself, such as a service or an HTTP handler.
    pub descriptors: Vec<String>,
    /// The simple name of the sealed type of every request that the server decodes.
    pub request_type: String,
    /// The flow vocabulary file of the module, which the join reads by its entries.
    #[serde(default)]
    pub vocabulary: Option<String>,
}

impl CatalogTable {
    /// Parses the table, and answers why it is malformed otherwise. A table names each suite lane once, a row states
    /// one suite lane, and a declaration reach narrows a harness module.
    pub fn parse(text: &str) -> Result<Self, String> {
        let table: Self = serde_json::from_str(text).map_err(|error| error.to_string())?;
        if let Some(module) = table
            .declaration_reach
            .keys()
            .find(|module| !table.lane_wide_modules.contains_key(*module))
        {
            return Err(format!(
                "declarationReach names {module}, which laneWideModules does not name: the reach narrows a harness module"
            ));
        }
        let mut named = BTreeSet::new();
        for row in &table.lanes {
            match (&row.catalog_lane, &row.document_lane) {
                (Some(_), Some(_)) => {
                    return Err(format!(
                        "the lane {} states catalogLane and documentLane; a lane is reached or explicit-only, never both",
                        row.lane
                    ));
                }
                (None, None) => return Err(format!("the lane {} states no suite lane", row.lane)),
                _ => {}
            }
            for suite_lane in row.catalog_lane.iter().chain(&row.document_lane) {
                if !named.insert(suite_lane.as_str()) {
                    return Err(format!("two lanes name the suite lane {suite_lane}"));
                }
            }
        }
        Ok(table)
    }

    /// Refuses a row whose lane is no lane of `lanes` that launches an IDE.
    pub fn check_lanes(&self, lanes: &Lanes) -> Result<(), String> {
        for row in &self.lanes {
            match lanes.get(&row.lane) {
                None => return Err(format!("the lane {} is no lane of the lane table", row.lane)),
                Some(spec) if spec.integration_tag.is_none() => {
                    return Err(format!("the lane {} states a suite lane and launches no IDE", row.lane));
                }
                Some(_) => {}
            }
        }
        Ok(())
    }

    /// Reads [`AIR_CATALOG_FILE`] and checks it against the lane table of `area`.
    ///
    /// # Errors
    ///
    /// An infrastructure refusal that names the file, when it cannot be read or is malformed.
    pub fn load(runtime: &dyn Runtime, area: &Area) -> Result<Self, Refusal> {
        let text = runtime
            .read_text_file(&repo_file(runtime, AIR_CATALOG_FILE))
            .map_err(|error| fail_infra(format!("the suite catalog table {AIR_CATALOG_FILE} is unreadable: {error}")))?;
        Self::parse(&text)
            .and_then(|table| table.check_lanes(area.lanes()).map(|()| table))
            .map_err(|reason| fail_infra(format!("the suite catalog table {AIR_CATALOG_FILE} is malformed: {reason}")))
    }

    pub fn flow_profile_dir(&self) -> &str {
        &self.flow_profile_dir
    }

    pub fn flow_text_dir(&self) -> &str {
        &self.flow_text_dir
    }

    pub fn spec_dir(&self) -> &str {
        &self.spec_dir
    }

    /// Every row in table order.
    pub fn lanes(&self) -> &[CatalogLane] {
        &self.lanes
    }

    /// The lane of a suite document whose lane is `suite_lane`: a catalog lane, or the document lane of an
    /// explicit-only lane.
    pub fn lane_of_suite(&self, suite_lane: &str) -> Option<&str> {
        self.row_of_suite(suite_lane).map(|row| row.lane.as_str())
    }

    /// Whether `suite_lane` is the document lane of an explicit-only lane.
    pub fn is_document_lane(&self, suite_lane: &str) -> bool {
        self.row_of_suite(suite_lane).is_some_and(|row| row.document_lane.is_some())
    }

    /// The catalog lane of the lane of `bt` named `lane`, or `None` for an explicit-only lane.
    pub fn catalog_lane(&self, lane: &str) -> Option<&str> {
        self.lanes.iter().find(|row| row.lane == lane)?.catalog_lane.as_deref()
    }

    /// Every catalog lane name, sorted.
    pub fn catalog_lane_names(&self) -> Vec<&str> {
        let mut names: Vec<&str> = self.lanes.iter().filter_map(|row| row.catalog_lane.as_deref()).collect();
        names.sort_unstable();
        names
    }

    fn row_of_suite(&self, suite_lane: &str) -> Option<&CatalogLane> {
        self.lanes
            .iter()
            .find(|row| row.catalog_lane.as_deref() == Some(suite_lane) || row.document_lane.as_deref() == Some(suite_lane))
    }

    /// The lanes a harness module serves, `[]` meaning every lane, or `None` when the module is not the harness.
    /// The module name must match exactly: the dotted-prefix rule of the module relation would make a parent module
    /// cover every test module under it, and those run in no UI lane.
    pub fn lane_wide_lanes(&self, module: &str) -> Option<&[String]> {
        self.lane_wide_modules.get(module).map(Vec::as_slice)
    }

    pub fn lane_wide_modules(&self) -> impl Iterator<Item = (&str, &[String])> {
        self.lane_wide_modules
            .iter()
            .map(|(module, lanes)| (module.as_str(), lanes.as_slice()))
    }

    /// The harness directory that holds a repo-relative path, with the lanes it serves (`[]` meaning every lane), or
    /// `None` when no harness directory holds the path. A directory holds itself and every path under it. When two
    /// directories hold the path, the longer one answers.
    pub fn lane_wide_path_lanes(&self, path: &str) -> Option<(&str, &[String])> {
        self.lane_wide_paths()
            .filter(|(directory, _)| {
                path.strip_prefix(directory)
                    .is_some_and(|rest| rest.is_empty() || rest.starts_with('/'))
            })
            .max_by_key(|(directory, _)| directory.len())
    }

    pub fn lane_wide_paths(&self) -> impl Iterator<Item = (&str, &[String])> {
        self.lane_wide_paths
            .iter()
            .map(|(directory, lanes)| (directory.as_str(), lanes.as_slice()))
    }

    /// How the join reads the Kotlin sources of a harness module by declaration, or `None` when every path of the
    /// module is lane-wide.
    pub fn declaration_reach(&self, module: &str) -> Option<&DeclarationReach> {
        self.declaration_reach.get(module)
    }
}

#[cfg(test)]
mod tests;
