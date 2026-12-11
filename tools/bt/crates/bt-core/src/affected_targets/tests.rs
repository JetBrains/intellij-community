use pretty_assertions::assert_eq;

use super::*;
use crate::fake::{
    AFFECTED_LEAF, AFFECTED_LEAF_LABEL, AFFECTED_QUERY_EXPRESSION, AFFECTED_READER, AFFECTED_TEST, AFFECTED_UNDECLARED_READER, FakeRuntime,
    affected_graph, affected_tree, answer_affected_query, area, lanes, query_rule, query_source, refusal,
};

const MERGE_BASE: &str = "base0123456789";

fn fast() -> &'static LaneSpec {
    lanes().get("fast").expect("the fixture declares the fast lane")
}

/// The selection of the fast lane for `paths` changed since [`MERGE_BASE`].
fn select_fast(fake: &FakeRuntime, paths: &[&str]) -> Selection {
    fake.set_changed(DEFAULT_BASE, MERGE_BASE, paths);
    let change = read_change(fake, None, None).expect("the change reads");
    select(fake, area(), fast(), change, None).expect("the selection answers")
}

fn targets(selection: &Selection) -> Vec<(String, Vec<String>)> {
    match &selection.scope {
        Scope::Targets { targets, .. } => targets
            .iter()
            .map(|target| (target.label.clone(), target.reasons.clone()))
            .collect(),
        Scope::WholeLane { path, reason } => panic!("the whole lane for {path}: {reason}"),
    }
}

