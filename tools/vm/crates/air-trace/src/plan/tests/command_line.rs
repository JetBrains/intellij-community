//! The command line of the planner: its formats, its standard input and the bundles on disk.

use pretty_assertions::assert_eq;

use super::*;

/// The CLI answers JSON with `--json` and text otherwise, and reads standard input for `-`.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn the_cli_answers_json_text_and_standard_input() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let document = suite_documents(&documents).remove(0);
    // `--no-default-roots` keeps the answer to the checkout: the default roots are this machine's traces.
    let (code, stdout, stderr) = cli(&repo, &["--json", "--no-default-roots", &document.test_class_name], b"");
    assert_eq!(code, 0, "{stderr}");
    let decoded: Value = serde_json::from_str(&stdout).expect("the JSON answer decodes");
    assert_eq!(decoded["classes"], json!([document.test_class_name]));
    assert_eq!(decoded["commands"].as_array().map(Vec::len), Some(2));
    for field in [
        r#""read":"#,
        r#""lanes":"#,
        r#""unmapped": []"#,
        r#""bundles": []"#,
        r#""existing": []"#,
        r#""notes":"#,
    ] {
        assert!(
            stdout.contains(field),
            "the JSON answer lacks {field}, which is always present: {stdout}"
        );
    }

    let (code, text, stderr) = cli(&repo, &["--no-default-roots", &document.test_class_name], b"");
    assert_eq!(code, 0, "{stderr}");
    assert!(text.contains(&format!("vm: the {} lane", lane_word(&document))), "{text}");
    assert!(text.contains("# takes your screen"), "{text}");
    assert!(text.contains(&format!("bt.cmd {}", document.test_class_name)), "{text}");

    let junit = junit_of(&document, &document.profiles[0].name, false);
    let (code, stdout, stderr) = cli(&repo, &["--json", "--no-default-roots", "-"], junit.as_bytes());
    assert_eq!(code, 0, "{stderr}");
    assert!(
        stdout.contains(r#""as": "junit""#),
        "standard input was not read as the JUnit document it is: {stdout}"
    );

    let (code, _, _) = cli(&repo, &["--frobnicate"], b"");
    assert_eq!(code, 2, "an unknown option");
    let (code, _, _) = cli(&repo, &[], b"");
    assert_eq!(code, 2, "no input");
}

/// The CLI names the bundles already on this machine for the scenarios it plans, as the server's planner route
/// does. Here the golden bundle is zipped the way Bazel zips a test's outputs, under a root given with `--root`; the
/// default roots stay out, so the suite reads nothing of the machine it runs on.
#[test]
#[cfg_attr(
    windows,
    ignore = "the Windows CI host cannot fetch the jar of the suite documents (plan community/tools/vm/docs/a-windows-host-runs-the-controller-natively-plan.md)"
)]
fn the_cli_lists_the_bundles_already_on_disk_for_its_scenarios() {
    let documents = documents_or_skip!();
    let repo = fixture_repo(&documents);
    let manifest = example_manifest();
    let flow = manifest.flow.clone().expect("the golden bundle tells a flow");
    let entry = format!(
        "{ROOT_DIR_NAME}/{}",
        bundle_path(&manifest.run_id, &manifest.test_class, &manifest.scenario)
    );
    let archive = zip_of(&[
        (&format!("{entry}/{MANIFEST_FILE}"), &example_file(MANIFEST_FILE)),
        (&format!("{entry}/{SPANS_FILE}"), &example_file(SPANS_FILE)),
    ]);
    let root = archive
        .path
        .parent()
        .expect("the zip has a directory")
        .to_string_lossy()
        .into_owned();
    let arguments = ["--no-default-roots", "--root", root.as_str(), flow.as_str()];

    let (code, stdout, stderr) = cli(&repo, &[&["--json"][..], &arguments[..]].concat(), b"");
    assert_eq!(code, 0, "{stderr}");
    let result: Value = serde_json::from_str(&stdout).expect("the JSON answer decodes");
    let key = json!({"testClass": manifest.test_class, "scenario": manifest.scenario, "flow": flow, "lane": "ui"});
    assert!(
        result["scenarios"].as_array().is_some_and(|scenarios| scenarios.contains(&key)),
        "the flow {flow} planned {}, which lacks the golden bundle's scenario",
        result["scenarios"]
    );
    let existing = result["existing"].as_array().expect("existing is a list");
    assert_eq!(existing.len(), 1, "{existing:?}");
    assert_eq!(existing[0]["runId"], json!(manifest.run_id));
    assert_eq!(existing[0]["source"]["kind"], json!("zip"));
    assert_eq!(existing[0]["source"]["entry"], json!(format!("{entry}/")));
    assert_eq!(result["bundles"], json!([]), "a flow names no bundle itself");

    let (code, text, stderr) = cli(&repo, &arguments, b"");
    assert_eq!(code, 0, "{stderr}");
    assert!(
        text.contains("1 bundle(s) of these scenarios on this machine, newest first:") && text.contains(&manifest.run_id),
        "the text answer does not list the bundle on disk:\n{text}"
    );

    let elsewhere = tempfile::TempDir::new().expect("a temporary directory");
    let empty_root = elsewhere.path().to_string_lossy().into_owned();
    let (code, stdout, _) = cli(&repo, &["--json", "--no-default-roots", "--root", &empty_root, &flow], b"");
    assert_eq!(code, 0);
    assert!(
        stdout.contains(r#""existing": []"#),
        "a root without the scenario's bundles answered {stdout}"
    );
}
