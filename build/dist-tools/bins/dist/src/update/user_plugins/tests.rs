// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs::{self, File};
use std::io::{self, Write as _};
use std::path::{Path, PathBuf};

use testkit::{TempDir, read_text, require_absent, require_error, write_file};
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use crate::update::ide_paths::IdePaths;
use crate::update::repository::suffixed;
use crate::update::stage::{NEW_SUFFIX, OLD_SUFFIX};
use crate::update::user_plugins::{
    Outcome, StagedPlugins, Target, choose_target, installed_plugin_dirs, plugin_id, replace_plugins, replace_plugins_with,
    restore_interrupted, stage_plugins,
};
use crate::update::{IndexRow, Progress};

fn rows(directories: &[&str]) -> Vec<IndexRow> {
    directories
        .iter()
        .map(|directory| IndexRow {
            module: format!("intellij.{directory}"),
            directory: (*directory).to_owned(),
            label: format!("//build:pool_{directory}"),
        })
        .collect()
}

/// The bytes of a jar with one entry `META-INF/plugin.xml`.
fn jar_bytes(descriptor: &str) -> Vec<u8> {
    let mut writer = ZipWriter::new(io::Cursor::new(Vec::new()));
    writer.start_file("META-INF/plugin.xml", SimpleFileOptions::default()).unwrap();
    writer.write_all(descriptor.as_bytes()).unwrap();
    writer.finish().unwrap().into_inner()
}

fn descriptor(id: &str) -> String {
    format!("<idea-plugin><id>{id}</id><name>Name of {id}</name><vendor>JetBrains</vendor></idea-plugin>")
}

/// Writes an installed plugin: `lib/main.jar` with the descriptor of `id`, and `version.txt`.
fn install_plugin(plugins_dir: &Path, directory: &str, id: &str, version: &str) {
    write_file(plugins_dir.join(directory).join("lib/main.jar"), jar_bytes(&descriptor(id)));
    write_file(plugins_dir.join(directory).join("version.txt"), version);
}

/// Writes `<repository>/<directory>.zip` of a pool: the jar of `id`, `version.txt` and the executable `bin/tool`.
fn write_pool_zip(repository: &Path, directory: &str, id: &str, version: &str) {
    fs::create_dir_all(repository).unwrap();
    let file = File::create(repository.join(format!("{directory}.zip"))).unwrap();
    let mut writer = ZipWriter::new(file);
    let options = SimpleFileOptions::default();
    writer
        .add_directory(format!("{directory}/"), options.unix_permissions(0o755))
        .unwrap();
    writer
        .start_file(format!("{directory}/lib/main.jar"), options.unix_permissions(0o644))
        .unwrap();
    writer.write_all(&jar_bytes(&descriptor(id))).unwrap();
    writer
        .start_file(format!("{directory}/version.txt"), options.unix_permissions(0o644))
        .unwrap();
    writer.write_all(version.as_bytes()).unwrap();
    writer
        .start_file(format!("{directory}/bin/tool"), options.unix_permissions(0o755))
        .unwrap();
    writer.write_all(b"#!/bin/sh\n").unwrap();
    writer.finish().unwrap();
}

/// The plugins directory, the repository and the startup script directory of one test.
struct Case {
    _temporary: TempDir,
    plugins: PathBuf,
    repository: PathBuf,
    script: PathBuf,
}

impl Case {
    fn new() -> Self {
        let temporary = TempDir::new();
        let plugins = temporary.path().join("config/plugins");
        let repository = temporary.path().join("repository");
        let script = temporary.path().join("system/plugins");
        fs::create_dir_all(&plugins).unwrap();
        Self {
            _temporary: temporary,
            plugins,
            repository,
            script,
        }
    }

    fn staged(&self, directories: &[&str]) -> StagedPlugins {
        StagedPlugins {
            plugins_dir: self.plugins.clone(),
            startup_script_dir: self.script.clone(),
            directories: directories.iter().map(|directory| (*directory).to_owned()).collect(),
        }
    }

    fn version(&self, directory: &str) -> String {
        read_text(self.plugins.join(directory).join("version.txt"))
    }
}

