//! Tests of the declared modes and of the direct tree copies of a layout.

use super::*;

#[test]
fn declared_mode_overrides_executable_transport_modes() {
    let root = temp();
    let (direct, tree) = (root.path().join("direct.jar"), root.path().join("tree"));
    write_file(&direct, b"direct");
    write_file(tree.join("mapped.jar"), b"mapped");
    chmod(&direct, 0o755);
    chmod(&tree.join("mapped.jar"), 0o755);
    let layout = layout(
        &[Reference::artifact("direct"), Reference::artifact("tree")],
        vec![
            LayoutAsset {
                mode: 0o644,
                ..layout_asset("direct.jar", &[0], None)
            },
            LayoutAsset {
                mode: 0o644,
                ..layout_asset("mapped", &[1], None)
            },
        ],
    );
    let catalogue = catalogue(vec![file_artifact("direct", &direct), directory_artifact("tree", &tree)]);
    let written = write_execution(&layout_tree_recipe("libraries", layout), &catalogue);
    assert_mode(&written.output.join("libraries/direct.jar"), 0o644);
    assert_mode(&written.output.join("libraries/mapped/mapped.jar"), 0o644);
}

/// A declared mode of a plain directory copy sets its regular files. The root and every directory get 0755, so two
/// copies onto one root with mode 0644 keep a traversable tree.
#[test]
fn a_declared_mode_applies_to_the_files_of_a_directory_copy() {
    let root = temp();
    let (first, second) = (root.path().join("first"), root.path().join("second"));
    write_file(first.join("top.jar"), b"top");
    write_file(first.join("sub/nested.jar"), b"nested");
    write_file(second.join("other.jar"), b"other");
    chmod(&first.join("top.jar"), 0o600);
    chmod(&first.join("sub/nested.jar"), 0o755);
    chmod(&first.join("sub"), 0o750);
    chmod(&second.join("other.jar"), 0o755);
    let layout = layout(
        &[Reference::artifact("first"), Reference::artifact("second")],
        vec![
            LayoutAsset {
                mode: 0o644,
                ..layout_asset("", &[0], None)
            },
            LayoutAsset {
                mode: 0o644,
                ..layout_asset("", &[1], None)
            },
        ],
    );
    let catalogue = catalogue(vec![directory_artifact("first", &first), directory_artifact("second", &second)]);
    let written = write_execution(&layout_tree_recipe("libraries", layout), &catalogue);
    let libraries = written.output.join("libraries");
    assert_mode(&libraries, 0o755);
    assert_mode(&libraries.join("sub"), 0o755);
    assert_mode(&libraries.join("top.jar"), 0o644);
    assert_mode(&libraries.join("sub/nested.jar"), 0o644);
    assert_mode(&libraries.join("other.jar"), 0o644);
    assert_content(&libraries.join("other.jar"), "other");
}

#[test]
fn tree_copies_materialize_bazel_transport_links() {
    {
        let root = temp();
        write_file(root.path().join("backing/nested/resource.txt"), b"resource");
        let transport = root.path().join("transport");
        symlink(
            root.path().join("backing/nested/resource.txt"),
            &transport.join("nested/resource.txt"),
        );
        let layout = layout(&[Reference::artifact("tree")], vec![layout_asset("", &[0], None)]);
        let written = write_execution(
            &layout_tree_recipe("resources", layout),
            &catalogue(vec![directory_artifact("tree", &transport)]),
        );
        assert_content(&written.output.join("resources/nested/resource.txt"), "resource");
    }
}

/// A darwin-sandbox input is a link to the declared directory artifact, also for an empty optional tree.
#[test]
fn direct_tree_copies_accept_a_sandbox_mounted_directory_root() {
    for empty in [false, true] {
        let root = temp();
        let real_tree = root.path().join("real");
        fs::create_dir(&real_tree).unwrap();
        if !empty {
            write_file(real_tree.join("nested/resource.txt"), b"resource");
        }
        let mounted = root.path().join("mounted");
        symlink(&real_tree, &mounted);
        let layout = layout(&[Reference::artifact("tree")], vec![layout_asset("", &[0], None)]);
        let written = write_execution(
            &layout_tree_recipe("resources", layout),
            &catalogue(vec![directory_artifact("tree", &mounted)]),
        );
        if empty {
            assert!(
                written.output.join("resources").is_dir(),
                "the empty tree did not create the destination"
            );
            assert!(
                written
                    .inventory
                    .iter()
                    .all(|entry| entry.relative_path == "resources" || !entry.relative_path.starts_with("resources")),
                "the empty tree wrote an entry"
            );
        } else {
            assert_content(&written.output.join("resources/nested/resource.txt"), "resource");
        }
    }
}

#[test]
fn direct_tree_copies_preserve_relative_links() {
    let root = temp();
    let source = root.path().join("source");
    write_file(source.join("resource.txt"), b"resource");
    symlink("resource.txt", &source.join("current.txt"));
    let layout = layout(&[Reference::artifact("tree")], vec![layout_asset("", &[0], None)]);
    let written = write_execution(
        &layout_tree_recipe("resources", layout),
        &catalogue(vec![directory_artifact("tree", &source)]),
    );
    assert_link(&written.output.join("resources/current.txt"), "resource.txt");
}

#[test]
fn direct_tree_copies_reject_a_mismatched_transport_path() {
    let root = temp();
    write_file(root.path().join("backing/other/resource.txt"), b"resource");
    let transport = root.path().join("transport");
    symlink(
        root.path().join("backing/other/resource.txt"),
        &transport.join("nested/resource.txt"),
    );
    let layout = layout(&[Reference::artifact("tree")], vec![layout_asset("", &[0], None)]);
    expect_write_failure(
        &layout_tree_recipe("resources", layout),
        &catalogue(vec![directory_artifact("tree", &transport)]),
        "path conflicts",
    );
}