fn reaches(selection: &Selection) -> Vec<(String, Reach)> {
    selection
        .paths
        .iter()
        .map(|reach| (reach.path.clone(), reach.reach.clone()))
        .collect()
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

const UNDECLARED_REASON: &str = "reads the checkout outside the sandbox, and affected.checkoutReaders of \
                                 plugins/air/tests/integration/lanes.json names no inputs of it";

/// A leaf file selects the tests of the lane that depend on it, the reader whose globs hold it, and the reader without
/// a row. The query result also holds a slow test, a manual test, a UI lane test and a test outside the lane patterns,
/// and the lane runs none of them.
#[test]
fn a_leaf_file_selects_the_lane_tests_that_depend_on_it() {
    let fake = affected_tree();
    answer_affected_query(&fake, 0, "", &affected_graph());
    let selection = select_fast(&fake, &[AFFECTED_LEAF]);
    assert_eq!(
        targets(&selection),
        vec![
            (AFFECTED_TEST.to_owned(), vec![AFFECTED_LEAF.to_owned()]),
            (AFFECTED_READER.to_owned(), vec![format!("reads {AFFECTED_LEAF} from the checkout")]),
            (AFFECTED_UNDECLARED_READER.to_owned(), vec![UNDECLARED_REASON.to_owned()]),
        ]
    );
    assert_eq!(reaches(&selection), vec![(AFFECTED_LEAF.to_owned(), Reach::Targets(2))]);
    let universe = "//plugins/air/... + @community//tools/bt/... + @community//tools/vm/...";
    let expression = expression(&fake);
    assert!(
        expression.starts_with(&format!("rdeps({universe}, set({AFFECTED_LEAF_LABEL})) + set(")),
        "{expression}"
    );
    assert!(expression.contains(&format!(" {AFFECTED_READER} ")), "{expression}");
    assert!(
        expression.ends_with(&format!(") + attr(tags, 'no-sandbox|local', kind('.*_test', {universe}))")),
        "{expression}"
    );
    assert_eq!(selection.change.merge_base, MERGE_BASE);
    let built = selection.reached_build_only(vec![
        "//plugins/air/tests/integration/ui:ui_test_lib".to_owned(),
        "//plugins/air/tests/integration/gui-chat:gui-chat_test_lib".to_owned(),
    ]);
    assert_eq!(built, vec!["//plugins/air/tests/integration/ui:ui_test_lib".to_owned()]);
}

/// A file of the Bazel configuration selects the whole lane before any query.
#[test]
fn a_bazel_configuration_file_selects_the_whole_lane_without_a_query() {
    for path in [
        "MODULE.bazel",
        "community/common.bazelrc",
        "plugins/air/native/air_ide_test_runtime.bzl",
        "community/tools/bt/Cargo.lock",
    ] {
        let fake = affected_tree();
        let selection = select_fast(&fake, &[AFFECTED_LEAF, path]);
        assert_eq!(
            selection.scope,
            Scope::WholeLane {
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
fn the_lane_table_and_a_toolchain_path_select_the_whole_lane() {
    let cases = [
        (
            "plugins/air/tests/integration/lanes.json",
            "plugins/air/tests/integration/lanes.json defines the lanes",
        ),
        ("bt.json", "bt.json defines the lanes"),
        (
            "community/build/jvm-rules/src/Worker.kt",
            "affected.toolchainPaths of plugins/air/tests/integration/lanes.json names community/build/jvm-rules",
        ),
    ];
    for (path, reason) in cases {
        let fake = affected_tree();
        let selection = select_fast(&fake, &[path]);
        assert_eq!(
            selection.scope,
            Scope::WholeLane {
                path: path.to_owned(),
                reason: reason.to_owned(),
            }
        );
    }
}

/// A package that came or went moves files between packages, so the whole lane runs. A changed `BUILD.bazel` gives the
/// rules of its package.
#[test]
fn a_build_file_gives_its_package_or_the_whole_lane() {
    let fake = affected_tree();
    answer_affected_query(&fake, 0, "", &affected_graph());
    let changed = "plugins/air/frontend/prompt/ui/BUILD.bazel";
    let selection = select_fast(&fake, &[changed]);
    assert!(
        expression(&fake).contains("set(//plugins/air/frontend/prompt/ui:BUILD.bazel //plugins/air/frontend/prompt/ui:all)"),
        "{}",
        expression(&fake)
    );
    assert_eq!(reaches(&selection), vec![(changed.to_owned(), Reach::Targets(2))]);

    let fake = affected_tree();
    fake.put("plugins/air/frontend/prompt/ui/src/BUILD.bazel", "");
    let added = select_fast(&fake, &["plugins/air/frontend/prompt/ui/src/BUILD.bazel"]);
    assert!(matches!(added.scope, Scope::WholeLane { .. }), "{:?}", added.scope);

    let fake = affected_tree();
    let deleted = select_fast(&fake, &["plugins/air/backend/gone/BUILD.bazel"]);
    assert!(matches!(deleted.scope, Scope::WholeLane { .. }), "{:?}", deleted.scope);
}

/// A deleted file gives the rules of its package, because a glob of one of them held it.
#[test]
fn a_deleted_file_gives_the_rules_of_its_package() {
    let fake = affected_tree();
    answer_affected_query(&fake, 0, "", &affected_graph());
    let deleted = "plugins/air/frontend/prompt/ui/src/Gone.kt";
    let selection = select_fast(&fake, &[deleted]);
    assert!(
        expression(&fake).contains("set(//plugins/air/frontend/prompt/ui:all)"),
        "{}",
        expression(&fake)
    );
    let selected: Vec<String> = targets(&selection).into_iter().map(|(label, _)| label).collect();
    assert_eq!(
        selected,
        vec![
            AFFECTED_TEST.to_owned(),
            AFFECTED_READER.to_owned(),
            AFFECTED_UNDECLARED_READER.to_owned()
        ]
    );
}

/// A file of the community repository is a label of `@community`, in the package of its nearest `BUILD.bazel`.
#[test]
fn a_community_file_is_a_label_of_the_community_repository() {
    let fake = affected_tree();
    let label = "@community//tools/bt/crates/bt-core:src/lanes.rs";
    answer_affected_query(
        &fake,
        0,
        "",
        &[
            query_source(label),
            query_rule("@community//tools/bt/crates/bt-core:bt-core", "rust_library", &[], &[label]),
            query_rule(
                "@community//tools/bt/crates/bt-core:bt-core_test",
                "rust_test",
                &[],
                &["@community//tools/bt/crates/bt-core:bt-core"],
            ),
        ],
    );
    let selection = select_fast(&fake, &["community/tools/bt/crates/bt-core/src/lanes.rs"]);
    assert_eq!(
        targets(&selection),
        vec![(
            "@community//tools/bt/crates/bt-core:bt-core_test".to_owned(),
            vec!["community/tools/bt/crates/bt-core/src/lanes.rs".to_owned()]
        )]
    );
}

/// A file that no rule reads reaches no target, and Bazel skips its label. A path under a directory that Bazel ignores
/// is no input of the query. A reader whose glob holds the path still runs.
#[test]
fn a_file_that_no_rule_reads_selects_only_its_readers() {
    let fake = affected_tree();
    let markdown = "plugins/air/frontend/prompt/ui/module-info.md";
    answer_affected_query(
        &fake,
        3,
        "ERROR: Skipping '//plugins/air/frontend/prompt/ui:module-info.md': no such target\n\
             WARNING: --keep_going specified, ignoring errors. Results may be inaccurate",
        &[query_rule(
            AFFECTED_READER,
            "_rust_test_junit_test",
            &["air-unit", "external", "no-sandbox"],
            &[],
        )],
    );
    let selection = select_fast(&fake, &[markdown, "testData/sample.txt"]);
    assert_eq!(
        targets(&selection),
        vec![(AFFECTED_READER.to_owned(), vec![format!("reads {markdown} from the checkout")])]
    );
    assert_eq!(
        reaches(&selection),
        vec![
            (markdown.to_owned(), Reach::Targets(1)),
            (
                "testData/sample.txt".to_owned(),
                Reach::Nothing("Bazel ignores testData".to_owned())
            ),
        ]
    );
    assert!(!expression(&fake).contains("testData"), "{}", expression(&fake));
}

/// Paths that no target reads select nothing.
#[test]
fn a_change_that_reaches_nothing_selects_no_target() {
    let fake = affected_tree();
    answer_affected_query(&fake, 0, "", &[]);
    let selection = select_fast(&fake, &["testData/sample.txt"]);
    assert_eq!(selection.labels(), Some(Vec::new()));
    assert!(!expression(&fake).contains("rdeps"), "{}", expression(&fake));

    let fake = affected_tree();
    let empty = select_fast(&fake, &[]);
    assert_eq!(empty.labels(), Some(Vec::new()));
    assert_eq!(queries(&fake), 0);
}

/// An error of the graph, such as a `BUILD.bazel` that does not load, selects the whole lane, so the test run shows it.
#[test]
fn a_query_error_of_the_graph_selects_the_whole_lane() {
    let fake = affected_tree();
    let error = "ERROR: /repo/plugins/air/x/BUILD.bazel:3:1: name 'jps_test' is not defined";
    answer_affected_query(&fake, 3, error, &affected_graph());
    let selection = select_fast(&fake, &[AFFECTED_LEAF]);
    assert_eq!(
        selection.scope,
        Scope::WholeLane {
            path: String::new(),
            reason: format!("bazel query reported an error of the graph: {error}"),
        }
    );
}

#[test]
fn a_failed_query_is_an_infrastructure_refusal() {
    let fake = affected_tree();
    answer_affected_query(&fake, 2, "ERROR: Unrecognized option: --proto:locations", &[]);
    fake.set_changed(DEFAULT_BASE, MERGE_BASE, &[AFFECTED_LEAF]);
    let change = read_change(&fake, None, None).expect("the change reads");
    let refused = refusal(select(&fake, area(), fast(), change, None));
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
    let refused = refusal(read_change(&fake, None, None));
    assert_eq!(refused.exit, crate::exit::USAGE);
    assert!(refused.message.contains("--base"), "{}", refused.message);
    let change = read_change(&fake, Some(MERGE_BASE), None).expect("a named base reads");
    assert_eq!(change.base, MERGE_BASE);
    assert_eq!(change.merge_base, MERGE_BASE);
}

#[test]
fn a_base_without_a_merge_base_is_refused() {
    let fake = affected_tree();
    let refused = refusal(read_change(&fake, Some("no-such-branch"), None));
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
        ("plugins/air/**", "plugins/air/a/b.kt"),
        ("plugins/air/**", "plugins/air"),
        ("**/*.md", "README.md"),
        ("**/*.md", "plugins/air/docs/guide.md"),
        ("**/*.iml", "community/platform/x/intellij.x.iml"),
        ("community/build.txt", "community/build.txt"),
        ("src/*Test.kt", "src/FooTest.kt"),
    ] {
        assert!(glob_matches(glob, path), "{glob} should match {path}");
    }
    for (glob, path) in [
        ("plugins/air/**", "plugins/airx/a.kt"),
        ("**/*.md", "plugins/air/docs/guide.mdx"),
        ("src/*Test.kt", "src/a/FooTest.kt"),
        ("community/build.txt", "community/build.txt.bak"),
    ] {
        assert!(!glob_matches(glob, path), "{glob} should not match {path}");
    }
}

#[test]
fn a_pattern_holds_its_labels() {
    assert!(pattern_holds("//plugins/air/...", "//plugins/air:x_test"));
    assert!(pattern_holds("//plugins/air/...", "//plugins/air/a/b:x_test"));
    assert!(!pattern_holds("//plugins/air/...", "//plugins/airx:x_test"));
    assert!(pattern_holds(
        "@community//tools/bt/...",
        "@community//tools/bt/crates/bt-core:bt-core_test"
    ));
    assert!(!pattern_holds("//tools/bt/...", "@community//tools/bt:bt_test"));
    assert!(pattern_holds("//...", "//a:b"));
    assert!(pattern_holds("//a:all", "//a:b"));
    assert!(!pattern_holds("//a:all", "//a/c:b"));
    assert!(pattern_holds("//a:b", "//a:b"));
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
    for path in ["BUILD.bazel", "README.md", "a/bzl.kt", "MODULE.bazel.md"] {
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
