//! What a `--lane` or a selector becomes. The UI lanes themselves are `avl_affected::lanes`.

use avl_affected::catalog::{SuiteDocument, documents_of_class, read_suite_documents};
use avl_affected::{air_area, air_areas, ui_lane, ui_lane_of_label, ui_lanes};
use avl_base::{Config, Exit, Refusal, Reporter};
use bt_core::modules::MODULE_NOT_MIGRATED;
use bt_core::runtime::read_dir_or_none;
use bt_core::{ResolutionInputs, Runtime, Selector, SelectorKind, resolve_selector};

use crate::daemon::run::selector_to_run_request;
use crate::lane::runtime::bt_runtime;
use avl_base::RefusalExt;

/// What a `--lane` or a selector became: the lane's content label, and the selectors and filters that the run request
/// gets.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub(crate) struct Selection {
    pub label: String,
    /// `None` for a selector, which names no lane at all. The lane daemon branches on it: a lane iteration runs the
    /// documents of its lane, and a selector iteration narrows them by class filter.
    pub lane: Option<String>,
    /// The JUnit selectors of the run request: the class or the method that a selector names. Empty for a whole lane.
    pub selectors: Vec<String>,
    /// The JUnit5 filters of the run request, `<option>=<value>`: the class filters of the suites, or the filter of a
    /// selector. Empty for a whole lane.
    pub junit5_filters: Vec<String>,
}

/// Answers what one UI lane runs, and refuses a lane a VM worker cannot. The lane daemon selects the documents of the
/// lane by its name, so a whole lane has no filter.
pub(crate) fn lane_selection(lane: &str) -> Result<Selection, Refusal> {
    let ui = ui_lane(lane)?;
    Ok(Selection {
        label: ui.label.to_owned(),
        lane: Some(ui.name.to_owned()),
        selectors: Vec::new(),
        junit5_filters: Vec::new(),
    })
}

/// Resolves a BT selector and refuses anything that is not one IDE UI target. The refusal names the host command, because
/// such a test needs no guest.
///
/// The runtime it resolves through spawns nothing but the pinned accio, so this reaches no Bazel and no VM: the
/// refusal below is decided from the checkout and its accio index.
pub(crate) fn resolve_selector_selection(settings: &Config, selector: &str, reporter: &Reporter) -> Result<Selection, Refusal> {
    let runtime = bt_runtime(settings.host_repo()?, reporter);
    resolve_selector_selection_in(&runtime, selector)
}

/// [`resolve_selector_selection`] through a given runtime, which a test fakes.
///
/// A class of a suite document runs in the lane of its document. No source file declares a generated class, so the
/// catalog answers it before `bt`'s resolver, which knows only the classes that a source file declares.
pub(crate) fn resolve_selector_selection_in(runtime: &dyn Runtime, selector: &str) -> Result<Selection, Refusal> {
    let classified = Selector::classify(selector).map_err(as_usage)?;
    if matches!(classified.kind, SelectorKind::SimpleName | SelectorKind::Fqn)
        && let Some(selection) = documented_class_selection(runtime, &classified)?
    {
        return Ok(selection);
    }
    let inputs = ResolutionInputs::new(runtime, air_areas());
    let resolution = match resolve_selector(runtime, &classified, &inputs) {
        Ok(resolution) => resolution,
        // A module whose tests do not run under Bazel holds no UI-lane test either, so the migration that `bt` names
        // would not let a VM worker run it. The host runs it, and the message of `bt` names how.
        Err(refused) if refused.code == MODULE_NOT_MIGRATED => {
            return Err(Refusal::usage(format!(
                "{selector} is no test of a UI lane; {}. On the host: {}",
                lane_targets_text(),
                refused.message
            )));
        }
        Err(refused) => return Err(as_usage(refused)),
    };
    let label = match resolution.labels.as_slice() {
        [label] if !resolution.multi_target && ui_lane_of_label(label).is_some() => label.clone(),
        labels => {
            return Err(Refusal::usage(format!(
                "{selector} resolves to {}; {}. Run it on the host: ./community/tools/bt.cmd {selector}",
                labels.join(", "),
                lane_targets_text()
            )));
        }
    };
    // The same selection Bazel would apply: the test filter wins over the package of the target.
    let (selectors, junit5_filters) = match resolution.filter.filter(|filter| !filter.is_empty()) {
        Some(filter) => selector_to_run_request(&filter),
        None => (
            Vec::new(),
            resolution
                .include_package
                .map(|package| format!("include-package={package}"))
                .into_iter()
                .collect(),
        ),
    };
    Ok(Selection {
        label,
        lane: None,
        selectors,
        junit5_filters,
    })
}

