//! Tests of the file system boundaries between the inputs and the outputs of an execution.

use super::*;

fn boundary_execution(source: &Path, tree: bool) -> crate::Execution {
    let (mut recipe, catalogue) = tree_plan(source);
    if !tree {
        recipe.version = VERSION;
        recipe.assets[0].kind = AssetKind::File;
        recipe.assets[0].class_path = None;
        recipe.operations[0] = Operation::Copy {
            destination: "kotlinc".to_owned(),
            mode: 0o644,
            input: member("tree", "file"),
        };
    }
    plan(&recipe, &catalogue).unwrap()
}

fn aliases(first: &Path, second: &Path) -> bool {
    matches!((crate::paths::file_id(first), crate::paths::file_id(second)), (Ok(first), Ok(second)) if first == second)
}

#[test]
fn filesystem_aliases_cannot_put_outputs_inside_inputs() {
    for tree in [false, true] {
        for (name, alias_name) in [("Source", "source"), ("Caf\u{e9}", "Cafe\u{301}")] {
            for output_kind in ["payload", "inventory"] {
                let root = temp();
                let source = root.path().join(name);
                let alias = root.path().join(alias_name);
                write_file(source.join("file"), b"immutable source");
                if !exists(&alias) {
                    eprintln!("The file system distinguishes {name:?} and {alias_name:?}");
                    continue;
                }
                assert!(aliases(&source, &alias));
                let execution = boundary_execution(&source, tree);
                let (mut output, mut inventory) = (root.path().join("output"), root.path().join("inventory.json"));
                if output_kind == "payload" {
                    output = alias.join("missing/generated-output");
                } else {
                    inventory = alias.join("missing/generated-inventory.json");
                }
                let before = materialization_record(root.path());
                let error = execution.write(&output, &inventory).unwrap_err();
                assert!(
                    format!("{error:#}").contains("overlaps input"),
                    "tree={tree}/{name}/{output_kind}: {error:#}"
                );
                assert_eq!(materialization_record(root.path()), before, "the boundary failure wrote files");
            }
        }
    }
}

#[test]
fn output_and_inventory_refuse_aliased_roots() {
    for (name, alias_name) in [("Output", "output"), ("Caf\u{e9}", "Cafe\u{301}")] {
        for existing in [false, true] {
            let root = temp();
            let source = root.path().join("source");
            write_file(source.join("file"), b"immutable source");
            let output = root.path().join(name);
            let alias = root.path().join(alias_name);
            fs::create_dir(&output).unwrap();
            let aliased = aliases(&output, &alias);
            if !existing {
                fs::remove_dir(&output).unwrap();
            }
            let before = materialization_record(root.path());
            let result = boundary_execution(&source, true).write(&output, &alias.join("inventory.json"));
            if !aliased {
                result.unwrap_or_else(|error| panic!("distinct output names were rejected: {error:#}"));
                continue;
            }
            let error = result.unwrap_err();
            assert!(
                format!("{error:#}").contains("outside the payload"),
                "{name}/existing={existing}: {error:#}"
            );
            // An absent output exists before the check of the file system alias, so the failure leaves it empty.
            let added: Vec<String> = (materialization_record(root.path()).into_iter())
                .filter(|line| !before.contains(line))
                .collect();
            let empty_output = [format!("{name}\tdirectory\t0755\t-")];
            assert!(
                added.is_empty() || (!existing && added == empty_output),
                "{name}/existing={existing}: the boundary failure wrote {added:?}"
            );
        }
    }
}

#[test]
fn output_root_symlinks_reject_trailing_separators() {
    for tree in [false, true] {
        for suffix in ["", "/", "//", "/."] {
            let root = temp();
            let source = root.path().join("source");
            write_file(source.join("file"), b"immutable source");
            fs::create_dir(root.path().join("target")).unwrap();
            let output = root.path().join("output");
            symlink("target", &output);
            let before = materialization_record(root.path());
            let output = Path::new(&format!("{}{suffix}", output.display())).to_path_buf();
            let error = boundary_execution(&source, tree)
                .write(&output, &root.path().join("inventory.json"))
                .unwrap_err();
            assert!(
                format!("{error:#}").contains("not a real directory"),
                "tree={tree}/suffix={suffix:?}: {error:#}"
            );
            assert_eq!(materialization_record(root.path()), before, "the boundary failure wrote files");
        }
    }
}