fn paths(root: &Path, name: &str) -> IdePaths {
    IdePaths {
        selector: Some(name.to_owned()),
        config: root.join(name),
        plugins: root.join(name).join("plugins"),
        system: root.join("caches").join(name),
    }
}

#[test]
fn the_installed_plugin_directories_follow_the_index_order() {
    let case = Case::new();
    install_plugin(&case.plugins, "kotlin", "org.jetbrains.kotlin", "1");
    install_plugin(&case.plugins, "amper", "org.jetbrains.amper", "1");
    install_plugin(&case.plugins, "other", "com.example.other", "1");
    write_file(case.plugins.join("nativeDebug-plugin"), "a file, not a directory");
    assert_eq!(
        installed_plugin_dirs(&case.plugins, &rows(&["amper", "go", "kotlin", "nativeDebug-plugin"])),
        ["amper", "kotlin"]
    );
    assert_eq!(
        installed_plugin_dirs(&case.plugins.join("absent"), &rows(&["amper"])),
        Vec::<String>::new()
    );
}

#[test]
fn the_target_is_the_plugins_directory_of_the_staged_home() {
    let temporary = TempDir::new();
    let root = temporary.path();
    let old = paths(root, "IntelliJIdea2027.1");
    let new = paths(root, "IntelliJIdea2027.2");
    install_plugin(&old.plugins, "amper", "org.jetbrains.amper", "1");
    install_plugin(&old.plugins, "kotlin", "org.jetbrains.kotlin", "1");
    let index = rows(&["amper", "kotlin"]);
    let built = ["amper".to_owned()];
    let base = root.join("apps/Idea.app");

    assert_eq!(
        choose_target(&base, Some(&old.plugins), &old, &built, &index),
        Target::Replace {
            directories: vec!["amper".to_owned()],
            not_built: vec!["kotlin".to_owned()],
        }
    );

    let Target::Skip(reason) = choose_target(&base, Some(&old.plugins), &new, &built, &index) else {
        panic!("another selector without its config directory replaces nothing");
    };
    assert!(reason.contains("imports the previous configuration"), "{reason}");

    install_plugin(&new.plugins, "kotlin", "org.jetbrains.kotlin", "1");
    assert_eq!(
        choose_target(&base, Some(&old.plugins), &new, &built, &index),
        Target::Replace {
            directories: Vec::new(),
            not_built: vec!["kotlin".to_owned()],
        },
        "an existing config directory of the new selector is the target"
    );
    assert_eq!(
        choose_target(&base, None, &paths(root, "Absent"), &built, &index),
        Target::Replace {
            directories: Vec::new(),
            not_built: Vec::new(),
        }
    );

    let inside = IdePaths {
        selector: None,
        config: base.join("Contents/config"),
        plugins: base.join("Contents/config/plugins"),
        system: base.join("Contents/system"),
    };
    let Target::Skip(reason) = choose_target(&base, Some(&inside.plugins), &inside, &built, &index) else {
        panic!("a plugins directory inside the home replaces nothing");
    };
    assert!(reason.contains("inside the IDE home"), "{reason}");
}

#[test]
fn a_staged_build_replaces_the_installed_plugin_and_keeps_the_others() {
    let case = Case::new();
    install_plugin(&case.plugins, "amper", "org.jetbrains.amper", "old");
    install_plugin(&case.plugins, "other", "com.example.other", "old");
    write_file(case.plugins.join("amper/stale.txt"), "only in the old build");
    write_pool_zip(&case.repository, "amper", "org.jetbrains.amper", "new");
    stage_plugins(&case.plugins, &case.repository, &["amper".to_owned()]).unwrap();
    assert_eq!(case.version("amper"), "old", "staging changes no installed plugin");

    let outcomes = replace_plugins(&case.staged(&["amper"]), &Progress::silent());
    assert_eq!(outcomes, [("amper".to_owned(), Outcome::Replaced)]);
    assert_eq!(case.version("amper"), "new");
    require_absent(case.plugins.join("amper/stale.txt"));
    assert_eq!(case.version("other"), "old");
    require_absent(suffixed(&case.plugins, NEW_SUFFIX));
    require_absent(suffixed(&case.plugins, OLD_SUFFIX));
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt as _;
        let mode = |path: PathBuf| fs::metadata(path).unwrap().permissions().mode() & 0o777;
        assert_eq!(mode(case.plugins.join("amper/bin/tool")), 0o755);
        assert_eq!(mode(case.plugins.join("amper/version.txt")), 0o644);
    }
}

