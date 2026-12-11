use std::collections::BTreeSet;
use std::path::Path;

use avl_affected::catalog::SuiteDocument;
use avl_testkit::traces::{example_bundle, example_file};
use avl_trace::bundle::{BundleStatus, MANIFEST_FILE, Manifest, ROOT_DIR_NAME, SPANS_FILE, bundle_path, decode_manifest};
use avl_trace_tools::discover::{SourceKind, Status};
use avl_wire::report::{self, Failure, FailureKind, RunReport, TraceArchive};
use bt_core::ResolutionInputs;
use clap::Parser;
use serde_json::{Value, json};

use super::cli::run_plan;
use super::commands::{BILLED_WARNING, EXPLICIT_WARNING, GuestInput, HOST_WARNING, explicit_only, explicit_warning, render, vm_run};
use super::names::git_list_files;
use super::*;

mod classes;
mod command_line;
mod fixture;
mod flows;
mod paths;
mod program;
mod reports;

use fixture::{Repo, documents_or_skip, fixture_repo, lane_word, run_git, suite_documents, zip_of};

/// The Air area of the fixture, which this suite installs before its first use.
fn air_area() -> &'static bt_core::Area {
    avl_affected::bridge::install_fixture();
    avl_affected::air_area()
}

/// The areas of the fixture, which this suite installs before its first use.
fn air_areas() -> &'static bt_core::Areas {
    avl_affected::bridge::install_fixture();
    avl_affected::air_areas()
}

fn plan(repo: &Path, inputs: Vec<Input>) -> PlanResult {
    avl_affected::bridge::install_fixture();
    resolve_all(repo, inputs).unwrap_or_else(|error| panic!("the planner refused: {error:#}"))
}

fn text(value: &str) -> Input {
    Input {
        text: value.to_owned(),
        ..Input::default()
    }
}

fn dropped(name: &str, content: &[u8]) -> Input {
    Input {
        file_name: name.to_owned(),
        content: content.to_vec(),
        ..Input::default()
    }
}

/// The planned scenarios as `class/scenario@lane`, sorted, which is what the expectations are computed as.
fn scenario_keys(result: &PlanResult) -> Vec<String> {
    let mut keys: Vec<String> = result
        .scenarios
        .iter()
        .map(|scenario| format!("{}/{}@{}", scenario.test_class, scenario.scenario, scenario.lane))
        .collect();
    keys.sort();
    keys
}

fn keys_of(document: &SuiteDocument, include: impl Fn(&str, &str, &[String]) -> bool) -> Vec<String> {
    document
        .profiles
        .iter()
        .filter(|declared| {
            let step_flows: Vec<String> = declared.steps.iter().map(|step| step.flow.clone()).collect();
            include(&declared.name, &declared.flow, &step_flows)
        })
        .map(|declared| format!("{}/{}@{}", document.test_class_name, declared.name, lane_word(document)))
        .collect()
}

fn every_key(document: &SuiteDocument) -> Vec<String> {
    let mut keys = keys_of(document, |_, _, _| true);
    keys.sort();
    keys
}

fn command_of<'r>(result: &'r PlanResult, kind: CommandKind, lane: &str) -> &'r Command {
    result
        .commands
        .iter()
        .find(|command| command.kind == kind && command.title.contains(&format!("the {lane} lane")))
        .unwrap_or_else(|| panic!("no {kind:?} command for the {lane} lane in {:?}", result.commands))
}

fn widest(documents: &[SuiteDocument]) -> Option<SuiteDocument> {
    // A story suite: the caller walks the steps of its first scenario, and an authored suite has no steps.
    let widest = documents
        .iter()
        .filter(|document| document.profiles.iter().all(|profile| !profile.steps.is_empty()))
        .max_by_key(|document| document.profiles.len())?;
    if widest.profiles.len() < 2 {
        println!("skipped: no committed suite has two scenarios");
        return None;
    }
    Some(widest.clone())
}

/// Every flow a committed scenario tells or walks, and every implementation flow.
fn flows_of_documents(documents: &[SuiteDocument]) -> Vec<String> {
    let mut flows = BTreeSet::new();
    for document in documents {
        flows.extend(document.implementation_flows.iter().cloned());
        for declared in &document.profiles {
            flows.insert(declared.flow.clone());
            flows.extend(declared.steps.iter().map(|step| step.flow.clone()));
        }
    }
    flows.remove("");
    flows.into_iter().collect()
}

fn notes_of(result: &PlanResult) -> String {
    result.notes.join("\n")
}

// --- test results --------------------------------------------------------------------------------------------

/// A complete JUnit document with one case per scenario of a suite, the one named `failed` failing, and a case
/// named after no scenario when `class_level` is set.
fn junit_of(document: &SuiteDocument, failed: &str, class_level: bool) -> String {
    let class_name = format!("com.intellij.air.tests.flow.generated.{}", document.test_class_name);
    let mut cases = Vec::new();
    let mut failures = 0;
    for declared in &document.profiles {
        let body = if declared.name == failed {
            failures += 1;
            r#"><failure message="boom" type="java.lang.AssertionError">boom</failure></testcase>"#
        } else {
            "/>"
        };
        cases.push(format!(
            r#"<testcase classname="{class_name}" name="{}" time="1"{body}"#,
            declared.name
        ));
    }
    if class_level {
        cases.push(format!(
            r#"<testcase classname="{class_name}" name="scenarios()" time="1"><error message="factory" type="java.lang.IllegalStateException">factory</error></testcase>"#
        ));
        failures += 1;
    }
    format!(
        r#"<?xml version="1.0" encoding="UTF-8"?><testsuites><testsuite name="{class_name}" tests="{}" failures="{failures}" errors="0" skipped="0" time="1" timestamp="2026-09-23T10:00:00">{}</testsuite></testsuites>"#,
        cases.len(),
        cases.join("")
    )
}

fn example_manifest() -> Manifest {
    decode_manifest(&example_file(MANIFEST_FILE)).expect("the golden manifest decodes")
}

// --- the CLI -------------------------------------------------------------------------------------------------

#[derive(Parser)]
struct PlanCli {
    #[command(flatten)]
    args: PlanArgs,
}

/// Runs the CLI over the fixture checkout: exit code, stdout, stderr. A command line clap refuses answers clap's
/// own exit code, which is the usage code.
fn cli(repo: &Repo, arguments: &[&str], stdin: &[u8]) -> (u8, String, String) {
    let root = repo.root.to_string_lossy().into_owned();
    let argv = ["plan", "--repo", root.as_str()].into_iter().chain(arguments.iter().copied());
    let args = match PlanCli::try_parse_from(argv) {
        Ok(parsed) => parsed.args,
        Err(error) => {
            return (u8::try_from(error.exit_code()).unwrap_or(1), String::new(), error.to_string());
        }
    };
    let (mut stdout, mut stderr) = (Vec::new(), Vec::new());
    let code = run_plan(&args, &mut &stdin[..], &mut stdout, &mut stderr);
    (
        code,
        String::from_utf8_lossy(&stdout).into_owned(),
        String::from_utf8_lossy(&stderr).into_owned(),
    )
}
