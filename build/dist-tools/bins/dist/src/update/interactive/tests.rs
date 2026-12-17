// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::cell::RefCell;
use std::collections::{BTreeMap, VecDeque};
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::Result;
use testkit::{TempDir, read_text, require_absent, require_error, write_file};

use crate::bazel::{BuildFailed, join_slash};
use crate::update::ide_paths::{Env, Os, PRODUCT_INFO};
use crate::update::interactive::menu::{Choice, Menu, line_select};
use crate::update::interactive::{
    Console, Host, Plugins, ProcessInfo, SAVED_CHOICE_FILE, STOPPED, SavedChoice, Watch, arguments_of_cmdline, check_terminal, dialog,
    home_of_input, launcher_directories, list_bundles, parent_of_stat, read_saved_choice, repeat_last,
};
use crate::update::repository::suffixed;
use crate::update::stage::{NEW_SUFFIX, OLD_SUFFIX, PRODUCT_INFO_IN_BASE};
use crate::update::user_plugins::StagedPlugins;
use crate::update::{InstallOptions, ProductCatalog, Progress, Staged, staging_base};

mod homes;
mod last;
mod plugins;
mod stops;
mod wait;

const MACOS: bool = cfg!(target_os = "macos");

/// A console that answers with the scripted lines and then reports the end of the input.
struct ScriptedConsole {
    answers: VecDeque<String>,
    output: String,
}

impl ScriptedConsole {
    fn new(answers: &[&str]) -> Self {
        Self {
            answers: answers.iter().map(|answer| (*answer).to_owned()).collect(),
            output: String::new(),
        }
    }
}

impl Console for ScriptedConsole {
    fn read_line(&mut self) -> Result<Option<String>> {
        Ok(self.answers.pop_front())
    }

    fn write(&mut self, text: &str) {
        self.output.push_str(text);
    }
}

/// A host with fixed facts. `processes` gives one snapshot per call, and the last snapshot stays.
#[derive(Default)]
struct FakeHost {
    roots: Vec<PathBuf>,
    /// The parent of a new home.
    new_parent: Option<PathBuf>,
    /// The home directory of the user.
    user_home: Option<PathBuf>,
    ancestors: Vec<ProcessInfo>,
    no_detection: bool,
    launch_fails: bool,
    snapshots: RefCell<VecDeque<Vec<ProcessInfo>>>,
    /// The staged home that a sleep must still see: the apply step comes after the last wait.
    staged: Option<PathBuf>,
    sleeps: RefCell<u32>,
    launches: RefCell<Vec<PathBuf>>,
    /// The facts that decide the directories of an IDE. `None` shows no plugins directory.
    ide_env: Option<Env>,
}

impl Host for FakeHost {
    fn app_roots(&self) -> Vec<PathBuf> {
        self.roots.clone()
    }

    fn new_home_parent(&self) -> Option<PathBuf> {
        self.new_parent.clone()
    }

    fn home_dir(&self) -> Option<PathBuf> {
        self.user_home.clone()
    }

    fn ancestors(&self) -> Vec<ProcessInfo> {
        self.ancestors.clone()
    }

    fn processes(&self) -> Option<Vec<ProcessInfo>> {
        if self.no_detection {
            return None;
        }
        let mut snapshots = self.snapshots.borrow_mut();
        Some(if snapshots.len() > 1 {
            snapshots.pop_front().unwrap()
        } else {
            snapshots.front().cloned().unwrap_or_default()
        })
    }

    fn launch(&self, base: &Path) -> Result<()> {
        self.launches.borrow_mut().push(base.to_path_buf());
        if self.launch_fails {
            anyhow::bail!("no launcher");
        }
        Ok(())
    }

    fn ide_env(&self) -> Option<Env> {
        self.ide_env.clone()
    }

    fn sleep(&self, duration: Duration) {
        assert_eq!(duration, Duration::from_millis(500));
        if let Some(staged) = &self.staged {
            assert!(staged.is_dir(), "the apply step ran before the wait ended");
        }
        *self.sleeps.borrow_mut() += 1;
    }
}

/// The base and the home of an IDE named `name` in `parent`, in the form of this OS.
fn locate(parent: &Path, name: &str) -> (PathBuf, PathBuf) {
    if MACOS {
        let base = parent.join(format!("{name}.app"));
        let home = base.join("Contents");
        (base, home)
    } else {
        let base = parent.join(name);
        (base.clone(), base)
    }
}

fn test_catalog() -> ProductCatalog {
    ProductCatalog::parse(
        br#"{
            "version": 1,
            "products": [
                {
                    "key": "idea",
                    "name": "IntelliJ IDEA",
                    "productCodes": ["IU", "IC"],
                    "distTarget": "//test:idea_dist",
                    "launchTarget": "//test:idea_dist_launch",
                    "pluginIndexTarget": "//test:idea_plugin_index",
                    "defaultRepository": "out/update-from-sources/plugins"
                },
                {
                    "key": "alt",
                    "name": "Alt IDE",
                    "productCodes": ["AL"],
                    "distTarget": "//test:alt_dist",
                    "launchTarget": "//test:alt_dist_launch",
                    "pluginIndexTarget": "//test:alt_plugin_index",
                    "defaultRepository": "out/update-from-sources/alt-plugins"
                }
            ]
        }"#,
    )
    .unwrap()
}