#[test]
fn another_id_skips_the_plugin() {
    let case = Case::new();
    install_plugin(&case.plugins, "amper", "com.example.amper", "old");
    write_pool_zip(&case.repository, "amper", "org.jetbrains.amper", "new");
    stage_plugins(&case.plugins, &case.repository, &["amper".to_owned()]).unwrap();
    let outcomes = replace_plugins(&case.staged(&["amper"]), &Progress::silent());
    let [(_, Outcome::Skipped(reason))] = &outcomes[..] else {
        panic!("{outcomes:?}");
    };
    assert!(
        reason.contains("com.example.amper") && reason.contains("org.jetbrains.amper"),
        "{reason}"
    );
    assert_eq!(case.version("amper"), "old");
    require_absent(suffixed(&case.plugins, NEW_SUFFIX));
}

#[test]
fn the_plugin_id_falls_back_to_the_name_and_needs_one_descriptor() {
    let temporary = TempDir::new();
    let plugin = temporary.path().join("plugin");
    write_file(
        plugin.join("lib/main.jar"),
        jar_bytes("<idea-plugin><name>Only a name</name></idea-plugin>"),
    );
    write_file(plugin.join("lib/other.txt"), "not a jar");
    assert_eq!(plugin_id(&plugin).unwrap(), "Only a name");

    write_file(plugin.join("lib/second.jar"), jar_bytes(&descriptor("a")));
    require_error(plugin_id(&plugin), "more than one jar holds META-INF/plugin.xml");

    let empty = temporary.path().join("empty");
    fs::create_dir_all(empty.join("lib")).unwrap();
    require_error(plugin_id(&empty), "no jar in");
    require_error(plugin_id(&temporary.path().join("absent")), "cannot list");
}

#[test]
fn a_failed_rename_puts_the_installed_plugin_back() {
    let case = Case::new();
    install_plugin(&case.plugins, "amper", "org.jetbrains.amper", "old");
    install_plugin(&case.plugins, "kotlin", "org.jetbrains.kotlin", "old");
    write_pool_zip(&case.repository, "amper", "org.jetbrains.amper", "new");
    write_pool_zip(&case.repository, "kotlin", "org.jetbrains.kotlin", "new");
    stage_plugins(&case.plugins, &case.repository, &["amper".to_owned(), "kotlin".to_owned()]).unwrap();
    let new_root = suffixed(&case.plugins, NEW_SUFFIX);
    let mut rename = |from: &Path, to: &Path| {
        if from == new_root.join("amper") {
            return Err(io::Error::other("locked"));
        }
        fs::rename(from, to)
    };
    let outcomes = replace_plugins_with(&case.staged(&["amper", "kotlin"]), &Progress::silent(), &mut rename);
    let [(_, Outcome::Failed(reason)), (_, Outcome::Replaced)] = &outcomes[..] else {
        panic!("{outcomes:?}");
    };
    assert!(reason.contains("back in place"), "{reason}");
    assert_eq!(case.version("amper"), "old");
    assert_eq!(case.version("kotlin"), "new", "the next plugin goes on");
}

#[test]
fn a_staging_of_an_earlier_run_goes_away() {
    let case = Case::new();
    write_file(suffixed(&case.plugins, NEW_SUFFIX).join("stale/version.txt"), "stale");
    write_file(suffixed(&case.plugins, &format!("{NEW_SUFFIX}.tmp-123")).join("x"), "stale");
    write_pool_zip(&case.repository, "amper", "org.jetbrains.amper", "new");
    stage_plugins(&case.plugins, &case.repository, &["amper".to_owned()]).unwrap();
    let new_root = suffixed(&case.plugins, NEW_SUFFIX);
    require_absent(new_root.join("stale"));
    require_absent(suffixed(&case.plugins, &format!("{NEW_SUFFIX}.tmp-123")));
    assert_eq!(read_text(new_root.join("amper/version.txt")), "new");
}

