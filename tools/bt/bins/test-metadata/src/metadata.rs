//! The metadata of the tests of one testlogs directory.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::io::{self, Write};
use std::path::{Path, PathBuf};

use bt_core::class_time_budget::{ClassTimeBudgetViolation, area_violations};
use bt_core::result::TargetTiming;
use bt_core::team_city::{ValueKind, test_metadata, warning};
use bt_core::{Areas, OsRuntime};
use bt_junit::{IntegrityStatus, TestCase};

use crate::owners::Owners;

/// The tests that get their code owner.
#[derive(Clone, Copy, Debug, PartialEq, Eq, clap::ValueEnum)]
pub(crate) enum OwnersOf {
    /// Every test.
    All,
    /// Only the failed tests. A large build then prints no message for each passed test.
    Failed,
}

/// Add the log link of each failed test and the code owners to the tests of a Bazel run on TeamCity.
#[derive(clap::Parser, Clone, Debug)]
#[command(name = "test-metadata")]
pub(crate) struct Args {
    /// The artifact that holds the Bazel logs, such as `bazel.logs.zip!`. A log link starts with it.
    #[arg(long, value_name = "ARTIFACT")]
    pub logs_base: String,
    /// The file `test-class-owners.ndjson`. A relative path starts at the workspace. Without the file, no test gets an owner.
    #[arg(long, value_name = "PATH")]
    pub test_class_owners: PathBuf,
    /// The tests that get their code owner.
    #[arg(long, value_enum, value_name = "TESTS", default_value_t = OwnersOf::All)]
    pub owners_of: OwnersOf,
}

/// The readable reports of a testlogs directory.
struct Report {
    /// The path of the `test.log` beside the report, as the artifact of the Bazel logs holds it.
    log: String,
    /// The label of the target of the report, or `None` for a target outside the main repository.
    label: Option<String>,
    /// Each suite, which is one test class, with its seconds.
    class_seconds: Vec<(String, f64)>,
    cases: Vec<TestCase>,
}

/// Prints the metadata for the testlogs of the configuration that holds `directory`. A problem is a warning of the build.
/// An error is only a failed write.
pub(crate) fn run(args: &Args, directory: &Path, workspace: Option<&Path>, out: &mut dyn Write) -> io::Result<()> {
    let Some(testlogs) = testlogs_of(directory) else {
        return warning(
            out,
            &format!("No test metadata: {} is not in the bazel-out of a build", directory.display()),
        );
    };
    let xmls = match test_xmls(&testlogs) {
        Ok(xmls) => xmls,
        Err(error) => return warning(out, &format!("No test metadata: cannot list {}: {error}", testlogs.display())),
    };
    let reports = read_reports(&testlogs, &xmls, out)?;
    for report in &reports {
        let log = format!("{}/{}", args.logs_base, report.log);
        for case in report.cases.iter().filter(|case| case.failure.is_some()) {
            test_metadata(out, &team_city_name(case), ValueKind::Artifact, "Logs", &log)?;
        }
    }

    if let Some(root) = workspace {
        warn_of_slow_classes(&reports, root, out)?;
    }

    let owners_file = workspace.map_or_else(|| args.test_class_owners.clone(), |root| root.join(&args.test_class_owners));
    let owners = match Owners::read(&owners_file) {
        Ok(owners) => owners,
        // the file comes from an optional artifact dependency, so a build without it is not broken
        Err(error) => {
            return warning(
                out,
                &format!("No code owners of the tests: cannot read {}: {error}", owners_file.display()),
            );
        }
    };
    let gets_owner = |case: &&TestCase| match args.owners_of {
        OwnersOf::All => true,
        OwnersOf::Failed => case.failure.is_some(),
    };
    for case in reports.iter().flat_map(|report| &report.cases).filter(gets_owner) {
        let owner = present(&case.class_name).map_or_else(|| owners.of_suite(&case.suite_name), |class| owners.of_class(class));
        if let Some(owner) = owner {
            test_metadata(out, &team_city_name(case), ValueKind::Text, "Code Owner", owner)?;
        }
    }
    Ok(())
}

/// Names the classes over the class-time budget of the areas of the checkout at `root` in one warning. The times of a
/// cached target are the times of the build that ran it.
fn warn_of_slow_classes(reports: &[Report], root: &Path, out: &mut dyn Write) -> io::Result<()> {
    let runtime = OsRuntime::builder(root).build();
    let violations = Areas::load(&runtime).and_then(|areas| area_violations(&runtime, &areas, &timings(reports)));
    match violations {
        Ok(violations) if violations.is_empty() => Ok(()),
        Ok(violations) => {
            let classes: Vec<String> = violations.iter().map(ClassTimeBudgetViolation::summary).collect();
            warning(out, &format!("Test classes over the class-time budget:\n{}", classes.join("\n")))
        }
        Err(refusal) => warning(out, &format!("No check of the class-time budget: {refusal}")),
    }
}

/// The class times of each target without a failed test. The shards of a target are one timing.
fn timings(reports: &[Report]) -> Vec<TargetTiming> {
    let failed: BTreeSet<&str> = reports
        .iter()
        .filter(|report| report.cases.iter().any(|case| case.failure.is_some()))
        .filter_map(|report| report.label.as_deref())
        .collect();
    let mut targets: BTreeMap<&str, BTreeMap<String, f64>> = BTreeMap::new();
    for report in reports {
        let Some(label) = report.label.as_deref().filter(|label| !failed.contains(label)) else {
            continue;
        };
        let classes = targets.entry(label).or_default();
        for (class, seconds) in &report.class_seconds {
            *classes.entry(class.clone()).or_default() += seconds;
        }
    }
    targets
        .into_iter()
        .map(|(label, class_seconds)| TargetTiming {
            label: label.to_owned(),
            class_seconds,
            shard_seconds: Vec::new(),
        })
        .collect()
}

