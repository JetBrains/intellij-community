//! The loaded-editor run.

use pretty_assertions::assert_eq;

use super::*;
use crate::bench::record::{EDITOR_LOADED, EDITOR_LOADED_SPAN};
use crate::bench::testing::append_spans;

/// A loaded-editor run ends at the end of the first `async editor delayed actions` span, in ms from the process start,
/// and counts the classes before it.
#[test]
fn a_loaded_editor_run_ends_at_the_first_loaded_editor() {
    let (_dir, session) = fixture_session();
    let run = session.join("loaded-editor-run-01");
    avl_testkit::traces::copy_tree(&session.join("project-run-01"), &run);
    append_spans(&run, &[(EDITOR_LOADED_SPAN, 2890, 10), (EDITOR_LOADED_SPAN, 9000, 10)]);
    let record = collect(&run, &id(Arm::LOADED_EDITOR), LaunchFacts::default());
    assert_eq!(record.reason, None);
    assert_eq!(record.metrics.get(EDITOR_LOADED), Some(&2900.0));
    assert_eq!(record.metrics.get(&named_at(EDITOR_LOADED)), Some(&19.0));
}

/// A run without the span is not valid, and the reason says why a run can lack it.
#[test]
fn a_loaded_editor_run_without_an_editor_is_invalid() {
    let (_dir, session) = fixture_session();
    let run = session.join("loaded-editor-run-01");
    avl_testkit::traces::copy_tree(&session.join("project-run-01"), &run);
    let path = run.join("opentelemetry.json");
    let trace = std::fs::read_to_string(&path).expect("a trace");
    std::fs::write(&path, trace.replace(EDITOR_LOADED_SPAN, "another span")).expect("a trace");
    let record = collect(&run, &id(Arm::LOADED_EDITOR), LaunchFacts::default());
    assert_eq!(
        record.reason.as_deref(),
        Some("no async editor delayed actions span in opentelemetry.json: the project restored no text editor")
    );
}
