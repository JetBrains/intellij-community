//! The Rust test targets of the crates that a change edits.
//!
//! A crate is the Bazel package of a Rust file, when that package has a Rust test. One `bazel query` over the packages
//! of the changed files names the test targets and their tags. It loads only those packages. bt does not narrow the
//! targets of a crate further, because Bazel takes a target whose inputs did not change from the cache.
//!
//! The clippy and the rustfmt targets of a crate are checks and not tests, so they are not in the answer.

use std::collections::{BTreeMap, BTreeSet};

use refusal::Refusal;
use serde::Deserialize;

use crate::bazel_query::{Query, run_query};
use crate::exit::fail_infra;
use crate::packages::{Packages, Place};
use crate::runtime::Runtime;

/// The rule of a test binary.
const BINARY_RULE: &str = "rust_test";

/// The rule that runs a test binary and reports each test of it, see `build/rust-tools/rust_test_junit.bzl`.
const REPORTING_RULE: &str = "_rust_test_junit_test";

/// What the name of a [`BINARY_RULE`] adds to the name of its [`REPORTING_RULE`].
const BINARY_SUFFIX: &str = "_libtest";

/// One Rust test target.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RustTest {
    pub label: String,
    pub tags: Vec<String>,
}

/// The Rust tests of some Rust files.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct CrateTests {
    /// The test targets of each crate, sorted by label.
    pub tests: Vec<RustTest>,
    /// The files that are in no crate with a Rust test, in the order of the caller.
    pub untested: Vec<String>,
}

/// Reads the Rust test targets of the crates of `files`, for the flag `flag`, which the refusals name. A deleted file
/// gives its crate too. Without a file in a package, nothing is asked.
pub fn crate_tests(runtime: &dyn Runtime, files: &[&str], flag: &str) -> Result<CrateTests, Refusal> {
    let packages = Packages::new(runtime);
    let placed: Vec<(&str, Option<String>)> = files
        .iter()
        .map(|file| match packages.place(file) {
            Place::Package { label, .. } => (*file, Some(label)),
            Place::Ignored | Place::NoPackage => (*file, None),
        })
        .collect();
    let patterns: BTreeSet<String> = placed
        .iter()
        .filter_map(|(_, package)| package.as_ref().map(|package| format!("{package}:all")))
        .collect();
    let tests = if patterns.is_empty() {
        Vec::new()
    } else {
        query_tests(runtime, &patterns, flag)?
    };
    let crates: BTreeSet<&str> = tests
        .iter()
        .filter_map(|test| test.label.rsplit_once(':').map(|(package, _)| package))
        .collect();
    let untested = placed
        .iter()
        .filter(|(_, package)| !package.as_deref().is_some_and(|package| crates.contains(package)))
        .map(|(file, _)| (*file).to_owned())
        .collect();
    Ok(CrateTests { tests, untested })
}

/// Asks for the Rust tests of `patterns`. The query has no `--keep_going`, so a package that does not load is a refusal
/// with the error of Bazel and not a shorter list.
fn query_tests(runtime: &dyn Runtime, patterns: &BTreeSet<String>, flag: &str) -> Result<Vec<RustTest>, Refusal> {
    let patterns: Vec<&str> = patterns.iter().map(String::as_str).collect();
    let answer = run_query(
        runtime,
        &Query {
            flag,
            expression: &format!("kind(\"^({BINARY_RULE}|{REPORTING_RULE}) rule$\", set({}))", patterns.join(" ")),
            options: &[
                "--output=streamed_jsonproto",
                "--proto:output_rule_attrs=tags",
                "--noproto:default_values",
                "--noproto:definition_stack",
                "--noproto:locations",
                "--noproto:rule_inputs_and_outputs",
            ],
        },
        None,
    )?;
    let mut rules: BTreeMap<String, Rule> = BTreeMap::new();
    for line in &answer.lines {
        let target: Target = serde_json::from_str(line)
            .map_err(|error| fail_infra(format!("the bazel query of {flag} printed a line that bt cannot read: {error}")))?;
        rules.insert(target.rule.name.clone(), target.rule);
    }
    // The reporting target runs the binary, so the binary alone would run each test once more.
    let is_reported = |rule: &Rule| {
        rule.name
            .strip_suffix(BINARY_SUFFIX)
            .and_then(|name| rules.get(name))
            .is_some_and(|reporting| reporting.class == REPORTING_RULE)
    };
    Ok(rules
        .values()
        .filter(|rule| !is_reported(rule))
        .map(|rule| RustTest {
            label: rule.name.clone(),
            tags: rule.tags(),
        })
        .collect())
}

/// One line of `--output=streamed_jsonproto`, the fields that bt reads.
#[derive(Deserialize)]
struct Target {
    rule: Rule,
}

#[derive(Deserialize)]
struct Rule {
    name: String,
    #[serde(rename = "ruleClass")]
    class: String,
    #[serde(default)]
    attribute: Vec<Attribute>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Attribute {
    name: String,
    #[serde(default)]
    string_list_value: Vec<String>,
}

impl Rule {
    fn tags(&self) -> Vec<String> {
        self.attribute
            .iter()
            .filter(|attribute| attribute.name == "tags")
            .flat_map(|attribute| attribute.string_list_value.iter().cloned())
            .collect()
    }
}

#[cfg(test)]
mod tests;
