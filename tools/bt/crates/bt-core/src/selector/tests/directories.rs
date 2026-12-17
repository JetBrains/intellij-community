//! Tests of a label, a target pattern and a directory as a selector.

use super::*;
use pretty_assertions::assert_eq;

#[test]
fn a_label_and_a_pattern_bypass_resolution() {
    assert_eq!(
        resolve_tree("//other/pkg:some_test"),
        Ok(Resolution {
            labels: vec!["//other/pkg:some_test".to_owned()],
            ..Resolution::default()
        })
    );
    assert!(resolve_tree("//plugins/sample/...").expect("resolves").multi_target);
}

/// A label names its target already, so it costs no read and no accio call. A runtime that refuses all I/O is the
/// only durable guard.
#[test]
fn a_label_and_a_pattern_touch_no_filesystem() {
    let fake = fake_sample_tree();
    fake.forbid_file_system();
    for raw in ["//other/pkg:some_test", "//plugins/sample/..."] {
        resolve_in(&fake, raw).unwrap_or_else(|failure| panic!("{raw}: {failure}"));
    }
    assert_eq!(fake.reads(), Vec::<String>::new());
    assert_eq!(fake.accio_calls(), Vec::<String>::new());
}

#[test]
fn a_directory_becomes_a_recursive_pattern() {
    let absolute = format!("{REPO_ROOT}/plugins/sample/shared/core");
    for raw in [
        "plugins/sample/shared/core",
        "plugins/sample/shared/core/",
        "plugins/sample/shared/core/...",
        "./plugins/sample/shared/core",
        absolute.as_str(),
    ] {
        let resolution = resolve_tree(raw).unwrap_or_else(|failure| panic!("{raw}: {failure}"));
        assert_eq!(resolution.labels, ["//plugins/sample/shared/core/..."], "{raw}");
        assert!(resolution.multi_target, "{raw}");
    }
}

/// The ultimate root ignores `community/`, so `//community/tools/vm/...` names no package there. The directory is a
/// package of the `@community` repository.
#[test]
fn a_directory_under_community_of_the_ultimate_root_is_a_pattern_of_the_community_repository() {
    let ultimate = || {
        let fake = fake_sample_tree();
        fake.put("community/MODULE.bazel", "");
        fake.put("community/tools/vm/BUILD.bazel", "");
        fake
    };
    for (raw, pattern) in [
        ("community/tools/vm", "@community//tools/vm/..."),
        ("community/tools/vm/...", "@community//tools/vm/..."),
        // Without the slash, the name reads as a package.
        ("community/", "@community//..."),
        ("plugins/sample/shared/core", "//plugins/sample/shared/core/..."),
    ] {
        let resolution = resolve_in(&ultimate(), raw).unwrap_or_else(|failure| panic!("{raw}: {failure}"));
        assert_eq!(resolution.labels, [pattern], "{raw}");
        assert!(resolution.multi_target, "{raw}");
    }

    // A community checkout is its own root, so a directory named community there is a package of it.
    let community = fake_sample_tree();
    community.put("community/tools/vm/BUILD.bazel", "");
    let resolution = resolve_in(&community, "community/tools/vm").unwrap_or_else(|failure| panic!("{failure}"));
    assert_eq!(resolution.labels, ["//community/tools/vm/..."]);
}

/// Bazel only warns about `//community/tools/vm/...` in the ultimate root, and it builds nothing. So a label or a
/// pattern under `community/` runs in the `@community` repository, as a directory selector does.
#[test]
fn a_label_under_community_of_the_ultimate_root_is_a_label_of_the_community_repository() {
    let ultimate = fake_sample_tree();
    ultimate.put("community/MODULE.bazel", "");
    for (raw, label) in [
        ("//community/tools/vm/...", "@community//tools/vm/..."),
        ("//community/tools/bt:bt-core_test", "@community//tools/bt:bt-core_test"),
        ("//community/...", "@community//..."),
        ("//community/...:all", "@community//...:all"),
        ("//community:target", "@community//:target"),
        ("//community", "@community//:community"),
        // Not the community directory.
        ("//communityx/...", "//communityx/..."),
        ("//plugins/sample/...", "//plugins/sample/..."),
        ("@community//tools/vm/...", "@community//tools/vm/..."),
    ] {
        let resolution = resolve_in(&ultimate, raw).unwrap_or_else(|failure| panic!("{raw}: {failure}"));
        assert_eq!(resolution.labels, [label], "{raw}");
        assert_eq!(checkout_label(&ultimate, raw), label, "{raw}");
    }

    // A community checkout is its own root.
    let community = fake_sample_tree();
    assert_eq!(checkout_label(&community, "//community/tools/vm/..."), "//community/tools/vm/...");
}