/// The `name` and the `productCode` of `product-info.json` of a home of the product key.
fn product_facts(product: &str) -> (&'static str, &'static str) {
    match product {
        "idea" => ("IntelliJ IDEA", "IU"),
        "alt" => ("Alt", "AL"),
        other => panic!("unexpected test product key: {other}"),
    }
}

/// Writes an IntelliJ IDEA home with the build number, and returns its base and home.
fn make_home(parent: &Path, name: &str, build: &str) -> (PathBuf, PathBuf) {
    make_product_home(parent, name, "idea", build)
}

/// Writes a home of the product with the build number, and returns its base and home.
fn make_product_home(parent: &Path, name: &str, product: &str, build: &str) -> (PathBuf, PathBuf) {
    let (base, home) = locate(parent, name);
    let (product_name, code) = product_facts(product);
    write_file(
        join_slash(&base, PRODUCT_INFO_IN_BASE),
        format!(r#"{{"name":"{product_name}","version":"2027.1","productCode":"{code}","buildNumber":"{build}"}}"#),
    );
    (base, home)
}

/// The home as a user types it: the `.app` on macOS, the home elsewhere.
fn typed(base: &Path, home: &Path) -> String {
    if MACOS {
        base.display().to_string()
    } else {
        home.display().to_string()
    }
}

/// A process with no arguments.
fn process(pid: u32, executable: &Path) -> ProcessInfo {
    ProcessInfo {
        pid,
        executable: executable.to_path_buf(),
        arguments: Vec::new(),
    }
}

/// The launcher of a home on this OS, in the directory that [`Watch::new`] reads.
fn launcher(base: &Path) -> PathBuf {
    if MACOS {
        base.join("Contents/MacOS/idea")
    } else {
        base.join("bin/idea")
    }
}

/// One run of the dialog, with an install step that stages a home of the product of the options with the build
/// `272.SNAPSHOT`.
#[derive(Debug)]
struct Run {
    code: u8,
    output: String,
    installs: Vec<InstallOptions>,
    /// The saved choice at the start of each install step.
    saved_at_install: Vec<SavedChoice>,
}

fn run_dialog(root: &Path, host: &FakeHost, answers: &[&str]) -> Result<Run> {
    run_with(dialog, root, host, answers)
}

/// The signature of [`dialog`] and [`repeat_last`].
type DialogFn = fn(
    &ProductCatalog,
    &mut dyn Console,
    &dyn Host,
    &Path,
    &Progress,
    &mut dyn FnMut(&InstallOptions, &Progress) -> Result<Staged>,
) -> Result<u8>;

/// One run of [`repeat_last`], which reads no answer.
fn run_last(root: &Path, host: &FakeHost) -> Result<Run> {
    run_with(repeat_last, root, host, &[])
}

fn run_with(run: DialogFn, root: &Path, host: &FakeHost, answers: &[&str]) -> Result<Run> {
    let catalog = test_catalog();
    let mut console = ScriptedConsole::new(answers);
    let mut installs = Vec::new();
    let mut saved_at_install = Vec::new();
    let code = run(
        &catalog,
        &mut console,
        host,
        root,
        &Progress::silent(),
        &mut |options: &InstallOptions, _: &Progress| {
            installs.push(options.clone());
            saved_at_install.push(read_saved(root));
            let base = staging_base(&options.home).unwrap();
            let staged = suffixed(&base, NEW_SUFFIX);
            let (name, code) = product_facts(options.product.as_deref().expect("the dialog names the product"));
            write_file(
                join_slash(&staged, PRODUCT_INFO_IN_BASE),
                format!(r#"{{"name":"{name}","productCode":"{code}","buildNumber":"272.SNAPSHOT"}}"#),
            );
            Ok(Staged {
                base,
                repository: None,
                skipped: Vec::new(),
                fingerprint: String::new(),
                plugins: None,
            })
        },
    );
    code.map(|code| Run {
        code,
        output: console.output,
        installs,
        saved_at_install,
    })
}

fn saved_file(root: &Path) -> PathBuf {
    root.join(SAVED_CHOICE_FILE)
}

fn write_saved(root: &Path, home: &Path, plugins: &str) {
    write_file(
        saved_file(root),
        format!(
            r#"{{"version":1,"home":{},"plugins":"{plugins}"}}"#,
            serde_json::to_string(home).unwrap()
        ),
    );
}

fn read_saved(root: &Path) -> SavedChoice {
    serde_json::from_str(&read_text(saved_file(root))).unwrap()
}

fn installed_build(base: &Path) -> String {
    read_text(join_slash(base, PRODUCT_INFO_IN_BASE))
}
