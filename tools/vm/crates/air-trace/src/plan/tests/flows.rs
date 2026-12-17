//! The plan of a name and a flow: an unknown name, the scenarios of a flow and a dropped profile.

use pretty_assertions::assert_eq;

use super::*;

/// A name that is nothing the planner knows is unmapped with a reason, and the CLI says so with its own exit code
/// rather than with an empty success.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn an_unknown_name_is_unmapped_and_the_cli_exits_three() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let result = plan(&repo.root, vec![text("zz-no-such-thing")]);
    assert_eq!(result.unmapped.len(), 1, "{result:?}");
    assert_eq!(result.unmapped[0].reason, reason::UNKNOWN_NAME);
    assert_eq!(result.commands, []);

    let (code, stdout, stderr) = cli(&repo, &["--no-default-roots", "zz-no-such-thing"], b"");
    assert_eq!(code, 3, "the CLI exited {code}: {stdout}{stderr}");
    assert!(
        stdout.contains(&format!("zz-no-such-thing: {}", reason::UNKNOWN_NAME)),
        "the text does not name the reason: {stdout}"
    );
}

// --- flows and profiles --------------------------------------------------------------------------------------

/// A flow reaches every scenario that tells it or walks one of its steps, and every scenario of a suite whose story
/// flows implement it - whether it is named by its id or by its flow text, dropped or on disk.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn every_flow_reaches_the_scenarios_that_walk_or_implement_it() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let raw = suite_documents(&documents);
    for flow in flows_of_documents(&raw) {
        let mut want: Vec<String> = raw
            .iter()
            .flat_map(|document| {
                let implements = document.implementation_flows.contains(&flow);
                keys_of(document, |_, told, step_flows| {
                    implements || told == flow || step_flows.contains(&flow)
                })
            })
            .collect();
        want.sort();
        let by_id = plan(&repo.root, vec![text(&flow)]);
        assert_eq!(scenario_keys(&by_id), want, "the flow id {flow}");
        assert_eq!(by_id.read.len(), 1, "{flow}: {:?}", by_id.read);
        assert_eq!((by_id.read[0].kind, by_id.read[0].detail.as_str()), (Kind::Flow, flow.as_str()));
        // The generator's header line is what names the flow of a text, dropped or on disk.
        let flow_text = format!("# Air user flow, generated from Kotlin KDoc @flow* tags.\n\nflow        {flow}\n");
        let from_drop = plan(&repo.root, vec![dropped("downloaded.txt", flow_text.as_bytes())]);
        assert_eq!(scenario_keys(&from_drop), want, "the dropped text of {flow}");
        let on_disk = repo.write(&format!("plugins/air/docs/flows/{flow}.txt"), &flow_text);
        let from_disk = plan(&repo.root, vec![text(&on_disk.to_string_lossy())]);
        assert_eq!(scenario_keys(&from_disk), want, "the flow text of {flow} on disk");
    }
}

/// A flow with a text and no scenario is still a flow, and says why it plans nothing rather than being read as an
/// unknown name.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn a_flow_with_no_scenario_says_so() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    repo.write(
        "plugins/air/docs/flows/flow-zz-unscenarioed.txt",
        "flow        flow-zz-unscenarioed\n",
    );
    let result = plan(&repo.root, vec![text("flow-zz-unscenarioed")]);
    assert!(result.scenarios.is_empty(), "{result:?}");
    assert_eq!(result.unmapped.len(), 1, "{result:?}");
    assert_eq!(result.unmapped[0].reason, avl_affected::reason::FLOW_DECLARES_NO_SUITE);
}

/// A dropped suite document plans its own scenarios, as it reads, in its own lane.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn a_dropped_profile_plans_its_own_scenarios() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    for (name, content) in &documents {
        let document = avl_affected::catalog::parse_suite_document(content).expect("a suite document");
        let result = plan(&repo.root, vec![dropped(name, content)]);
        assert_eq!(scenario_keys(&result), every_key(&document), "{name}");
        assert_eq!(result.read[0].kind, Kind::Profile, "{name}");
    }
}