/// `bt` runs in the checkout root, whatever the working directory. A pattern whose directory is not there is refused,
/// and for a directory of the community repository the refusal names its `@community` spelling.
#[test]
fn a_pattern_of_a_missing_directory_is_a_usage_refusal() {
    let ultimate = fake_sample_tree();
    ultimate.put("community/MODULE.bazel", "");
    ultimate.put("community/tools/vm/BUILD.bazel", "");
    for present in [
        "//plugins/sample/...",
        "//plugins/sample:x",
        "//...",
        "//:x",
        "//plugins/*:all",
        "@community//tools/vm/...",
        "@community//missing/...",
    ] {
        check_package_dir(&ultimate, present).unwrap_or_else(|failure| panic!("{present}: {failure}"));
    }

    let failure = check_package_dir(&ultimate, "//tools/vm/...").expect_err("a missing directory");
    assert_eq!(failure.exit, exit::USAGE);
    assert_eq!(
        failure.message,
        "No such directory: tools/vm\n  (bt runs every target pattern in the checkout root /repo, whatever the working \
         directory;\n   for community/tools/vm, pass @community//tools/vm/...)"
    );
    let label = check_package_dir(&ultimate, "//tools/vm:vm").expect_err("a missing directory");
    assert!(label.message.ends_with("pass @community//tools/vm:vm)"), "{}", label.message);

    // Without the community directory, the refusal names no other spelling.
    let community = fake_sample_tree();
    let failure = check_package_dir(&community, "//tools/vm/...").expect_err("a missing directory");
    assert!(failure.message.ends_with("whatever the working directory)"), "{}", failure.message);
}

#[test]
fn a_path_outside_the_repository_is_a_usage_refusal() {
    for raw in ["/elsewhere/plugins/sample", "../other-repo/plugins"] {
        let failure = refusal(resolve_tree(raw));
        assert!(failure.message.contains("outside the repository"), "{raw}: {}", failure.message);
    }
}

/// The Windows dialect of the cases above, driven from whatever host runs this suite: the answer has to be the same
/// on both.
#[test]
fn a_windows_directory_selector_is_resolved_against_the_repository_root() {
    let windows = || {
        let tree = sample_tree();
        FakeRuntime::on(
            Platform::Windows,
            r"C:\repo",
            tree.iter().map(|(path, text)| (path.as_str(), text.as_str())),
        )
    };
    for raw in [
        r"plugins\sample\shared\core",
        r"C:\repo\plugins\sample\shared\core",
        // Windows compares a path without case, so refusing this one states something false about it.
        r"c:\REPO\plugins\sample\shared\core",
        // Rooted but driveless: the repository's drive is the only one this wrapper has an opinion about.
        r"\repo\plugins\sample\shared\core",
    ] {
        let resolution = resolve_in(&windows(), raw).unwrap_or_else(|failure| panic!("{raw}: {failure}"));
        assert_eq!(resolution.labels, ["//plugins/sample/shared/core/..."], "{raw}");
    }
    for raw in [
        r"D:\repo\plugins\sample",
        r"C:\other\plugins\sample",
        r"C:\repo",
        r"..\other-repo\plugins",
    ] {
        let failure = refusal(resolve_in(&windows(), raw));
        assert!(failure.message.contains("outside the repository"), "{raw}: {}", failure.message);
    }
}

/// A typo must not become a silently empty target pattern that reports zero tests.
#[test]
fn a_directory_that_does_not_exist_is_a_usage_refusal() {
    let failure = refusal(resolve_tree("plugins/sample/does/not/exist"));
    assert_eq!(failure.exit, exit::USAGE);
    assert!(
        failure.message.contains("No such directory: plugins/sample/does/not/exist"),
        "{}",
        failure.message
    );
}

#[test]
fn a_file_path_says_so_rather_than_claiming_the_directory_is_missing() {
    let failure = refusal(resolve_tree("plugins/sample/shared/core/testSrc/AgentThreadCliTest.kt"));
    assert!(failure.message.contains("Not a directory"), "{}", failure.message);
}

#[test]
fn resolving_a_directory_asks_no_accio() {
    let fake = fake_sample_tree();
    resolve_in(&fake, "plugins/sample/shared/core").expect("resolves");
    // One listing to prove the directory exists.
    assert_eq!(fake.reads(), [format!("readDir {REPO_ROOT}/plugins/sample/shared/core")]);
    assert_eq!(fake.accio_calls(), Vec::<String>::new());
}
