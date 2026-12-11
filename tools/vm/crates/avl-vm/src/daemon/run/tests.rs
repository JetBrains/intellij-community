use std::fs;
use std::path::Path;

use avl_host_testkit::refusal;
use avl_wire::daemon::WatchdogState;
use clap::Parser;
use serde_json::{Value, json};
use tokio_util::sync::CancellationToken;

use super::*;
use crate::daemon::build::PluginFile;
use crate::daemon::fixture::Fixture;
use crate::daemon::testing::{ndjson_line, run_started_record, summary_record};

mod execution;
mod parse;
mod push;

/// `vm run`, as far as its own options go.
#[derive(Parser, Debug)]
struct Probe {
    #[command(flatten)]
    run: RunArgs,
}

fn parsed(argv: &[&str]) -> RunArgs {
    Probe::try_parse_from(std::iter::once("run").chain(argv.iter().copied()))
        .unwrap_or_else(|error| panic!("{argv:?} did not parse: {error}"))
        .run
}

fn rejected(argv: &[&str]) -> String {
    match Probe::try_parse_from(std::iter::once("run").chain(argv.iter().copied())) {
        Ok(probe) => panic!("{argv:?} parsed as {:?}", probe.run),
        Err(error) => error.to_string(),
    }
}

/// A fixture with a healthy daemon seeded, and the build it was seeded for.
async fn executing() -> (Fixture, PreparedBuild, HostState) {
    let fixture = Fixture::new().await;
    let prep = fixture.prepared().await;
    let state = fixture.seed_healthy_daemon(&prep);
    (fixture, prep, state)
}

const FLOW_PROFILE_DIR: &str = "plugins/air/tests/integration/flow-profiles/resources/flow-profiles";
const FLOW_TEXT_DIR: &str = "plugins/air/docs/flows";

pub(crate) fn write(root: &Path, relative: &str, content: &str) {
    let path = root.join(relative);
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, content).unwrap();
}

fn suite_document(suite: &str, lane: &str, class_name: &str, flow: &str, steps: &str) -> String {
    format!(
        r#"{{"suite": "{suite}", "lane": "{lane}", "testClassName": "{class_name}", "modules": [], "implementationFlows": [], "profiles": [{{"name": "{suite}-one", "flow": "{flow}", "steps": [{steps}]}}]}}"#
    )
}

/// The suite documents and story-flow text a flow or a suite selector reads: two UI suites and one GUI-chat suite of
/// one flow, one suite of a second flow, and one story flow with no suite at all.
pub(crate) fn suite_catalog(root: &Path) {
    let document = |suite: &str, lane: &str, class_name: &str, flow: &str| {
        write(
            root,
            &format!("{FLOW_PROFILE_DIR}/{suite}.json"),
            &suite_document(suite, lane, class_name, flow, &format!(r#"{{"flow": "{flow}"}}"#)),
        );
    };
    document("rename-session", "UI", "AirRenameSessionGeneratedFlowUiTest", "flow-rename-session");
    document(
        "new-session-native",
        "UI",
        "AirNewSessionNativeGeneratedFlowUiTest",
        "flow-new-session",
    );
    document(
        "new-session-shell",
        "UI",
        "AirNewSessionShellGeneratedFlowUiTest",
        "flow-new-session",
    );
    document(
        "new-session-chat",
        "GUI_CHAT",
        "AirNewSessionChatGeneratedFlowUiTest",
        "flow-new-session",
    );
    for flow in ["flow-rename-session", "flow-new-session", "flow-java-to-kotlin"] {
        write(root, &format!("{FLOW_TEXT_DIR}/{flow}.txt"), &format!("{flow}\n"));
    }
}

/// Adds `flow-three-lanes` to [`suite_catalog`]: one suite in each of the three lanes.
pub(crate) fn three_lane_catalog(root: &Path) {
    suite_catalog(root);
    for (suite, lane, class_name) in [
        ("three-lanes-ui", "UI", "AirThreeLanesUiGeneratedFlowUiTest"),
        ("three-lanes-real", "UI_REAL", "AirThreeLanesRealGeneratedFlowUiTest"),
        ("three-lanes-chat", "GUI_CHAT", "AirThreeLanesChatGeneratedFlowUiTest"),
    ] {
        write(
            root,
            &format!("{FLOW_PROFILE_DIR}/{suite}.json"),
            &suite_document(suite, lane, class_name, "flow-three-lanes", ""),
        );
    }
}
