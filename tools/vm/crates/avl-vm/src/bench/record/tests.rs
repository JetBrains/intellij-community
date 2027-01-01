use std::collections::BTreeMap;
use std::path::Path;

use super::{
    CARGO_SYNC_LOG_MS, CARGO_SYNC_STARTED, CLASSES_HIDDEN, CLASSES_JAR, CLASSES_JDK, CLASSES_NAMED, CLASSES_PLATFORM, CLASSES_PLUGINS,
    DefineTimes, EDITOR_HIGHLIGHTED, EMPTY_STATE_BUILT, EMPTY_STATE_PREFIX, EMPTY_STATE_SPAN, FIND_DIALOG_SPAN, FIND_DIRECTORY_PREFIX,
    FIND_IN_DIRECTORY, FIND_IN_FILES, FIND_IN_FILES_END, FIND_SCRIPT_FILE, FIND_SEARCH_PREFIX, FindScript, JVM_LOADING_TIME,
    JVM_PROCESS_START, LaunchFacts, LoaderClasses, NO_PROJECT_DIRECTORY_LOG_LINE, PLUGIN_LOG_STACK_MS, PLUGIN_LOG_WRITE_MS, RunId, RunKind,
    RunRecord, TOTAL_DURATION, WELCOME_BECAME_VISIBLE, collect, find_results, named_at,
};
use crate::bench::arm::Arm;
use crate::bench::testing::{EMPTY_STATE_FIXTURE_SPANS, append_spans, empty_editor_run, fixture_session};

mod empty_editor;
mod loaded_editor;
mod loaders;
mod project;
mod scenarios;
mod welcome;

/// The plugin of the Markdown classes of the project fixture.
const MARKDOWN: &str = "org.intellij.plugins.markdown";

fn id(arm: Arm) -> RunId {
    RunId {
        arm,
        kind: RunKind::Measured,
        index: 1,
    }
}

/// The note of the non-modal fixture, whose profile is the one of the whole run.
const WHOLE_RUN_NOTE: &str = "cpu.collapsed is the whole-run profile, with the hold and the quit: the run has no cpu-gate.collapsed";