/// The selection of a class that a suite document names: the label of the lane of its document, and the class, or the
/// method, as the filter. `None` for a class that no document names, and for a catalog directory that holds no
/// document yet. Two documents of one simple name are a usage refusal that names both.
fn documented_class_selection(runtime: &dyn Runtime, selector: &Selector) -> Result<Option<Selection>, Refusal> {
    let area = air_area();
    let catalog = area.catalog().map_err(as_usage)?;
    let holds_documents = read_dir_or_none(runtime, catalog.flow_profile_dir)
        .is_some_and(|entries| entries.iter().any(|entry| !entry.is_dir && entry.name.ends_with(".json")));
    if !holds_documents {
        return Ok(None);
    }
    let documents = read_suite_documents(runtime, area).map_err(as_usage)?;
    let lane_label = |document: &SuiteDocument| -> Result<&'static str, Refusal> {
        let lane = document.lane_name(area.lanes()).ok_or_else(|| {
            Refusal::usage(format!(
                "the suite {} of {} declares the lane {}, which no UI lane runs",
                document.suite,
                document.test_class(),
                document.lane
            ))
        })?;
        Ok(ui_lane(lane)?.label)
    };
    let document = match documents_of_class(&documents, &selector.name).as_slice() {
        [] => return Ok(None),
        [document] => *document,
        several => {
            return Err(Refusal::usage(format!(
                "{} classes named {}; pass the fully-qualified name:\n{}",
                several.len(),
                selector.name,
                several
                    .iter()
                    .map(|document| format!("  {}", document.test_class()))
                    .collect::<Vec<_>>()
                    .join("\n")
            )));
        }
    };
    let label = lane_label(document)?.to_owned();
    let filter = match &selector.method {
        Some(method) => format!("{}#{method}", document.test_class()),
        None => document.test_class().to_owned(),
    };
    let (selectors, junit5_filters) = selector_to_run_request(&filter);
    Ok(Some(Selection {
        label,
        lane: None,
        selectors,
        junit5_filters,
    }))
}

/// The sentence of a refusal of a selector outside the UI lanes that names what a VM worker runs.
fn lane_targets_text() -> String {
    format!(
        "a VM worker runs only the IDE UI targets ({})",
        ui_lanes().iter().map(|lane| lane.label).collect::<Vec<_>>().join(", ")
    )
}

/// Folds a `bt` refusal into the controller's `usage`.
///
/// A selector this controller declines to run is the caller's invocation being wrong whichever way `bt` declined it.
/// A refusal that the bridge maps to the controller's usage exit passes through unchanged, code and details included:
/// `no_affected_suite` for a flow no suite covers is the same answer on the host and here. Every other refusal of
/// `bt`, such as `bt_infra`, becomes `usage` with its message.
pub(crate) fn as_usage(refused: bt_core::Refusal) -> Refusal {
    let refusal = avl_affected::refusal(refused);
    if refusal.exit == Exit::USAGE {
        refusal
    } else {
        Refusal::usage(refusal.message)
    }
}

#[cfg(test)]
#[cfg(unix)]
mod tests;