#[test]
fn input_root_links_reject_output_aliases() {
    for destination in ["payload", "inventory"] {
        let root = temp();
        let source = root.path().join("raw");
        write_file(source.join("file"), b"immutable raw input");
        let alias = root.path().join("transport");
        symlink("raw", &alias);
        let execution = boundary_execution(&source, true);
        let (mut output, mut inventory) = (root.path().join("output"), root.path().join("inventory.json"));
        if destination == "payload" {
            output = alias.join("nested/output");
        } else {
            inventory = alias.join("nested/inventory.json");
        }
        let before = materialization_record(root.path());
        let error = execution.write(&output, &inventory).unwrap_err();
        assert!(format!("{error:#}").contains("overlaps input"), "{destination}: {error:#}");
        assert_eq!(materialization_record(root.path()), before, "the raw inputs changed");
    }
}

/// The former test named the output `Café` beside the source `Cafe\u{301}`. The inventory holds no such name, so
/// only the host names of the source and the output differ in case or in normalization.
#[test]
fn filesystem_boundaries_accept_distinct_source_names() {
    for (name, output_name) in [("Source", "source"), ("Caf\u{e9}", "Cafe\u{301}")] {
        let root = temp();
        let source = root.path().join(name);
        let output = root.path().join(output_name);
        write_file(source.join("file"), b"immutable source");
        if exists(&output) {
            eprintln!("The file system aliases {name:?} and {output_name:?}");
            continue;
        }
        let before = filemeta::inventory(&source).unwrap();
        boundary_execution(&source, true)
            .write(&output, &root.path().join("inventory.json"))
            .unwrap_or_else(|error| panic!("distinct names were rejected: {error:#}"));
        assert_eq!(filemeta::inventory(&source).unwrap(), before, "the source changed");
    }
}

#[test]
fn output_boundaries_retain_parent_transport_links() {
    for tree in [false, true] {
        let root = temp();
        let source = root.path().join("source");
        write_file(source.join("file"), b"resource");
        fs::create_dir(root.path().join("transport")).unwrap();
        symlink("transport", &root.path().join("alias"));
        let output = format!("{}/", root.path().join("alias/output").display());
        boundary_execution(&source, tree)
            .write(Path::new(&output), &root.path().join("alias/inventory.json"))
            .unwrap();
        filemeta::read(&root.path().join("transport/inventory.json")).unwrap();
    }
}

#[test]
fn directory_boundary_and_declared_root_symlinks() {
    for escape in [false, true] {
        let root = temp();
        let (mut recipe, mut catalogue) = sample_plan(root.path());
        let declared = root.path().join("declared");
        archive_file(&declared.join("module.jar"), &[("file", "content")]);
        catalogue.artifacts[0].kind = ArtifactKind::Directory;
        let link = root.path().join("bazel-root-link");
        catalogue.artifacts[0].root = link.display().to_string();
        symlink(&declared, &link);
        let target = if escape {
            archive_file(&root.path().join("outside.jar"), &[("file", "outside")]);
            "../outside.jar"
        } else {
            "module.jar"
        };
        symlink(target, &declared.join("input.jar"));
        if let Source::Archive { input, .. } = &mut jar_sources(&mut recipe, 0)[0] {
            input.path = "input.jar".to_owned();
        }
        let result = plan(&recipe, &catalogue)
            .unwrap()
            .write(&root.path().join("output"), &root.path().join("inventory.json"));
        match (escape, result) {
            (false, Ok(())) => {}
            (true, Err(error)) => assert!(format!("{error:#}").contains("escapes"), "{error:#}"),
            (escape, result) => panic!("escape={escape}: {result:?}"),
        }
    }
}

