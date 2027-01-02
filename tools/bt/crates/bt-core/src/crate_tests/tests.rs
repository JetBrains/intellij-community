use pretty_assertions::assert_eq;

use super::*;
use crate::exit;
use crate::fake::{FakeRuntime, QUERY_EXPRESSION, affected_tree, answer_affected_query, answer_crate_query, refusal};

const LANES: &str = "community/tools/bt/crates/bt-core/src/lanes.rs";

/// The fixture with a second crate, whose package has no Rust test.
fn two_crates() -> FakeRuntime {
    let fake = affected_tree();
    fake.put("plugins/sample/native/BUILD.bazel", "");
    fake
}

/// One query names the tests of the packages of the files. A test binary with a reporting target is not a test of its own,
/// and one without it is. A file of a package without a Rust test, and a file of no package, are untested.
#[test]
fn the_packages_of_the_files_name_the_rust_tests() {
    let fake = two_crates();
    let unit: &[&str] = &["sample-unit"];
    answer_crate_query(
        &fake,
        &[
            ("_rust_test_junit_test", "@community//tools/bt/crates/bt-core:bt-core_test", unit),
            (
                "rust_test",
                "@community//tools/bt/crates/bt-core:bt-core_test_libtest",
                &["sample-unit", "manual"],
            ),
            ("rust_test", "@community//tools/bt/crates/bt-core:plain", &[]),
            ("rust_test", "@community//tools/bt/crates/bt-core:alone_libtest", &[]),
        ],
    );
    let files = [
        "community/tools/bt/crates/bt-core/src/deleted.rs",
        LANES,
        "plugins/sample/native/src/lib.rs",
        "testData/sample.rs",
    ];
    let answer = crate_tests(&fake, &files, "--changed").expect("the query answers");
    let test = |name: &str, tags: &[&str]| RustTest {
        label: format!("@community//tools/bt/crates/bt-core:{name}"),
        tags: tags.iter().map(|tag| (*tag).to_owned()).collect(),
    };
    assert_eq!(
        answer.tests,
        [test("alone_libtest", &[]), test("bt-core_test", unit), test("plain", &[])]
    );
    assert_eq!(answer.untested, ["plugins/sample/native/src/lib.rs", "testData/sample.rs"]);
    assert_eq!(
        fake.state().files.get(QUERY_EXPRESSION).map(String::as_str),
        Some(
            "kind(\"^(rust_test|_rust_test_junit_test) rule$\", set(//plugins/sample/native:all @community//tools/bt/crates/bt-core:all))"
        )
    );
    assert_eq!(fake.spawned().len(), 1);
}

/// Files outside every package ask Bazel nothing.
#[test]
fn files_of_no_package_ask_nothing() {
    let fake = affected_tree();
    let answer = crate_tests(&fake, &["testData/sample.rs"], "--changed").expect("nothing is asked");
    assert_eq!(
        (answer.tests.len(), &answer.untested[..]),
        (0, &["testData/sample.rs".to_owned()][..])
    );
    assert_eq!(
        crate_tests(&fake, &[], "--changed").expect("nothing is asked"),
        CrateTests::default()
    );
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

/// A package that does not load is a refusal with the error of Bazel, because a shorter list would hide the tests.
#[test]
fn a_failed_query_is_a_refusal() {
    let fake = affected_tree();
    answer_affected_query(&fake, 7, "ERROR: error loading package: syntax error", &[]);
    fake.state().spawn_rules[0].0 = "--output=streamed_jsonproto".to_owned();
    let refused = refusal(crate_tests(&fake, &[LANES], "--changed"));
    assert_eq!(refused.exit, exit::INFRA);
    assert_eq!(
        refused.message,
        "the bazel query of --changed exited with 7:\nERROR: error loading package: syntax error"
    );
}
