//! Tests of a copy recipe and of a copied tree: the modes, the transport files and the refused entries.

use super::*;

fn copy_recipe(mode: u32) -> Recipe {
    Recipe {
        version: VERSION,
        plugin: "resource".to_owned(),
        assets: vec![Asset::remainder("resource.txt")],
        operations: vec![Operation::Copy {
            destination: "resource.txt".to_owned(),
            mode,
            input: Reference::artifact("resource"),
        }],
    }
}

/// The Go case of mode zero kept the source mode. The plan files state 0644 or 0755, so mode zero is refused.
#[test]
fn copy_modes_override_the_source() {
    for (input_mode, output_mode) in [(0o555, 0o644), (0o644, 0o755)] {
        let root = temp();
        let input = root.path().join("resource.txt");
        write_file(&input, b"resource");
        chmod(&input, input_mode);
        let written = write_execution(&copy_recipe(output_mode), &catalogue(vec![file_artifact("resource", &input)]));
        assert_mode(&written.output.join("resource.txt"), output_mode);
        assert_eq!(written.inventory[0].mode, output_mode);
    }
    let root = temp();
    let input = root.path().join("resource.txt");
    write_file(&input, b"resource");
    expect_plan_error(
        &copy_recipe(0),
        &catalogue(vec![file_artifact("resource", &input)]),
        "unsupported file mode 0",
    );
}

#[test]
fn copy_tree_preserves_its_own_outputs_and_empty_root() {
    for empty in [false, true] {
        let root = temp();
        let source = root.path().join("source");
        fs::create_dir_all(&source).unwrap();
        chmod(&source, 0o750);
        if !empty {
            write_file(source.join("bin/tool"), b"executable");
            chmod(&source.join("bin/tool"), 0o751);
            write_file(source.join("lib/compiler.jar"), b"not classpath");
            fs::create_dir_all(source.join("empty/nested")).unwrap();
            chmod(&source.join("empty/nested"), 0o710);
            symlink("./bin/tool", &source.join("current"));
            symlink("empty", &source.join("empty-link"));
        }
        let (recipe, catalogue) = tree_plan(&source);
        let execution = plan(&recipe, &catalogue).unwrap();
        let output = root.path().join("plugin");
        let metadata = root.path().join("metadata.json");
        execution.write(&output, &metadata).unwrap();
        let inventory = filemeta::read(&metadata).unwrap();
        assert_ne!(inventory, []);
        for entry in &inventory {
            assert!(
                entry.relative_path == "kotlinc" || entry.relative_path.starts_with("kotlinc/"),
                "unowned output: {entry:?}"
            );
            let name = entry.relative_path.trim_start_matches("kotlinc").trim_start_matches('/');
            let actual = filemeta::inspect(&crate::paths::host(&source, name), &entry.relative_path).unwrap();
            assert_eq!(&actual, entry, "tree parity");
        }
        if empty {
            assert_eq!(inventory.len(), 1, "the empty tree lost its root");
        }
        assert!(!exists(&output.join("lib")), "an independent output entered the remainder");
    }
}

#[test]
fn copy_tree_materializes_bazel_transport_files_and_keeps_payload_links() {
    let root = temp();
    let license = root.path().join("backing/adoc/LICENSE");
    write_file(&license, b"license text");
    chmod(&license, 0o751);
    let transport = root.path().join("transport");
    symlink(&license, &transport.join("adoc/LICENSE"));
    symlink("adoc/LICENSE", &transport.join("current"));
    let (recipe, catalogue) = tree_plan(&transport);
    let written = write_execution(&recipe, &catalogue);
    let materialized = written.output.join("kotlinc/adoc/LICENSE");
    assert_content(&materialized, "license text");
    // A copied tree declares no executable file, so the mode of the backing file changes nothing.
    assert_mode(&materialized, 0o644);
    assert_link(&written.output.join("kotlinc/current"), "adoc/LICENSE");
    for entry in &written.inventory {
        if entry.relative_path == "kotlinc/adoc/LICENSE" {
            assert_eq!(
                entry.entry_type,
                filemeta::EntryType::File,
                "the transport file entered the inventory as a link"
            );
        }
    }
}

#[test]
fn copy_tree_copies_into_plugin_root() {
    let root = temp();
    let source = root.path().join("source");
    write_file(source.join("bin/tool"), b"tool");
    let (mut recipe, catalogue) = tree_plan(&source);
    recipe.assets[0].destination = String::new();
    recipe.operations[0] = Operation::CopyTree {
        destination: String::new(),
        input: Reference::artifact("tree"),
    };
    let written = write_execution(&recipe, &catalogue);
    assert_eq!(read_bytes(written.output.join("bin/tool")), b"tool");
    assert!(
        written.inventory.iter().all(|entry| !entry.relative_path.is_empty()),
        "the plugin root entered the inventory"
    );
}

#[test]
fn copy_tree_rejects_declared_descendant_collision_before_writing() {
    let root = temp();
    let source = root.path().join("source");
    write_file(source.join("lib/compiler.jar"), b"tree content");
    let (mut recipe, catalogue) = tree_plan(&source);
    recipe.assets[1] = Asset::remainder("kotlinc/lib/compiler.jar");
    recipe.operations.push(jar("kotlinc/lib/compiler.jar", Vec::new()));
    expect_write_failure(&recipe, &catalogue, "conflicting output destination");
}

