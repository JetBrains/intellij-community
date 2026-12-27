// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{Format, Gate, Request, check_args, combine_exit_codes, duplicates_args, parse, tools_dir};
use crate::accio::IndexSource;
use crate::facts::Facts;
use crate::scope::Scope;
use std::fs;
use std::path::Path;

fn args(values: &[&str]) -> Vec<String> {
    values.iter().map(|value| (*value).to_owned()).collect()
}

fn request(gate: Gate) -> Request {
    Request {
        system: "plugins/air".to_owned(),
        gate,
    }
}

#[test]
fn the_system_and_the_flag_are_read_in_either_order() {
    assert_eq!(parse(&args(&["plugins/air/", "--unused"])), Ok(request(Gate::Unused)));
    assert_eq!(parse(&args(&["--unused", "plugins/air"])), Ok(request(Gate::Unused)));
    assert_eq!(parse(&args(&["plugins/air", "--check"])), Ok(request(Gate::Check)));
    assert_eq!(parse(&args(&["--check", "plugins/air/"])), Ok(request(Gate::Check)));
    assert_eq!(parse(&args(&["plugins/air", "--index"])), Ok(request(Gate::Index)));
    assert_eq!(parse(&args(&["--index", "plugins/air"])), Ok(request(Gate::Index)));
    assert_eq!(parse(&args(&["plugins/air"])), Ok(request(Gate::CopyPaste)));
}

#[test]
fn the_check_of_a_change_takes_an_optional_base() {
    assert_eq!(
        parse(&args(&["--changed", "plugins/air"])),
        Ok(request(Gate::Changed { base: None }))
    );
    assert_eq!(
        parse(&args(&["plugins/air", "--base", "abc123", "--changed"])),
        Ok(request(Gate::Changed {
            base: Some("abc123".to_owned())
        }))
    );
}

#[test]
fn a_wrong_command_line_answers_the_usage() {
    let wrong_lines: [&[&str]; 14] = [
        &[],
        &["--unused"],
        &["a", "b"],
        &["--fast", "a"],
        &["/"],
        &["a", "--unused", "--check"],
        &["--check", "a", "--check"],
        &["a", "--changed", "--unused"],
        &["a", "--base", "abc"],
        &["a", "--changed", "--base"],
        &["a", "--changed", "--base", "--check"],
        &["a", "--changed", "--base", "x", "--base", "y"],
        &["a", "--index", "--check"],
        &["--index"],
    ];
    for wrong in wrong_lines {
        let error = parse(&args(wrong)).expect_err("a wrong command line");
        assert!(error.contains("usage: code-gates.cmd"), "{wrong:?}: {error}");
    }
}

fn facts(json: &str) -> Facts {
    Facts::parse(json).expect("facts")
}

#[test]
fn the_copy_paste_check_runs_accio_with_the_guide_and_the_format_of_the_build() {
    let scope = Scope::of(
        Path::new("/c/plugins/x"),
        &facts(r#"{"duplicateScopes": [".", "!**/gen/**"], "duplicateLanguages": ["java"]}"#),
    )
    .expect("a scope");
    let common = "duplicates --scope /c/plugins/x/ --scope !**/gen/** --scope *.java --lang java --match exact --no-baseline";
    assert_eq!(
        duplicates_args(&scope, None, "See the guide.", None, Format::TeamCity),
        args(&[
            "duplicates",
            "--scope",
            "/c/plugins/x/",
            "--scope",
            "!**/gen/**",
            "--scope",
            "*.java",
            "--lang",
            "java",
            "--match",
            "exact",
            "--no-baseline",
            "--guide",
            "See the guide.",
            "--format",
            "teamcity"
        ])
    );
    assert_eq!(
        duplicates_args(&scope, None, "", Some("abc"), Format::Text).join(" "),
        format!("{common} --changed --base abc --limit 100000 --format text --exit-code")
    );
}

#[test]
fn the_accio_check_reads_the_rules_of_the_system_and_needs_libraries_on_the_prebuilt_index() {
    let system = Path::new("/c/build/rust-tools");
    let facts = facts(r#"{"checkScopes": [".", "../dist-tools", "!**/testdata/**"]}"#);
    let common = "check --rules /c/build/rust-tools/code-rules.toml --scope /c/build/rust-tools --scope /c/build/dist-tools \
                  --scope !**/testdata/**";
    assert_eq!(
        check_args(system, &facts, None, IndexSource::Prebuilt, Format::TeamCity).join(" "),
        format!("{common} --libraries required --format teamcity")
    );
    assert_eq!(
        check_args(system, &facts, None, IndexSource::Shared, Format::Text).join(" "),
        format!("{common} --limit 100000 --format text")
    );
    assert_eq!(
        check_args(system, &facts, Some("abc123"), IndexSource::Shared, Format::Text).join(" "),
        format!("{common} --changed --base abc123 --limit 100000 --format text")
    );
}

#[test]
fn combined_exit_codes_prefer_errors_over_violations() {
    assert_eq!(combine_exit_codes(0, 0), 0);
    assert_eq!(combine_exit_codes(0, 4), 4);
    assert_eq!(combine_exit_codes(4, 0), 4);
    assert_eq!(combine_exit_codes(4, 4), 4);
    assert_eq!(combine_exit_codes(5, 0), 5);
    assert_eq!(combine_exit_codes(0, 5), 5);
    assert_eq!(combine_exit_codes(5, 4), 5);
    assert_eq!(combine_exit_codes(4, 5), 5);
    assert_eq!(combine_exit_codes(78, 4), 78);
    assert_eq!(combine_exit_codes(4, 78), 78);
    assert_eq!(combine_exit_codes(1, 5), 1);
}

#[test]
fn the_wrappers_are_in_community_tools_of_an_ultimate_checkout() {
    let ultimate = tempfile::tempdir().expect("a directory");
    fs::create_dir_all(ultimate.path().join("community/tools")).expect("community/tools");
    assert_eq!(tools_dir(ultimate.path()), ultimate.path().join("community/tools"));
    let community = tempfile::tempdir().expect("a directory");
    assert_eq!(tools_dir(community.path()), community.path().join("tools"));
}

#[test]
fn the_renamed_scan_reads_the_production_code_of_its_languages_from_its_threshold() {
    let facts = facts(r#"{"duplicateLanguages": ["java", "rust"], "duplicateRenamed": {"languages": ["rust"], "minTokens": 80}}"#);
    let renamed = facts.duplicate_renamed.as_ref().expect("the renamed scan");
    let scope = Scope::of_languages(Path::new("/c/plugins/x"), &facts, &renamed.languages).expect("a scope");
    assert_eq!(
        duplicates_args(&scope, Some(renamed.min_tokens), "", Some("abc"), Format::Text).join(" "),
        "duplicates --scope /c/plugins/x/ --scope *.rs --lang rust --match renamed --no-tests --min-tokens 80 \
         --no-baseline --changed --base abc --limit 100000 --format text --exit-code"
    );
}
