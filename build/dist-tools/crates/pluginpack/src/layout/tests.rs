use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

use planfile::contract::{Artifact, Asset, Catalogue, LayoutAsset, LayoutAssets, LayoutTransform, Recipe, Reference, VERSION};
use testkit::require_case_error;

use crate::layout_archive::{EntryKind, LayoutArchive};
use crate::plan;
use crate::tests::*;

mod archives;
mod hard_links;
mod layouts;
mod trees;

fn archive_catalogue(file: &Path) -> Catalogue {
    catalogue(vec![file_artifact("archive", file)])
}

fn one_archive(transform: LayoutTransform) -> LayoutAssets {
    layout(&[Reference::artifact("archive")], vec![layout_asset("", &[0], Some(transform))])
}

/// Writes `gdb.tar.gz` with `entries` below `root` and returns its path.
fn gdb_archive(root: &Path, entries: &[TarEntry]) -> PathBuf {
    let archive = root.join("gdb.tar.gz");
    write_tar_gz(&archive, entries);
    archive
}

/// Writes the tree of the tar archive with `entries` to `payload`, as the layout of one archive does.
fn write_tar_payload(entries: &[TarEntry]) -> Written {
    let root = temp();
    let archive = gdb_archive(root.path(), entries);
    write_execution(
        &layout_tree_recipe("payload", one_archive(archive_tree(0, Vec::new()))),
        &archive_catalogue(&archive),
    )
}

/// The file `bin/ld` and its hard link `bin/ld.bfd`, both with `mode`.
fn ld_and_hard_link(mode: u32) -> [TarEntry; 2] {
    [tar_file("bin/ld", "ld", mode), tar_hard_link("bin/ld.bfd", "bin/ld", mode)]
}

/// The layout tree recipe of the archive `assets.zip`, which the transport directory states as a link to the zip
/// `backing/<backing_name>` with the entry `payload.txt`. It returns the recipe and its catalogue.
fn transported_archive(root: &Path, backing_name: &str) -> (Recipe, Catalogue) {
    let archive = root.join("backing").join(backing_name);
    write_zip(&archive, &[zip_entry("payload.txt", "payload")]);
    let transport = root.join("transport");
    symlink(&archive, &transport.join("assets.zip"));
    let layout = layout(
        &[member("archive", "assets.zip")],
        vec![layout_asset("", &[0], Some(archive_tree(0, Vec::new())))],
    );
    (
        layout_tree_recipe("payload", layout),
        catalogue(vec![directory_artifact("archive", &transport)]),
    )
}
