// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Tests of the path and the number form of the merged trace.

use super::*;

/// An absent `--out` writes to `DEFAULT_TRACE_OUTPUT`, and both paths get their directory.
#[test]
fn the_default_merged_trace_lands_under_out() {
    let root = TempDir::new();
    let root = root.path();
    // Compressed, so that the profile is not one of the `.json` files that the test looks for below.
    let profile_file = craft_profile(root, FIXTURE_START_MILLIS, true, true);
    write_span_file(
        root,
        "bazel-out/cfg/bin/build/frag.jar.spans.json",
        span_file_text("assemble distribution", &[span("aa", "", "layout platform", 1_200_000, 3_000_000)]),
    );
    let workspace = Workspace { root: root.to_path_buf() };
    // The temporary root holds no `out/`, so this also covers its creation.
    let options = TraceOptions {
        profile: Some(profile_file),
        spans: Some(root.join("bazel-out")),
        out: None,
        json: None,
    };
    assert_eq!(trace(&workspace, &options).unwrap(), 0);
    let written = crate::bazel::join_slash(root, DEFAULT_TRACE_OUTPUT);
    assert_eq!(written.parent().unwrap(), root.join("out"));
    assert!(fs::metadata(&written).unwrap().len() > 0);
    for entry in fs::read_dir(root).unwrap() {
        let entry = entry.unwrap();
        assert!(
            entry.file_type().unwrap().is_dir() || !entry.file_name().to_string_lossy().ends_with(".json"),
            "the default left {:?} in the repository root",
            entry.file_name()
        );
    }

    // Both named paths get their directory too.
    let named = root.join("somewhere").join("merged.json");
    let summary = root.join("elsewhere").join("summary.json");
    let options = TraceOptions {
        out: Some(named.clone()),
        json: Some(summary.clone()),
        ..options
    };
    trace(&workspace, &options).unwrap();
    for path in [&named, &summary] {
        assert!(path.exists(), "nothing written at {}", path.display());
    }
    // The summary JSON is the report, with these top-level keys in this order.
    let report: Value = serde_json::from_slice(&fs::read(&summary).unwrap()).unwrap();
    let keys: Vec<&str> = report.as_object().unwrap().keys().map(String::as_str).collect();
    assert_eq!(
        keys,
        [
            "profile",
            "trace_id",
            "spans_root",
            "span_files",
            "critical_path_unattributed",
            "mnemonics",
            "span_names",
            "envelope",
            "critical_path_envelope",
            "unjoined",
            "merged_trace"
        ]
    );
    let share = report["mnemonics"][2]["critical_path_share"].as_f64().unwrap();
    assert!((share - 500_000.0 / 6_500_030.0).abs() < 1e-12, "{share}");
    assert_eq!(report["span_files"]["joined"], 1);
}

/// The summary writes a share in the float form of `serde_json`, which always has a fraction or an exponent. A mnemonic
/// with 300 us on a critical path of 60 s has a share of 5e-6, so a real build writes such a share.
#[test]
fn a_share_is_written_in_the_float_form_of_serde_json() {
    let share = |value: f64| {
        let row = MnemonicRow {
            critical_path_share: value,
            ..MnemonicRow::default()
        };
        let text = serde_json::to_string(&row).unwrap();
        text[text.rfind(':').unwrap() + 1..text.len() - 1].to_owned()
    };
    for (value, text) in [(0.0, "0.0"), (1.0, "1.0"), (0.25, "0.25"), (0.1234567, "0.1234567"), (5e-6, "5e-6")] {
        assert_eq!(share(value), text, "{value:e}");
    }
}
