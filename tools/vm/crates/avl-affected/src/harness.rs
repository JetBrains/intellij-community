//! The keys of the Air lane table that the suite join reads and `bt` does not: the spec directory, the lane harness
//! and the harness modules that the join reads by declaration. `bt` accepts them in the table and keeps the text of
//! the table, so this crate parses them from [`bt_core::lanes::Lanes::text`].

use std::collections::BTreeMap;

use bt_core::Refusal;
use bt_core::areas::Area;
use bt_core::exit::fail_infra;
use serde::Deserialize;

/// The keys of the join in one lane table. Each key is optional:
///
/// - `specDir`: where the specs live.
/// - `laneWideModules`: every JPS module that holds the lane harness, with the lanes it serves (`[]` is every lane).
/// - `laneWidePaths`: every harness file or directory that no module of the area holds, by its repo-relative path, in
///   the same shape.
/// - `declarationReach`: the harness modules whose Kotlin sources the join reads by declaration, each a
///   [`DeclarationReach`].
#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Harness {
    #[serde(default)]
    spec_dir: Option<String>,
    #[serde(default)]
    lane_wide_modules: BTreeMap<String, Vec<String>>,
    #[serde(default)]
    lane_wide_paths: BTreeMap<String, Vec<String>>,
    #[serde(default)]
    declaration_reach: BTreeMap<String, DeclarationReach>,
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

impl Harness {
    /// Parses the keys of the join from the text of a lane table, and answers why they are malformed otherwise.
    pub fn parse(text: &str) -> Result<Self, String> {
        let harness: Self = serde_json::from_str(text).map_err(|error| error.to_string())?;
        if let Some(module) = harness
            .declaration_reach
            .keys()
            .find(|module| !harness.lane_wide_modules.contains_key(*module))
        {
            return Err(format!(
                "declarationReach names {module}, which laneWideModules does not name: the reach narrows a harness module"
            ));
        }
        Ok(harness)
    }

    /// The keys of the join in the lane table of `area`.
    ///
    /// # Errors
    ///
    /// An infrastructure refusal that names the lane table, when its keys of the join are malformed.
    pub fn of(area: &Area) -> Result<Self, Refusal> {
        Self::parse(area.lanes().text())
            .map_err(|reason| fail_infra(format!("the lane table {} is malformed: {reason}", area.lanes_file())))
    }

    pub fn spec_dir(&self) -> Option<&str> {
        self.spec_dir.as_deref()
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