#[test]
fn output_boundaries_and_existing_outputs() {
    for scenario in [
        "inventory inside output",
        "output inside input",
        "output symlink",
        "nonempty output",
        "existing inventory",
        "empty output",
    ] {
        let root = temp();
        let (mut recipe, mut catalogue) = sample_plan(root.path());
        archive_file(&root.path().join("module.jar"), &[("file", "content")]);
        let output = root.path().join("output");
        let mut inventory = root.path().join("inventory.json");
        match scenario {
            "inventory inside output" => inventory = output.join("inventory.json"),
            "output inside input" => {
                catalogue.artifacts[0].kind = ArtifactKind::Directory;
                catalogue.artifacts[0].root = root.path().display().to_string();
                if let Source::Archive { input, .. } = &mut jar_sources(&mut recipe, 0)[0] {
                    input.path = "module.jar".to_owned();
                }
            }
            "output symlink" => symlink(root.path(), &output),
            "nonempty output" => write_file(output.join("keep"), b"keep"),
            "existing inventory" => write_file(&inventory, b"keep"),
            _ => fs::create_dir(&output).unwrap(),
        }
        let result = plan(&recipe, &catalogue).unwrap().write(&output, &inventory);
        assert_eq!(
            result.is_ok(),
            matches!(scenario, "empty output" | "nonempty output"),
            "{scenario}: {result:?}"
        );
        if scenario == "nonempty output" {
            require_absent(output.join("keep"));
        }
    }
}

#[test]
fn empty_remainder_and_empty_jar() {
    for with_jar in [false, true] {
        let root = temp();
        let (mut recipe, mut catalogue) = sample_plan(root.path());
        catalogue.artifacts.clear();
        if with_jar {
            jar_sources(&mut recipe, 0).clear();
        } else {
            recipe.operations.clear();
            recipe.assets.truncate(1);
        }
        let written = write_execution(&recipe, &catalogue);
        if with_jar {
            let (names, _) = read_archive(&written.output.join("lib/plugin.jar"));
            assert!(names.is_empty(), "expected one empty jar: {names:?}");
            assert_eq!(written.inventory.len(), 1);
        } else {
            assert!(written.inventory.is_empty(), "expected an empty inventory");
        }
    }
}

/// The Go tests of Unicode aliases wrote NFC and NFD spellings of one name. The inventory holds only ASCII names, so
/// the plan refuses such a destination before any reservation, and an ASCII case alias is a destination collision.
#[test]
fn write_rejects_aliases_before_opening_jar_inputs() {
    for destinations in [
        &["lib/caf\u{e9}.jar", "lib/cafe\u{301}.jar"][..],
        &["lib/caf\u{e9}/first.jar", "lib/cafe\u{301}/second.jar"][..],
        &["lib/Plugin.jar", "lib/plugin.jar"][..],
    ] {
        let root = temp();
        let (mut recipe, catalogue) = sample_plan(root.path());
        write_file(
            Path::new(&catalogue.artifacts[0].root),
            b"invalid jar: the plan fails before this input opens",
        );
        let operation = recipe.operations[0].clone();
        recipe.assets.clear();
        recipe.operations.clear();
        for destination in destinations {
            recipe.assets.push(Asset::remainder(*destination));
            let mut operation = operation.clone();
            if let Operation::Jar { destination: value, .. } = &mut operation {
                *value = (*destination).to_owned();
            }
            recipe.operations.push(operation);
        }
        assert!(
            plan(&recipe, &catalogue).is_err(),
            "accepted the aliased destinations {destinations:?}"
        );
        assert_no_foreign_entries(root.path());
    }
}

/// An independent file asset and a remainder asset below it, or the reverse, collide in the plan. The collision fails
/// before a merge opens an input.
#[test]
fn write_rejects_file_directory_collisions_across_independent_assets() {
    for (independent_destination, remainder_destination) in [("lib/a", "lib/a/remainder.jar"), ("lib/a/independent.jar", "lib/a")] {
        for reverse in [false, true] {
            let root = temp();
            let (mut recipe, catalogue) = sample_plan(root.path());
            write_file(
                Path::new(&catalogue.artifacts[0].root),
                b"invalid jar: reservations fail before this input opens",
            );
            recipe.assets[0].destination = independent_destination.to_owned();
            recipe.assets[1].destination = remainder_destination.to_owned();
            if let Operation::Jar { destination, .. } = &mut recipe.operations[0] {
                *destination = remainder_destination.to_owned();
            }
            if reverse {
                recipe.assets.reverse();
            }
            let error = plan(&recipe, &catalogue).map(|_| ()).unwrap_err();
            assert!(format!("{error:#}").contains("destination collision"), "{error:#}");
            assert_no_foreign_entries(root.path());
        }
    }
}
