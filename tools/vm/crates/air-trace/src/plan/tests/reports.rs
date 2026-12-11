//! The plan of a JUnit document, a report envelope and a bundle.

use pretty_assertions::assert_eq;

use super::*;

/// A JUnit document plans the scenario whose case failed; a case that names no scenario is the suite failing
/// around them and plans all of them; a green document plans every case it holds.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn a_junit_document_plans_what_failed() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let Some(document) = widest(&suite_documents(&documents)) else {
        return;
    };
    let lane = lane_word(&document);
    let failed = &document.profiles[1].name;

    let result = plan(&repo.root, vec![dropped("test.xml", junit_of(&document, failed, false).as_bytes())]);
    assert_eq!(
        scenario_keys(&result),
        vec![format!("{}/{failed}@{lane}", document.test_class_name)]
    );
    assert_eq!(result.read[0].kind, Kind::Junit);
    assert!(result.read[0].detail.starts_with("1 failed"), "{:?}", result.read);

    let all = every_key(&document);
    let class_level = plan(&repo.root, vec![dropped("test.xml", junit_of(&document, "", true).as_bytes())]);
    assert_eq!(scenario_keys(&class_level), all, "a class-level failure plans every scenario");
    let green = plan(&repo.root, vec![dropped("test.xml", junit_of(&document, "", false).as_bytes())]);
    assert_eq!(scenario_keys(&green), all, "a green document plans every case");
    assert!(green.read[0].detail.contains("nothing failed"), "{:?}", green.read);

    // A truncated document is read for what it holds, and says so.
    let whole = junit_of(&document, failed, false);
    let truncated = &whole[..whole.rfind("</testsuite>").expect("the document closes its suite")];
    let cut = plan(&repo.root, vec![dropped("test.xml", truncated.as_bytes())]);
    assert!(
        scenario_keys(&cut).contains(&format!("{}/{failed}@{lane}", document.test_class_name)),
        "a truncated document planned {:?}",
        scenario_keys(&cut)
    );
    assert!(notes_of(&cut).contains("truncated"), "{:?}", cut.notes);
}

/// A persisted run report whose one failure is a scenario of the document.
fn failed_report(document: &SuiteDocument, scenario: &str, traces: Vec<TraceArchive>) -> RunReport {
    let class_name = format!("com.intellij.air.tests.flow.generated.{}", document.test_class_name);
    RunReport {
        iteration_id: "iter-plan-1".to_owned(),
        daemon_run_id: "run-ui-daemon-plan".to_owned(),
        daemon_boot_stamp: "boot-1".to_owned(),
        selection: format!("lane {}", lane_word(document)),
        status: report::Status::Failed,
        started_at: "2026-09-23T10:00:00Z".to_owned(),
        completed_at: "2026-09-23T10:05:00Z".to_owned(),
        duration_ms: 300_000.0,
        failures: vec![Failure {
            class_name: Some(class_name),
            test_name: scenario.to_owned(),
            kind: FailureKind::Test,
            r#type: None,
            message: "boom".to_owned(),
            detail: None,
            relevant_frames: Vec::new(),
            message_truncated: false,
            detail_truncated: false,
        }],
        trace_archives: traces,
        ..RunReport::default()
    }
}

