use pretty_assertions::assert_eq;

use super::*;
use crate::fake::{
    AFFECTED_LEAF, AFFECTED_LEAF_LABEL, AFFECTED_QUERY_EXPRESSION, AFFECTED_READER, AFFECTED_TEST, AFFECTED_UNDECLARED_READER, FakeRuntime,
    affected_labels, affected_tree, answer_affected_query, area, lanes, refusal,
};
use crate::lanes::LaneSpec;

const MERGE_BASE: &str = "base0123456789";

fn fast() -> &'static LaneSpec {
    lanes().get("fast").expect("the fixture declares the fast lane")
}

/// The selection of the fast lane for `paths` changed since [`MERGE_BASE`].
fn select_fast(fake: &FakeRuntime, paths: &[&str]) -> Selection {
    fake.set_changed(DEFAULT_BASE, MERGE_BASE, paths);
    let change = read_change(fake, None, "--affected").expect("the change reads");
    let lane = fast();
    let scope = TargetScope {
        universe: &lane.targets,
        flags: &lane.extra,
        area: Some(area()),
        own_package_tags: &[],
    };
    select(fake, &scope, change, None).expect("the selection answers")
}

fn selected_labels(selection: &Selection) -> Vec<String> {
    match &selection.scope {
        Scope::Targets(labels) => labels.clone(),
        Scope::WholeScope { path, reason } => panic!("the whole scope for {path}: {reason}"),
    }
}

fn expression(fake: &FakeRuntime) -> String {
    fake.state()
        .files
        .get(AFFECTED_QUERY_EXPRESSION)
        .cloned()
        .unwrap_or_else(|| panic!("no query expression was written"))
}

fn queries(fake: &FakeRuntime) -> usize {
    fake.spawned().iter().filter(|argv| argv.iter().any(|arg| arg == "query")).count()
}

/// A leaf file builds one native `--output=label` query over the lane universe with tag filters, `manual` exclusion,
/// `rdeps`, matched `checkoutReaders`, and unmapped unsandboxed/uncached tests. `rdeps` walks only from the admitted tests,
/// so the query loads no dependency of a test that the lane leaves out.
#[test]
fn a_leaf_file_selects_the_lane_tests_through_native_query() {
    let fake = affected_tree();
    answer_affected_query(&fake, 0, "", &affected_labels());
    let selection = select_fast(&fake, &[AFFECTED_LEAF]);
    assert_eq!(
        selected_labels(&selection),
        vec![
            AFFECTED_TEST.to_owned(),
            AFFECTED_READER.to_owned(),
            AFFECTED_UNDECLARED_READER.to_owned(),
        ]
    );
    let universe = "(//plugins/sample/... + @community//tools/bt/...)";
    let expr = expression(&fake);
    assert!(
        expr.starts_with(&format!("(kind(\".*_test\", {universe}) except attr(tags, ")),
        "{expr}"
    );
    assert!(expr.contains("manual|"), "{expr}");
    assert!(expr.contains("sample-slow"), "{expr}");
    let (admitted, candidates) = expr.split_once(" intersect ").expect("an intersection");
    assert!(
        candidates.starts_with(&format!("(rdeps({admitted}, set({AFFECTED_LEAF_LABEL}))")),
        "{expr}"
    );
    assert!(expr.contains(&format!("+ set({AFFECTED_READER})")), "{expr}");
    assert!(
        expr.contains(&format!(
            "attr(tags, \"(\\[|, )(no-sandbox|local)(, |\\])\", attr(tags, \"(\\[|, )(external|no-cache)(, |\\])\", kind(\".*_test\", {universe}))) except set({AFFECTED_READER})"
        )),
        "{expr}"
    );
    assert_eq!(selection.change.merge_base, MERGE_BASE);
}

/// Arbitrary patterns/directories work without an area or lane table, honoring tag filters from flags and keeping
/// unsandboxed/uncached tests without `except set(...)`.
#[test]
fn arbitrary_patterns_work_without_a_lane_table() {
    let fake = affected_tree();
    answer_affected_query(&fake, 0, "", &[AFFECTED_TEST]);
    fake.set_changed(DEFAULT_BASE, MERGE_BASE, &[AFFECTED_LEAF]);
    let change = read_change(&fake, None, "--affected").expect("the change reads");
    let universe = vec!["//plugins/sample/frontend/...".to_owned()];
    let flags = vec!["--test_tag_filters=-sample-integration-ui".to_owned()];
    let scope = TargetScope {
        universe: &universe,
        flags: &flags,
        area: None,
        own_package_tags: &[],
    };
    let selection = select(&fake, &scope, change, None).expect("the selection answers");
    assert_eq!(selected_labels(&selection), vec![AFFECTED_TEST.to_owned()]);
    let expr = expression(&fake);
    assert!(
        expr.contains("kind(\".*_test\", //plugins/sample/frontend/...) except attr(tags, \"(\\[|, )(manual|sample-integration-ui)(, |\\])\", //plugins/sample/frontend/...)"),
        "{expr}"
    );
    let (admitted, candidates) = expr.split_once(" intersect ").expect("an intersection");
    assert!(
        candidates.starts_with(&format!("(rdeps({admitted}, set({AFFECTED_LEAF_LABEL}))")),
        "{expr}"
    );
    assert!(!expr.contains("except set("), "{expr}");
}

