//! The overlays of the signed native entries of a library jar: a merged library source, an extracted archive, and a
//! plain copy.

use std::fs::File;
use std::io::Read as _;
use std::path::Path;

use planfile::contract::{Artifact, Asset, Catalogue, Filter, Manifest, Operation, Recipe, Reference, Source};

use super::*;

/// The library jar of the tests, with a native entry and a class, and the overlay of its native entry.
fn library_with_overlay(root: &Path) -> Artifact {
    let library = root.join("library.jar");
    write_zip(
        &library,
        &[
            zip_entry("darwin-aarch64/libnative.dylib", "unsigned"),
            zip_entry("com/Native.class", "class"),
        ],
    );
    // The native files tool writes the overlay with the jar writer, so it has an `__index__` too.
    let overlay = root.join("library.jar.zip");
    write_zip(
        &overlay,
        &[
            zip_entry("darwin-aarch64/libnative.dylib", "signed"),
            zip_entry("__index__", "index"),
        ],
    );
    Artifact {
        overlay: overlay.to_string_lossy().into_owned(),
        ..file_artifact("library", &library)
    }
}

fn jar_entry(jar: &Path, name: &str) -> String {
    let mut archive = zip::ZipArchive::new(File::open(jar).unwrap()).unwrap();
    let mut content = String::new();
    archive.by_name(name).unwrap().read_to_string(&mut content).unwrap();
    content
}

fn one_jar(sources: Vec<Source>) -> Recipe {
    Recipe {
        plugin: "overlay".to_owned(),
        assets: vec![Asset::remainder("lib/library.jar")],
        operations: vec![jar("lib/library.jar", sources)],
    }
}

fn library_catalogue(artifact: Artifact) -> Catalogue {
    catalogue(vec![artifact])
}

#[test]
fn a_merged_library_source_takes_the_signed_entries_of_its_overlay() {
    let root = temp();
    let recipe = one_jar(vec![archive_source(
        Reference::artifact("library"),
        Filter::Library,
        Manifest::Drop,
    )]);
    let written = write_execution(&recipe, &library_catalogue(library_with_overlay(root.path())));
    let jar = written.output.join("lib/library.jar");
    assert_eq!(jar_entry(&jar, "darwin-aarch64/libnative.dylib"), "signed");
    assert_eq!(jar_entry(&jar, "com/Native.class"), "class");
}

#[test]
fn an_extracted_archive_takes_the_signed_entries_of_its_overlay_before_the_mapping() {
    let root = temp();
    let layout = layout(
        &[Reference::artifact("library")],
        vec![layout_asset(
            "",
            &[0],
            Some(archive_tree(0, vec![mapping("darwin-aarch64/**", 1, "native")])),
        )],
    );
    let written = write_execution(
        &layout_jar_recipe(layout.clone()),
        &library_catalogue(library_with_overlay(root.path())),
    );
    assert_eq!(
        jar_entry(&written.output.join("lib/layout.jar"), "native/libnative.dylib"),
        "signed"
    );

    let written = write_execution(
        &layout_tree_recipe("payload", layout),
        &library_catalogue(library_with_overlay(root.path())),
    );
    assert_content(&written.output.join("payload/native/libnative.dylib"), "signed");
}

#[test]
fn a_plain_copy_of_a_jar_with_signed_entries_is_refused() {
    let root = temp();
    let recipe = Recipe {
        plugin: "overlay".to_owned(),
        assets: vec![Asset::remainder("lib/library.jar")],
        operations: vec![Operation::Copy {
            destination: "lib/library.jar".to_owned(),
            mode: 0o644,
            input: Reference::artifact("library"),
        }],
    };
    let artifact = library_with_overlay(root.path());
    expect_write_failure(
        &recipe,
        &library_catalogue(artifact.clone()),
        "the input library is copied as it is, but it has signed native entries: darwin-aarch64/libnative.dylib",
    );

    // An empty overlay names no signed entry, so the copy keeps the jar.
    let empty = root.path().join("empty.zip");
    write_zip(&empty, &[]);
    let artifact = Artifact {
        overlay: empty.to_string_lossy().into_owned(),
        ..artifact
    };
    let written = write_execution(&recipe, &library_catalogue(artifact));
    assert_eq!(
        jar_entry(&written.output.join("lib/library.jar"), "darwin-aarch64/libnative.dylib"),
        "unsigned"
    );
}

#[test]
fn only_a_file_input_takes_an_overlay() {
    let root = temp();
    let artifact = Artifact {
        overlay: root.path().join("tree.zip").to_string_lossy().into_owned(),
        ..directory_artifact("tree", root.path())
    };
    let recipe = Recipe {
        plugin: "overlay".to_owned(),
        assets: vec![tree_asset("tree")],
        operations: vec![Operation::CopyTree {
            destination: "tree".to_owned(),
            input: Reference::artifact("tree"),
        }],
    };
    expect_plan_error(&recipe, &catalogue(vec![artifact]), "only a file input takes an overlay");
}