/// A tree entry and a jar spell one directory in two ways. The names conflict on every file system, and the check runs
/// before the first write.
#[test]
fn two_spellings_of_one_name_fail_before_the_first_write() {
    let root = temp();
    let source = root.path().join("source");
    write_file(source.join("Lib/compiler.jar"), b"tree content");
    let (mut recipe, catalogue) = tree_plan(&source);
    recipe.assets[1] = Asset::remainder("kotlinc/lib/plugin.jar");
    recipe.operations.push(jar("kotlinc/lib/plugin.jar", Vec::new()));
    let (output, inventory) = (root.path().join("output"), root.path().join("inventory.json"));
    let error = plan(&recipe, &catalogue).unwrap().write(&output, &inventory).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        r#"conflicting output destinations "kotlinc/Lib" and "kotlinc/lib""#
    );
    assert_no_outputs(&output, &inventory);
}

#[test]
fn copy_tree_rejects_unsafe_bazel_transport_files_before_writing() {
    type Prepare = fn(&Path, &Path);
    let scenarios: [(&str, Prepare); 3] = [
        ("path mismatch", |root, transport| {
            let target = root.join("backing/other/LICENSE");
            write_file(&target, b"license");
            symlink(&target, &transport.join("adoc/LICENSE"));
        }),
        ("conflicting roots", |root, transport| {
            for name in ["adoc/LICENSE", "css/LICENSE"] {
                let target = root.join(distpath::dir(name)).join(name);
                write_file(&target, name.as_bytes());
                symlink(&target, &transport.join(name));
            }
        }),
        ("linked parent", |root, transport| {
            let real_parent = root.join("real/adoc");
            write_file(real_parent.join("LICENSE"), b"license");
            let backing = root.join("backing");
            fs::create_dir(&backing).unwrap();
            symlink(&real_parent, &backing.join("adoc"));
            symlink(backing.join("adoc/LICENSE"), &transport.join("adoc/LICENSE"));
        }),
    ];
    for (name, prepare) in scenarios {
        let root = temp();
        let transport = root.path().join("transport");
        fs::create_dir(&transport).unwrap();
        prepare(root.path(), &transport);
        let (recipe, catalogue) = tree_plan(&transport);
        let execution = plan(&recipe, &catalogue).unwrap();
        assert!(
            execution
                .write(&root.path().join("output"), &root.path().join("inventory.json"))
                .is_err(),
            "{name}: accepted an unsafe transport tree"
        );
        assert_no_foreign_entries(root.path());
    }
}

#[test]
fn copy_tree_rejects_unsafe_entries_before_writing() {
    type Mutate = fn(&Path) -> std::io::Result<()>;
    let scenarios: [(&str, Mutate); 14] = [
        ("missing", |source| fs::remove_dir(source)),
        ("root link", |source| {
            fs::remove_dir(source)?;
            symlink(".", source);
            Ok(())
        }),
        ("root file", |source| {
            fs::remove_dir(source)?;
            fs::write(source, b"file")
        }),
        ("missing link", |source| {
            symlink("missing", &source.join("link"));
            Ok(())
        }),
        ("escaping link", |source| {
            symlink("../outside", &source.join("link"));
            Ok(())
        }),
        ("absolute link", |source| {
            symlink(source, &source.join("link"));
            Ok(())
        }),
        ("directory cycle", |source| {
            symlink(".", &source.join("link"));
            Ok(())
        }),
        ("file traversal", |source| {
            fs::write(source.join("file"), b"")?;
            symlink("file/../file", &source.join("link"));
            Ok(())
        }),
        ("hard link", |source| {
            fs::write(source.join("file"), b"")?;
            fs::hard_link(source.join("file"), source.join("alias"))
        }),
        ("case alias", |source| {
            fs::write(source.join("file"), b"")?;
            symlink("FILE", &source.join("alias"));
            Ok(())
        }),
        ("special file", |source| {
            let status = std::process::Command::new("mkfifo").arg(source.join("pipe")).status()?;
            assert!(status.success());
            Ok(())
        }),
        ("unsafe name", |source| fs::write(source.join("bad:name"), b"")),
        ("nested collision", |source| {
            fs::create_dir(source.join("nested"))?;
            fs::write(source.join("nested/Stra\u{df}e"), b"")?;
            fs::OpenOptions::new()
                .write(true)
                .create_new(true)
                .open(source.join("nested/STRASSE"))
                .map(|_| ())
        }),
        ("link cycle", |source| {
            symlink("second", &source.join("first"));
            symlink("first", &source.join("second"));
            Ok(())
        }),
    ];
    for (name, mutate) in scenarios {
        let root = temp();
        let source = root.path().join("source");
        fs::create_dir(&source).unwrap();
        let (recipe, catalogue) = tree_plan(&source);
        let execution = plan(&recipe, &catalogue).unwrap();
        if let Err(error) = mutate(&source) {
            if name == "nested collision" && error.kind() == std::io::ErrorKind::AlreadyExists {
                eprintln!("The file system prevents two aliased source names");
                continue;
            }
            panic!("{name}: {error}");
        }
        let output = root.path().join("plugin");
        let metadata = root.path().join("metadata.json");
        assert!(execution.write(&output, &metadata).is_err(), "{name}: accepted an unsafe tree");
        for file in [&output, &metadata] {
            assert!(!exists(file), "{name}: wrote output before the tree validation: {}", file.display());
        }
    }
}