/// A `vm.cmd` envelope plans its failures, and names the bundles of the traces archive its report names. Found
/// wherever the report sits: a red run's `error.details`, after the NDJSON progress `--stream` writes.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn a_report_envelope_plans_its_failures_and_names_its_traces() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let Some(document) = widest(&suite_documents(&documents)) else {
        return;
    };
    let scenario = &document.profiles[0].name;
    let manifest = example_manifest();
    let entry = bundle_path(&manifest.run_id, &manifest.test_class, &manifest.scenario);
    let archive = zip_of(&[
        (&format!("{entry}/{MANIFEST_FILE}"), &example_file(MANIFEST_FILE)),
        (&format!("{entry}/{SPANS_FILE}"), &example_file(SPANS_FILE)),
    ]);
    let mut report = failed_report(
        &document,
        scenario,
        vec![TraceArchive {
            path: archive.path.to_string_lossy().into_owned(),
            bytes: 1,
            bundles: Vec::new(),
        }],
    );
    let class_name = report.failures[0].class_name.clone().expect("the failure names its class");
    let envelope = json!({
        "schemaVersion": 1, "ok": false, "command": "run",
        "error": {"code": "tests_failed", "message": "1 test(s) failed",
            "details": {"report": report, "reproduce": [format!("run {class_name}")]}},
    });
    let streamed = format!("{}\n{envelope}", r#"{"schemaVersion":1,"event":"progress","message":"building"}"#);

    let result = plan(&repo.root, vec![dropped("vm-run.err", streamed.as_bytes())]);
    let lane = lane_word(&document);
    assert_eq!(
        scenario_keys(&result),
        vec![format!("{}/{scenario}@{lane}", document.test_class_name)]
    );
    assert_eq!(result.read[0].kind, Kind::Report);
    // The server names a zip by its real path, and so does the planner: on macOS the temporary directory is reached
    // through `/var`, a link to `/private/var`.
    let real_archive = fscopy::resolve_links(&archive.path).expect("resolve the archive");
    assert_eq!(result.bundles.len(), 1, "{:?}", result.bundles);
    let bundle = &result.bundles[0];
    assert_eq!(bundle.source.path, real_archive.to_string_lossy());
    assert_eq!(bundle.source.entry, format!("{entry}/"));
    assert_eq!(bundle.scenario, manifest.scenario);
    assert_eq!(bundle.status(), manifest.status.as_str());

    // The persisted report alone is the same answer, and an archive this machine lacks is named as missing.
    let gone = tempfile::TempDir::new().expect("a temporary directory");
    report.trace_archives = vec![TraceArchive {
        path: gone.path().join("gone.zip").to_string_lossy().into_owned(),
        bytes: 1,
        bundles: Vec::new(),
    }];
    let persisted = serde_json::to_string(&report).expect("a report serializes");
    let alone = plan(&repo.root, vec![dropped("iter-plan-1.json", persisted.as_bytes())]);
    assert_eq!(alone.scenarios.len(), 1, "{:?}", scenario_keys(&alone));
    assert_eq!(alone.bundles.len(), 1);
    assert_eq!(alone.bundles[0].status(), BUNDLE_MISSING);
    let answered = serde_json::to_value(&alone).expect("a plan serializes");
    assert_eq!(answered["bundles"][0]["status"], BUNDLE_MISSING);

    // A report that fails its own schema is refused as the wire refuses it, not guessed at.
    let broken = persisted.replacen(r#""status":"failed""#, r#""status":"green""#, 1);
    let refused = plan(&repo.root, vec![dropped("iter-plan-1.json", broken.as_bytes())]);
    assert!(!refused.unmapped.is_empty(), "{refused:?}");
    assert_eq!(refused.unmapped[0].reason, reason::UNREADABLE);
}

// --- bundles -------------------------------------------------------------------------------------------------

/// A bundle is opened, not re-recorded: it plans no scenario and no command, and is named with its manifest's
/// identity whether it is a directory, a zip, or one of its files dropped.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn a_bundle_is_opened_and_plans_nothing() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let example = example_bundle();
    let manifest = example_manifest();
    let check = |what: &str, result: &PlanResult| {
        assert!(
            result.scenarios.is_empty() && result.commands.is_empty(),
            "{what} planned {result:?}"
        );
        assert_eq!(result.bundles.len(), 1, "{what} named {:?}", result.bundles);
        let bundle = &result.bundles[0];
        assert_eq!(
            (&bundle.test_class, &bundle.scenario, &bundle.run_id),
            (&manifest.test_class, &manifest.scenario, &manifest.run_id),
            "{what}"
        );
        assert_eq!(result.read.len(), 1, "{what} was read as {:?}", result.read);
        assert_eq!(result.read[0].kind, Kind::Bundle, "{what}");
    };
    let directory = plan(&repo.root, vec![text(&example.to_string_lossy())]);
    check("the bundle directory", &directory);
    assert_eq!(directory.bundles[0].status(), manifest.status.as_str());
    check(
        "its spans.jsonl on disk",
        &plan(&repo.root, vec![text(&example.join(SPANS_FILE).to_string_lossy())]),
    );
    check(
        "a dropped bundle.json",
        &plan(&repo.root, vec![dropped(MANIFEST_FILE, &example_file(MANIFEST_FILE))]),
    );
    let spans = plan(&repo.root, vec![dropped(SPANS_FILE, &example_file(SPANS_FILE))]);
    check("a dropped spans.jsonl", &spans);
    assert_eq!(spans.bundles[0].status, Status::Truncated, "a spans file read alone is truncated");
    assert_eq!(spans.bundles[0].source.kind, SourceKind::File);

    // Bazel's `outputs.zip` holds the root itself, and the layout under it names a bundle whose manifest never got
    // written.
    let entry = format!(
        "{ROOT_DIR_NAME}/{}",
        bundle_path(&manifest.run_id, &manifest.test_class, &manifest.scenario)
    );
    let archive = zip_of(&[(&format!("{entry}/{SPANS_FILE}"), &example_file(SPANS_FILE))]);
    let zipped = plan(&repo.root, vec![text(&archive.path.to_string_lossy())]);
    check("an outputs.zip", &zipped);
    assert_eq!(zipped.bundles[0].status, Status::Truncated);
    assert_eq!(zipped.bundles[0].source.entry, format!("{entry}/"));
    let content = std::fs::read(&archive.path).expect("read the zip");
    check("a dropped zip", &plan(&repo.root, vec![dropped("outputs.zip", &content)]));

    let empty = zip_of(&[("readme.txt", b"nothing here")]);
    let result = plan(&repo.root, vec![text(&empty.path.to_string_lossy())]);
    assert_eq!(result.unmapped.len(), 1, "{result:?}");
    assert_eq!(result.unmapped[0].reason, reason::NO_BUNDLE);
    assert_eq!(manifest.status, BundleStatus::Passed, "the golden bundle passed");
}
