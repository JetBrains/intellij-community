//! A lane's class-time limit and its reviewed exceptions.

use std::collections::BTreeMap;
use std::path::Path;

use refusal::Refusal;
use serde::Deserialize;

use crate::affected_targets::TagFilters;
use crate::areas::{Area, Areas};
use crate::exit::fail_infra;
use crate::result::TargetTiming;
use crate::rule_calls::rule_calls;
use crate::runtime::{Runtime, repo_file};

/// A class-time limit configured on a lane.
#[derive(Clone, Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct ClassTimeBudget {
    /// The longest class time of a run that does not need a baseline entry.
    pub seconds: u32,
    /// The repo-relative TSV file of reviewed classes over the limit.
    pub baseline: String,
}

/// One class in a run that exceeds its lane's limit and has no baseline reason.
#[derive(Clone, Debug, PartialEq)]
pub struct ClassTimeBudgetViolation {
    pub target_label: String,
    pub class_name: String,
    pub seconds: f64,
    pub limit_seconds: u32,
}

impl ClassTimeBudgetViolation {
    /// A short form for the digest and the JSON payload.
    pub fn summary(&self) -> String {
        format!(
            "{} in {}: {:.1}s > {}s",
            self.class_name, self.target_label, self.seconds, self.limit_seconds
        )
    }
}

/// Class or suite identifiers and the reasons that keep them above the time limit.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct ClassTimeBudgetBaseline {
    reasons: BTreeMap<String, String>,
}

impl ClassTimeBudget {
    /// Checks the threshold and repo-relative path before a lane table is used.
    pub fn validate(&self) -> Result<(), String> {
        if self.seconds == 0 {
            return Err("classTimeBudget.seconds must be greater than zero".to_owned());
        }
        let path = Path::new(&self.baseline);
        if self.baseline.is_empty()
            || self.baseline.contains('\\')
            || path.is_absolute()
            || self.baseline.split('/').any(|part| matches!(part, "" | "." | ".."))
        {
            return Err(format!(
                "classTimeBudget.baseline must be a repo-relative slash path without dot segments: {}",
                self.baseline
            ));
        }
        Ok(())
    }

    /// Reads the versioned exceptions for this lane.
    pub fn load_baseline(&self, runtime: &dyn Runtime) -> Result<ClassTimeBudgetBaseline, Refusal> {
        let path = repo_file(runtime, &self.baseline);
        let text = runtime
            .read_text_file(&path)
            .map_err(|error| fail_infra(format!("cannot read class-time budget baseline {}: {error}", path.display())))?;
        ClassTimeBudgetBaseline::parse(&text)
            .map_err(|reason| fail_infra(format!("class-time budget baseline {} is malformed: {reason}", path.display())))
    }

    /// Finds the classes of the timings of a run above the limit that have no reviewed reason. A target without a timing,
    /// such as a failed or a cached target, has no class to judge.
    pub fn violations(&self, timings: &[TargetTiming], baseline: &ClassTimeBudgetBaseline) -> Vec<ClassTimeBudgetViolation> {
        let limit = f64::from(self.seconds);
        let mut violations: Vec<ClassTimeBudgetViolation> = timings
            .iter()
            .flat_map(|timing| {
                timing
                    .class_seconds
                    .iter()
                    .map(move |(class, seconds)| (timing.label.as_str(), class.as_str(), *seconds))
            })
            .filter(|(_, class, seconds)| seconds.is_finite() && *seconds > limit && !baseline.reasons.contains_key(*class))
            .map(|(label, class, seconds)| ClassTimeBudgetViolation {
                target_label: label.to_owned(),
                class_name: class.to_owned(),
                seconds,
                limit_seconds: self.seconds,
            })
            .collect();
        violations.sort_by(|left, right| {
            right
                .seconds
                .total_cmp(&left.seconds)
                .then_with(|| left.class_name.cmp(&right.class_name))
                .then_with(|| left.target_label.cmp(&right.target_label))
        });
        violations
    }
}

/// The violations of a run that names no lane, such as a CI build: `timings` holds the targets that ran, and each lane
/// with a budget judges the targets in the directory of its area that its tag filters admit.
///
/// The tags come from the literal `tags` of the rule call in the `BUILD.bazel` of the target. A target whose tags a macro
/// gives has no tag here, so the budget judges it.
pub fn area_violations(runtime: &dyn Runtime, areas: &Areas, timings: &[TargetTiming]) -> Result<Vec<ClassTimeBudgetViolation>, Refusal> {
    let mut violations = Vec::new();
    for area in areas.iter() {
        let owned: Vec<TargetTiming> = timings.iter().filter(|timing| owns_target(area, &timing.label)).cloned().collect();
        if owned.is_empty() {
            continue;
        }
        for lane in area.lanes().iter() {
            let Some(budget) = &lane.class_time_budget else { continue };
            let filters = TagFilters::from_flags(&lane.extra);
            let baseline = budget.load_baseline(runtime)?;
            violations.extend(
                budget
                    .violations(&owned, &baseline)
                    .into_iter()
                    .filter(|violation| filters.admits(&declared_target_tags(runtime, &violation.target_label))),
            );
        }
    }
    Ok(violations)
}

/// The package and the name of a target of the main repository, or `None` for another label.
fn package_and_name(label: &str) -> Option<(&str, &str)> {
    label.strip_prefix("//")?.split_once(':')
}

fn owns_target(area: &Area, label: &str) -> bool {
    package_and_name(label).is_some_and(|(package, _)| area.owns(package))
}

/// The literal tags of a target, or none when its `BUILD.bazel` is unreadable or holds no call of that name.
fn declared_target_tags(runtime: &dyn Runtime, label: &str) -> Vec<String> {
    let Some((package, name)) = package_and_name(label) else {
        return Vec::new();
    };
    let Ok(text) = runtime.read_text_file(&repo_file(runtime, &format!("{package}/BUILD.bazel"))) else {
        return Vec::new();
    };
    rule_calls(&text)
        // `jps_test` adds `_test` to its name
        .find(|call| {
            call.name()
                .is_some_and(|declared| name == declared || name.strip_suffix("_test") == Some(declared))
        })
        .map_or_else(Vec::new, |call| call.strings("tags"))
}

impl ClassTimeBudgetBaseline {
    /// Parses `class or suite identifier<TAB>reason` rows. Blank lines and comments are ignored.
    pub fn parse(text: &str) -> Result<Self, String> {
        let mut reasons = BTreeMap::new();
        for (index, line) in text.lines().enumerate() {
            let line = line.trim_end_matches('\r');
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            let row = index + 1;
            let Some((class, reason)) = line.split_once('\t') else {
                return Err(format!("line {row} has no tab between class name and reason"));
            };
            if class.is_empty() || class.trim() != class {
                return Err(format!("line {row} has an invalid class name"));
            }
            if reason.trim().is_empty() || reason.contains('\t') {
                return Err(format!("line {row} has no single-line reason"));
            }
            if reasons.insert(class.to_owned(), reason.to_owned()).is_some() {
                return Err(format!("line {row} repeats class {class}"));
            }
        }
        Ok(Self { reasons })
    }

    /// The rows of the baseline, each class or suite identifier with its reason, in identifier order.
    pub fn rows(&self) -> impl Iterator<Item = (&str, &str)> {
        self.reasons.iter().map(|(class, reason)| (class.as_str(), reason.as_str()))
    }
}

#[cfg(test)]
mod tests;