/// `<bazel-out>/<configuration>/testlogs` for a directory in `<bazel-out>/<configuration>`.
fn testlogs_of(directory: &Path) -> Option<PathBuf> {
    let ancestors: Vec<&Path> = directory.ancestors().collect();
    let bazel_out = ancestors
        .iter()
        .position(|ancestor| ancestor.file_name().is_some_and(|name| name == "bazel-out"))?;
    let configuration = ancestors[bazel_out.checked_sub(1)?];
    Some(configuration.join("testlogs"))
}

/// Every `test.xml` under `testlogs`, in path order.
fn test_xmls(testlogs: &Path) -> io::Result<Vec<PathBuf>> {
    let mut found = Vec::new();
    let mut directories = vec![testlogs.to_path_buf()];
    while let Some(directory) = directories.pop() {
        for entry in fs::read_dir(&directory)? {
            let entry = entry?;
            let kind = entry.file_type()?;
            if kind.is_dir() {
                directories.push(entry.path());
            } else if kind.is_file() && entry.file_name() == "test.xml" {
                found.push(entry.path());
            }
        }
    }
    found.sort();
    Ok(found)
}

/// Reads each report. A report that is cut off gets a warning and gives no case, so it does not drop the other reports.
/// TeamCity imports no test from such a report either.
fn read_reports(testlogs: &Path, xmls: &[PathBuf], out: &mut dyn Write) -> io::Result<Vec<Report>> {
    let mut reports = Vec::with_capacity(xmls.len());
    for xml in xmls {
        let problem = match fs::read_to_string(xml) {
            Ok(text) => {
                let report = bt_junit::parse_report(&text);
                match report.integrity.status {
                    // a case with two failures is malformed for the reader, but TeamCity imports it
                    IntegrityStatus::Complete | IntegrityStatus::Malformed => {
                        reports.push(Report {
                            log: archived_path(&xml.with_file_name("test.log")),
                            label: label_of(testlogs, xml),
                            class_seconds: report
                                .suites
                                .iter()
                                .filter(|suite| !suite.empty_stub && suite.wrapper_exit_code.is_none())
                                .map(|suite| (suite.name.clone(), suite.time_seconds))
                                .collect(),
                            cases: report
                                .suites
                                .into_iter()
                                .flat_map(|suite| suite.cases)
                                .filter(|case| present(&case.name).is_some())
                                .collect(),
                        });
                        continue;
                    }
                    IntegrityStatus::Empty | IntegrityStatus::Truncated => report.integrity.message.unwrap_or_default(),
                }
            }
            Err(error) => error.to_string(),
        };
        warning(out, &format!("No test metadata from {}: {problem}", xml.display()))?;
    }
    Ok(reports)
}

/// The label of the target that wrote `xml`: `<testlogs>/<package>/<name>/test.xml`, with a directory of the shard or of
/// the run before the file.
fn label_of(testlogs: &Path, xml: &Path) -> Option<String> {
    let directory = xml.parent()?.strip_prefix(testlogs).ok()?;
    let mut names: Vec<_> = directory
        .components()
        .map(|component| component.as_os_str().to_string_lossy())
        .collect();
    if names.first()? == "external" {
        return None;
    }
    if names
        .last()
        .is_some_and(|name| name.starts_with("shard_") || name.starts_with("run_"))
    {
        names.pop();
    }
    let name = names.pop()?;
    Some(format!("//{}:{name}", names.join("/")))
}

/// The path of `file` in the artifact of the Bazel logs: from the directory above `execroot`, with `/`.
fn archived_path(file: &Path) -> String {
    let names: Vec<_> = file.components().map(|component| component.as_os_str().to_string_lossy()).collect();
    // the last `execroot`: a Bazel test of this program runs in another execroot
    let start = names
        .iter()
        .rposition(|name| name == "execroot")
        .and_then(|execroot| execroot.checked_sub(1))
        .unwrap_or(names.len() - 1);
    names[start..].join("/")
}

/// The name of `case` on TeamCity. A `testMetadata` message finds a test only by this name.
///
/// TeamCity names a test case `<classname>.<name>`, or `<name>` when the name starts with the class name. It puts the
/// suite before it, `<suite>: <test name>`, but not when the test name starts with the suite and a dot.
fn team_city_name(case: &TestCase) -> String {
    let name = match present(&case.class_name) {
        Some(class) if !case.name.starts_with(class) => format!("{class}.{}", case.name),
        _ => case.name.clone(),
    };
    match present(&case.suite_name) {
        Some(suite)
            if !name
                .strip_prefix(suite)
                .is_some_and(|rest| rest.is_empty() || rest.starts_with('.')) =>
        {
            format!("{suite}: {name}")
        }
        _ => name,
    }
}

/// `None` for a blank attribute, which says the same as a missing one.
fn present(attribute: &str) -> Option<&str> {
    (!attribute.trim().is_empty()).then_some(attribute)
}

#[cfg(test)]
mod tests;