/// Tag filter parsing preserves Bazel semantics: positive tags OR, excluded tags AND-excluded with `manual`,
/// list-delimiter boundaries prevent hyphen prefix false positives, and the last `--test_tag_filters` wins.
#[test]
fn tag_filters_build_exact_native_query_expressions() {
    let single = query_expression(
        &["//a/...".to_owned()],
        &["--test_tag_filters=fast,+unit,-slow,-flaky".to_owned()],
        &BTreeSet::from(["//a:x.kt"]),
        &BTreeSet::new(),
        &BTreeSet::new(),
    );
    assert!(
        single.starts_with(
            "(attr(tags, \"(\\[|, )(fast|unit)(, |\\])\", kind(\".*_test\", //a/...)) \
             except attr(tags, \"(\\[|, )(manual|slow|flaky)(, |\\])\", //a/...)) intersect ("
        ),
        "{single}"
    );

    // Last `--test_tag_filters` wins, including split form and empty override.
    let overridden_flags = [
        "--test_tag_filters=-air-slow,air-unit".to_owned(),
        "--test_tag_filters".to_owned(),
        "air-integration-ui".to_owned(),
    ];
    let overridden = TagFilters::from_flags(&overridden_flags);
    assert_eq!(
        overridden,
        TagFilters {
            required: vec!["air-integration-ui"],
            excluded: Vec::new(),
        }
    );

    let cleared_flags = ["--test_tag_filters=-air-slow".to_owned(), "--test_tag_filters=".to_owned()];
    let cleared = TagFilters::from_flags(&cleared_flags);
    assert_eq!(cleared, TagFilters::default());

    // Regex metacharacters in tags are escaped.
    assert_eq!(tag_regex(&["v1.2+beta"]), r"(\[|, )(v1\.2\+beta)(, |\])");
}

/// A target of an own-package tag stays only when a changed path is in its package, also a path that is a whole package.
#[test]
fn an_own_package_tag_joins_only_for_a_changed_package() {
    let universe = ["//a/...".to_owned()];
    assert_eq!(own_package_expression("E", &universe, &[], &BTreeSet::from(["//a:x.rs"])), "E");
    assert_eq!(
        own_package_expression(
            "E",
            &universe,
            &["own"],
            &BTreeSet::from(["//a:src/x.rs", "//a:src/y.rs", "//a/b:all", "@c//d:z.rs"])
        ),
        "(E) except (attr(tags, \"(\\[|, )(own)(, |\\])\", //a/...) except set(//a:all //a/b:all @c//d:all))"
    );
}

/// A file of the Bazel configuration selects the whole scope before any query.
#[test]
fn a_bazel_configuration_file_selects_the_whole_scope_without_a_query() {
    for path in [
        "MODULE.bazel",
        "community/common.bazelrc",
        "plugins/sample/native/sample_ide_test_runtime.bzl",
        "community/tools/bt/Cargo.lock",
    ] {
        let fake = affected_tree();
        let selection = select_fast(&fake, &[AFFECTED_LEAF, path]);
        assert_eq!(
            selection.scope,
            Scope::WholeScope {
                path: path.to_owned(),
                reason: format!("{path} is a file of the Bazel configuration"),
            },
            "{path}"
        );
        assert_eq!(selection.labels(), None);
        assert_eq!(queries(&fake), 0, "{path}");
    }
}

#[test]
fn the_lane_table_and_a_toolchain_path_select_the_whole_scope() {
    let cases = [
        (
            "plugins/sample/tests/integration/lanes.json",
            "plugins/sample/tests/integration/lanes.json defines the lanes",
        ),
        ("bt.json", "bt.json defines the lanes"),
        (
            "community/build/jvm-rules/src/Worker.kt",
            "affected.toolchainPaths of plugins/sample/tests/integration/lanes.json names community/build/jvm-rules",
        ),
    ];
    for (path, reason) in cases {
        let fake = affected_tree();
        let selection = select_fast(&fake, &[path]);
        assert_eq!(
            selection.scope,
            Scope::WholeScope {
                path: path.to_owned(),
                reason: reason.to_owned(),
            }
        );
    }
}