#[test]
fn a_pending_startup_script_stops_the_replacement() {
    let case = Case::new();
    install_plugin(&case.plugins, "amper", "org.jetbrains.amper", "old");
    write_pool_zip(&case.repository, "amper", "org.jetbrains.amper", "new");
    stage_plugins(&case.plugins, &case.repository, &["amper".to_owned()]).unwrap();
    write_file(case.script.join("action.script"), "pending");
    assert_eq!(replace_plugins(&case.staged(&["amper"]), &Progress::silent()), Vec::new());
    assert_eq!(case.version("amper"), "old");
    assert!(
        suffixed(&case.plugins, NEW_SUFFIX).join("amper").is_dir(),
        "the next run removes the staging"
    );
}

#[test]
fn a_plugin_of_an_interrupted_run_goes_back_into_place() {
    let case = Case::new();
    let old_root = suffixed(&case.plugins, OLD_SUFFIX);
    install_plugin(&old_root, "amper", "org.jetbrains.amper", "old");
    install_plugin(&old_root, "kotlin", "org.jetbrains.kotlin", "older");
    install_plugin(&case.plugins, "kotlin", "org.jetbrains.kotlin", "current");
    assert_eq!(replace_plugins(&case.staged(&[]), &Progress::silent()), Vec::new());
    assert_eq!(case.version("amper"), "old", "the only copy goes back");
    assert_eq!(case.version("kotlin"), "current");
    require_absent(&old_root);
}

#[test]
fn a_zip_entry_outside_the_plugin_directory_is_refused() {
    let case = Case::new();
    write_pool_zip(&case.repository, "amper", "org.jetbrains.amper", "new");
    fs::rename(case.repository.join("amper.zip"), case.repository.join("kotlin.zip")).unwrap();
    require_error(
        stage_plugins(&case.plugins, &case.repository, &["kotlin".to_owned()]),
        "which is not below kotlin/",
    );
    require_absent(suffixed(&case.plugins, NEW_SUFFIX));
}

#[test]
fn a_failed_restore_keeps_the_previous_build_in_its_directory() {
    let case = Case::new();
    install_plugin(&case.plugins, "amper", "org.jetbrains.amper", "old");
    write_pool_zip(&case.repository, "amper", "org.jetbrains.amper", "new");
    stage_plugins(&case.plugins, &case.repository, &["amper".to_owned()]).unwrap();
    let new_root = suffixed(&case.plugins, NEW_SUFFIX);
    let old_root = suffixed(&case.plugins, OLD_SUFFIX);
    let mut rename = |from: &Path, to: &Path| {
        if from == new_root.join("amper") || from == old_root.join("amper") {
            return Err(io::Error::other("locked"));
        }
        fs::rename(from, to)
    };
    let outcomes = replace_plugins_with(&case.staged(&["amper"]), &Progress::silent(), &mut rename);
    let [(_, Outcome::Failed(reason))] = &outcomes[..] else {
        panic!("{outcomes:?}");
    };
    assert!(reason.contains("cannot rename") && reason.contains("back"), "{reason}");
    assert_eq!(
        read_text(old_root.join("amper/version.txt")),
        "old",
        "the only copy stays in the directory of the previous builds"
    );

    assert!(restore_interrupted(&case.plugins, &Progress::silent()), "a later run puts it back");
    assert_eq!(case.version("amper"), "old");
    require_absent(&old_root);
}

#[cfg(unix)]
#[test]
fn a_linked_plugin_directory_is_no_installed_plugin() {
    let case = Case::new();
    install_plugin(&case.plugins.with_file_name("source"), "amper", "org.jetbrains.amper", "dev");
    std::os::unix::fs::symlink(case.plugins.with_file_name("source/amper"), case.plugins.join("amper")).unwrap();
    assert_eq!(installed_plugin_dirs(&case.plugins, &rows(&["amper"])), Vec::<String>::new());
}
