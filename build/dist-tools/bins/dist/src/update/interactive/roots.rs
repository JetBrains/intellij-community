// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The directories where the dialog looks for IDE homes, and the parent of a new home, on each OS.
//!
//! Toolbox 2 puts a home directly in a directory of the list. Toolbox 1 puts a home at
//! `<apps>/<tool>/ch-<n>/<build>`, and on macOS the `.app` goes one level below that.

use std::fs;
use std::path::{Path, PathBuf};

use crate::update::ide_paths::{Env, Os};

/// Returns the directories that can hold IDE homes directly, in the order of the list. A directory can be absent.
///
/// - macOS: `/Applications`, `~/Applications` and `~/Applications/JetBrains Toolbox`.
/// - Windows: `%LOCALAPPDATA%\Programs`, the place of Toolbox 2 and of an install for one user, and
///   `%ProgramFiles%\JetBrains`, the place of an install for all users.
/// - Linux: the `apps` directory of Toolbox, `~/Applications`, `~/opt`, `/opt` and `/opt/jetbrains`.
pub(crate) fn app_roots(env: &Env) -> Vec<PathBuf> {
    let user = &env.user_home;
    match env.os {
        Os::Mac => vec![
            PathBuf::from("/Applications"),
            user.join("Applications"),
            user.join("Applications/JetBrains Toolbox"),
        ],
        Os::Windows => {
            let mut roots = vec![local_app_data(env).join("Programs")];
            if let Some(program_files) = env.var("ProgramFiles") {
                roots.push(Path::new(program_files).join("JetBrains"));
            }
            roots
        }
        Os::Linux => vec![
            toolbox_apps(env),
            user.join("Applications"),
            user.join("opt"),
            PathBuf::from("/opt"),
            PathBuf::from("/opt/jetbrains"),
        ],
    }
}

/// Returns the `apps` directory of Toolbox 1, which holds `<tool>/ch-<n>/<build>`.
pub(crate) fn toolbox_apps(env: &Env) -> PathBuf {
    match env.os {
        Os::Mac => env.user_home.join("Library/Application Support/JetBrains/Toolbox/apps"),
        Os::Windows => local_app_data(env).join("JetBrains").join("Toolbox").join("apps"),
        Os::Linux => env
            .var("XDG_DATA_HOME")
            .map_or_else(|| env.user_home.join(".local/share"), PathBuf::from)
            .join("JetBrains/Toolbox/apps"),
    }
}

/// Returns the parent of a new home: `~/Applications` on macOS and Linux, and `%LOCALAPPDATA%\Programs` on Windows.
pub(crate) fn new_home_parent(env: &Env) -> PathBuf {
    match env.os {
        Os::Mac | Os::Linux => env.user_home.join("Applications"),
        Os::Windows => local_app_data(env).join("Programs"),
    }
}

/// Returns the directories of Toolbox 1 below `apps` that hold IDE homes directly: each `<tool>/ch-<n>`, and on macOS
/// each `<tool>/ch-<n>/<build>`. The order is the order of the names.
pub(crate) fn toolbox_channel_roots(apps: &Path, os: Os) -> Vec<PathBuf> {
    let mut roots = Vec::new();
    for tool in sorted_directories(apps) {
        for channel in sorted_directories(&tool) {
            let is_channel = channel
                .file_name()
                .and_then(|name| name.to_str())
                .is_some_and(|name| name.starts_with("ch-"));
            if !is_channel {
                continue;
            }
            if os == Os::Mac {
                roots.extend(sorted_directories(&channel));
            } else {
                roots.push(channel);
            }
        }
    }
    roots
}

/// The local application data of the user on Windows.
fn local_app_data(env: &Env) -> PathBuf {
    env.var("LOCALAPPDATA")
        .map_or_else(|| env.user_home.join("AppData").join("Local"), PathBuf::from)
}

/// The directories directly in `parent`, sorted by name. An absent parent has none.
fn sorted_directories(parent: &Path) -> Vec<PathBuf> {
    let Ok(entries) = fs::read_dir(parent) else {
        return Vec::new();
    };
    let mut directories: Vec<PathBuf> = entries
        .filter_map(|entry| entry.ok().map(|entry| entry.path()))
        .filter(|path| path.is_dir())
        .collect();
    directories.sort();
    directories
}

#[cfg(test)]
mod tests;