/// A package that came or went moves files between packages, so the whole scope runs. A changed `BUILD.bazel` gives the
/// rules of its package.
#[test]
fn a_build_file_gives_its_package_or_the_whole_scope() {
    let fake = affected_tree();
    answer_affected_query(&fake, 0, "", &affected_labels());
    let changed = "plugins/sample/frontend/prompt/ui/BUILD.bazel";
    let selection = select_fast(&fake, &[changed]);
    assert!(
        expression(&fake).contains("set(//plugins/sample/frontend/prompt/ui:BUILD.bazel //plugins/sample/frontend/prompt/ui:all)"),
        "{}",
        expression(&fake)
    );
    assert_eq!(selected_labels(&selection).len(), 3);

    let fake = affected_tree();
    fake.put("plugins/sample/frontend/prompt/ui/src/BUILD.bazel", "");
    let added = select_fast(&fake, &["plugins/sample/frontend/prompt/ui/src/BUILD.bazel"]);
    assert!(matches!(added.scope, Scope::WholeScope { .. }), "{:?}", added.scope);

    let fake = affected_tree();
    let deleted = select_fast(&fake, &["plugins/sample/backend/gone/BUILD.bazel"]);
    assert!(matches!(deleted.scope, Scope::WholeScope { .. }), "{:?}", deleted.scope);
}

/// A deleted file gives the rules of its package, because a glob of one of them held it.
#[test]
fn a_deleted_file_gives_the_rules_of_its_package() {
    let fake = affected_tree();
    answer_affected_query(&fake, 0, "", &affected_labels());
    let deleted = "plugins/sample/frontend/prompt/ui/src/Gone.kt";
    let selection = select_fast(&fake, &[deleted]);
    assert!(
        expression(&fake).contains("set(//plugins/sample/frontend/prompt/ui:all)"),
        "{}",
        expression(&fake)
    );
    assert_eq!(
        selected_labels(&selection),
        vec![
            AFFECTED_TEST.to_owned(),
            AFFECTED_READER.to_owned(),
            AFFECTED_UNDECLARED_READER.to_owned(),
        ]
    );
}

/// A file of the community repository is a label of `@community`, in the package of its nearest `BUILD.bazel`.
#[test]
fn a_community_file_is_a_label_of_the_community_repository() {
    let fake = affected_tree();
    let label = "@community//tools/bt/crates/bt-core:src/lanes.rs";
    answer_affected_query(&fake, 0, "", &["@community//tools/bt/crates/bt-core:bt-core_test"]);
    let selection = select_fast(&fake, &["community/tools/bt/crates/bt-core/src/lanes.rs"]);
    assert!(expression(&fake).contains(&format!("set({label})")), "{}", expression(&fake));
    assert_eq!(
        selected_labels(&selection),
        vec!["@community//tools/bt/crates/bt-core:bt-core_test".to_owned()]
    );
}

/// A file that no rule reads reaches no target, and Bazel skips its label with exit 3. A path under a directory that
/// Bazel ignores is no input of the query. A reader whose glob holds the path still runs.
#[test]
fn a_file_that_no_rule_reads_selects_only_its_readers() {
    let fake = affected_tree();
    let markdown = "plugins/sample/frontend/prompt/ui/module-info.md";
    answer_affected_query(
        &fake,
        3,
        "ERROR: Skipping '//plugins/sample/frontend/prompt/ui:module-info.md': no such target\n\
         WARNING: --keep_going specified, ignoring errors. Results may be inaccurate",
        &[AFFECTED_READER],
    );
    let selection = select_fast(&fake, &[markdown, "testData/sample.txt"]);
    assert_eq!(selected_labels(&selection), vec![AFFECTED_READER.to_owned()]);
    assert!(!expression(&fake).contains("testData"), "{}", expression(&fake));
    assert!(
        expression(&fake).contains(&format!("set({AFFECTED_READER})")),
        "{}",
        expression(&fake)
    );
}

/// Paths that no target reads select nothing.
#[test]
fn a_change_that_reaches_nothing_selects_no_target() {
    let fake = affected_tree();
    answer_affected_query(&fake, 0, "", &[]);
    let selection = select_fast(&fake, &["testData/sample.txt"]);
    assert_eq!(selection.labels(), Some([].as_slice()));
    assert!(!expression(&fake).contains("rdeps"), "{}", expression(&fake));

    let fake = affected_tree();
    let empty = select_fast(&fake, &[]);
    assert_eq!(empty.labels(), Some([].as_slice()));
    assert_eq!(queries(&fake), 0);
}

