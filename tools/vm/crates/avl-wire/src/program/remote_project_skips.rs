//! The remote project skip list of the flow-profiles resource root: the scenarios that a run with a remote container
//! does not run, each with its reason.
//!
//! A person writes the file [`REMOTE_PROJECT_SKIPS_FILE`] at the resource root, beside the flow vocabulary file. A
//! scenario of the list fails in each run with a remote container, for a cause that the reason names. A runner reruns
//! a failed scenario only when few scenarios failed, and a mute of a build server does not stop a scenario. So a
//! runner must not run such a scenario, or one flake of another scenario fails the run.
//!
//! A line is `<test class>#<scenario>`, a tab, and the reason. The test class is the simple name of the test class of
//! the suite. The scenario is its key or its name, as in a selector. A blank line and a line that starts with `#` are
//! no lines of the list.

use std::collections::BTreeSet;
use std::path::Path;

use super::documents::read_root_file;

#[cfg(test)]
mod tests;

/// The file of the remote project skip list at the resource root.
pub const REMOTE_PROJECT_SKIPS_FILE: &str = "remote-project-skips.tsv";

/// One line of the remote project skip list.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RemoteProjectSkip {
    /// The simple name of the test class of the suite.
    pub test_class: String,
    /// The key or the name of the scenario.
    pub scenario: String,
    pub reason: String,
}

/// The remote project skip list, in the order of its file.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct RemoteProjectSkips {
    lines: Vec<RemoteProjectSkip>,
}

impl RemoteProjectSkips {
    /// Reads the list from the text of its file. A line with no tab, with no `<test class>#<scenario>` or with no
    /// reason is refused by its number, and so is a line that names a scenario again.
    pub fn parse(text: &str) -> Result<Self, String> {
        let mut lines = Vec::new();
        let mut named = BTreeSet::new();
        for (index, line) in text.lines().enumerate() {
            let number = index + 1;
            if line.trim().is_empty() || line.starts_with('#') {
                continue;
            }
            let (selector, reason) = line
                .split_once('\t')
                .ok_or_else(|| format!("line {number} has no tab between the scenario and its reason"))?;
            // The test class is not empty: a line that starts with `#` is a comment.
            let (test_class, scenario) = selector
                .split_once('#')
                .filter(|(_, scenario)| !scenario.is_empty())
                .ok_or_else(|| format!("line {number} names no <test class>#<scenario>: {selector:?}"))?;
            let reason = reason.trim();
            if reason.is_empty() {
                return Err(format!("line {number} gives no reason"));
            }
            if !named.insert(selector) {
                return Err(format!("line {number} names {selector} again"));
            }
            lines.push(RemoteProjectSkip {
                test_class: test_class.to_owned(),
                scenario: scenario.to_owned(),
                reason: reason.to_owned(),
            });
        }
        Ok(Self { lines })
    }

    /// The lines of the list, in the order of its file.
    pub fn lines(&self) -> &[RemoteProjectSkip] {
        &self.lines
    }

    /// The reason of the line that names the scenario `name` with the key `key`, of the suite with the test class
    /// `test_class`. A line names a scenario by its key or by its name. `None` for a scenario that the list does not
    /// name.
    pub fn reason(&self, test_class: &str, name: &str, key: Option<&str>) -> Option<&str> {
        self.lines
            .iter()
            .find(|line| line.test_class == test_class && (line.scenario == name || key == Some(line.scenario.as_str())))
            .map(|line| line.reason.as_str())
    }
}

/// The remote project skip list of `source`: [`REMOTE_PROJECT_SKIPS_FILE`] at the resource root. `source` is a
/// directory or a zip, as for [`super::read_suite_documents`]. A source without the file has an empty list.
pub fn read_remote_project_skips(source: &Path) -> Result<RemoteProjectSkips, String> {
    let Some(content) = read_root_file(source, REMOTE_PROJECT_SKIPS_FILE)? else {
        return Ok(RemoteProjectSkips::default());
    };
    let refused = |problem: String| format!("{REMOTE_PROJECT_SKIPS_FILE} of {}: {problem}", source.display());
    let text = String::from_utf8(content).map_err(|error| refused(format!("is no UTF-8 text: {error}")))?;
    RemoteProjectSkips::parse(&text).map_err(refused)
}