/// An error of the graph, such as a `BUILD.bazel` that does not load, selects the whole scope, so the test run shows it.
#[test]
fn a_query_error_of_the_graph_selects_the_whole_scope() {
    let fake = affected_tree();
    let error = "ERROR: /repo/plugins/sample/x/BUILD.bazel:3:1: name 'jps_test' is not defined";
    answer_affected_query(&fake, 3, error, &affected_labels());
    let selection = select_fast(&fake, &[AFFECTED_LEAF]);
    assert_eq!(
        selection.scope,
        Scope::WholeScope {
            path: String::new(),
            reason: format!("bazel query reported an error of the graph: {error}"),
        }
    );
}

#[test]
fn a_failed_query_is_an_infrastructure_refusal() {
    let fake = affected_tree();
    answer_affected_query(&fake, 2, "ERROR: Unrecognized option: --bad_flag", &[]);
    fake.set_changed(DEFAULT_BASE, MERGE_BASE, &[AFFECTED_LEAF]);
    let change = read_change(&fake, None, "--affected").expect("the change reads");
    let lane = fast();
    let scope = TargetScope {
        universe: &lane.targets,
        flags: &lane.extra,
        area: Some(area()),
        own_package_tags: &[],
    };
    let refused = refusal(select(&fake, &scope, change, None));
    assert_eq!(refused.exit, crate::exit::INFRA);
    assert!(refused.message.contains("exited with 2"), "{}", refused.message);
    assert!(refused.message.contains("Unrecognized option"), "{}", refused.message);
}

/// A host slot has another `master`, so a run there names the base.
#[test]
fn a_host_slot_needs_the_base_of_the_client() {
    let fake = affected_tree();
    fake.set_changed(DEFAULT_BASE, MERGE_BASE, &[AFFECTED_LEAF]);
    fake.state().host_slot = true;
    let refused = refusal(read_change(&fake, None, "--affected"));
    assert_eq!(refused.exit, crate::exit::USAGE);
    assert!(refused.message.contains("--base"), "{}", refused.message);
    let change = read_change(&fake, Some(MERGE_BASE), "--affected").expect("a named base reads");
    assert_eq!(change.base, MERGE_BASE);
    assert_eq!(change.merge_base, MERGE_BASE);
}

#[test]
fn a_base_without_a_merge_base_is_refused() {
    let fake = affected_tree();
    let refused = refusal(read_change(&fake, Some("no-such-branch"), "--affected"));
    assert_eq!(refused.exit, crate::exit::USAGE);
    assert!(
        refused.message.contains("no merge base of HEAD and no-such-branch"),
        "{}",
        refused.message
    );
}

#[test]
fn a_glob_matches_by_segments() {
    for (glob, path) in [
        ("plugins/sample/**", "plugins/sample/a/b.kt"),
        ("plugins/sample/**", "plugins/sample"),
        ("**/*.md", "README.md"),
        ("**/*.md", "plugins/sample/docs/guide.md"),
        ("**/*.iml", "community/platform/x/intellij.x.iml"),
        ("community/build.txt", "community/build.txt"),
        ("src/*Test.kt", "src/FooTest.kt"),
    ] {
        assert!(glob_matches(glob, path), "{glob} should match {path}");
    }
    for (glob, path) in [
        ("plugins/sample/**", "plugins/samplex/a.kt"),
        ("**/*.md", "plugins/sample/docs/guide.mdx"),
        ("src/*Test.kt", "src/a/FooTest.kt"),
        ("community/build.txt", "community/build.txt.bak"),
    ] {
        assert!(!glob_matches(glob, path), "{glob} should not match {path}");
    }
}

#[test]
fn the_bazel_configuration_is_named_by_its_files() {
    for path in [
        "MODULE.bazel",
        "lib/MODULE.bazel",
        "go.MODULE.bazel",
        ".bazelrc",
        "community/common.bazelrc",
        "a/defs.bzl",
        "Cargo.toml",
    ] {
        assert!(is_bazel_configuration(path), "{path}");
    }
    for path in [
        "BUILD.bazel",
        "README.md",
        "a/bzl.kt",
        "MODULE.bazel.md",
        "bazel.cmd",
        "community/bazel.cmd",
    ] {
        assert!(!is_bazel_configuration(path), "{path}");
    }
}

#[test]
fn the_local_repositories_come_from_module_bazel() {
    let text = "local_path_override(\n    module_name = \"community\",\n    path = \"community\",\n)\n\
                local_path_override(path = \"community/lib\", module_name = \"lib\")\n\
                local_path_override(module_name = \"far\", path = \"../far\")\n";
    assert_eq!(
        local_repositories(text),
        vec![
            Repository {
                dir: "community".to_owned(),
                label: "@community".to_owned(),
            },
            Repository {
                dir: "community/lib".to_owned(),
                label: "@lib".to_owned(),
            },
        ]
    );
}
