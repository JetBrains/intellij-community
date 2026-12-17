// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The dialog of `update-ide` without arguments in a terminal.
//!
//! The dialog lists the homes of the configured products, asks for the home and the plugins, and saves the
//! answers in `out/update-from-sources/update-ide.json` of the checkout. The home decides the product. It refuses to run
//! in a terminal of the IDE that it replaces. It builds and stages the home while the IDE runs, waits until no launcher
//! of the home runs, applies the staged home, and asks which IDE to start. With the choice of the installed plugins, or
//! all plugins, it then puts the new builds of the installed plugins into the user plugins directory of the home.
//!
//! The prompts go to stderr, as the progress lines do. A [`Console`] and a [`Host`] are the seams of the tests. In a
//! terminal the dialog draws one frame from its title to its end. Each question is a menu that the arrow keys move, and
//! a spinner shows the wait for the exit of the IDE. With `TERM=dumb`, each question is a numbered line.

use std::collections::BTreeMap;
use std::fs;
use std::io::{self, BufRead as _, IsTerminal as _, Write as _};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::Duration;

use anyhow::{Context as _, Result, bail};
use serde::{Deserialize, Serialize};

use crate::bazel::{BuildFailed, Workspace};
use crate::update::ide_paths::{self, Env};
use crate::update::interactive::menu::{Choice, Menu, MenuGroup, MenuKind, MenuOption, Tone, line_select};
use crate::update::repository::suffixed;
use crate::update::user_plugins;
use crate::update::{
    HomeSummary, InstallOptions, Product, ProductCatalog, ProductInfo, Progress, Staged, USAGE, check_home, is_plain, read_summary,
    resolve_product, stage, stage_install, staging_base,
};

/// The file of the saved choice, below the repository root.
pub(crate) const SAVED_CHOICE_FILE: &str = "out/update-from-sources/update-ide.json";
/// The version of the saved choice.
const SAVED_CHOICE_VERSION: u32 = 2;
/// The version of a saved choice without the homes per product. The dialog reads it, and writes the current version.
const SAVED_CHOICE_VERSION_WITHOUT_HOMES: u32 = 1;
/// The exit code of a dialog that stops before the replacement.
pub(crate) const STOPPED: u8 = 1;
/// The time between two checks of the running launchers.
const POLL_INTERVAL: Duration = Duration::from_millis(500);
/// The main class of the IDE, which a Java process started by `bin/idea.sh` names.
const IDE_MAIN_CLASS: &str = "com.intellij.idea.Main";

pub(crate) mod menu;
pub(crate) mod roots;
mod terminal;

/// The number of Bazel error lines that the dialog shows after a failed build.
const SHOWN_BUILD_ERRORS: usize = 5;

/// The input and the output of the dialog: stdin and stderr in the terminal.
pub(crate) trait Console {
    /// Returns one line without its line break, or `None` at the end of the input.
    fn read_line(&mut self) -> Result<Option<String>>;
    fn write(&mut self, text: &str);

    /// Asks a menu. The default is the numbered line form.
    fn select(&mut self, menu: &Menu) -> Result<Choice> {
        line_select(self, menu)
    }

    /// Writes one message. The default writes only the text.
    fn message(&mut self, tone: Tone, text: &str) {
        let _ = tone;
        self.write(&format!("{text}\n"));
    }

    /// Asks for one line of text, such as a path.
    fn ask_line(&mut self, prompt: &str) -> Result<Option<String>> {
        self.write(prompt);
        self.read_line()
    }

    /// Starts a wait with its text until [`Console::wait_end`]. The default writes the text as an info message.
    fn wait_begin(&mut self, text: &str) {
        self.message(Tone::Info, text);
    }

    /// Ends the wait of [`Console::wait_begin`]. The default does nothing.
    fn wait_end(&mut self) {}

    /// Ends the dialog with its result: the exit code, or the error. The default does nothing.
    fn end(&mut self, result: &Result<u8>) {
        let _ = result;
    }
}

/// One running process.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct ProcessInfo {
    pub(crate) pid: u32,
    /// The executable with each link resolved, as the OS gives it.
    pub(crate) executable: PathBuf,
    /// The command line. Only Linux gives it, because only there a Java process of the IDE has no launcher.
    pub(crate) arguments: Vec<String>,
}

/// The facts of the system that the dialog reads, and the start of the IDE.
pub(crate) trait Host {
    /// The directories that hold the IDE homes of the list.
    fn app_roots(&self) -> Vec<PathBuf>;
    /// The parent of a new home, or `None` when the home of the user is unknown.
    fn new_home_parent(&self) -> Option<PathBuf>;
    /// The home directory of the user, for a path that starts with `~/`.
    fn home_dir(&self) -> Option<PathBuf>;
    /// The parent processes of this process, the nearest first.
    fn ancestors(&self) -> Vec<ProcessInfo>;
    /// The running processes, or `None` when the system gives no list.
    fn processes(&self) -> Option<Vec<ProcessInfo>>;
    /// Starts the IDE of the staging base, detached from this process.
    fn launch(&self, base: &Path) -> Result<()>;
    /// The facts of the user that decide the directories of an IDE, or `None` when the home of the user is unknown.
    fn ide_env(&self) -> Option<Env>;
    fn sleep(&self, duration: Duration);
}

/// The plugin choice of the dialog. The distribution always bundles its plugins.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub(crate) enum Plugins {
    /// The plugins of the index that the user plugins directory of the home holds. They replace the installed builds.
    Installed,
    /// Every plugin of the index into the repository. The installed ones also replace the installed builds.
    All,
    /// Only the plugins that the distribution bundles.
    None,
}

impl Plugins {
    /// The choices in the order of the menu.
    const ALL: [Self; 3] = [Self::Installed, Self::All, Self::None];

    const fn label(self) -> &'static str {
        match self {
            Self::Installed => "installed plugins of this home",
            Self::All => "all plugins of the plugin index",
            Self::None => "only the bundled plugins",
        }
    }
}

/// The content of [`SAVED_CHOICE_FILE`].
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct SavedChoice {
    pub(crate) version: u32,
    /// The home of the last update, in the form of `--home`: `<X>.app/Contents` on macOS. It is the default of the list.
    pub(crate) home: PathBuf,
    pub(crate) plugins: Plugins,
    /// The last home of each product, keyed by product key. The list shows a home outside the app roots, and the start
    /// question offers the home of another product. A file of version 1 has none.
    #[serde(default)]
    pub(crate) homes: BTreeMap<String, PathBuf>,
}

/// Runs the dialog in the terminal, or refuses when stdin or stderr is not a terminal. With `last`, the dialog asks no
/// question and repeats the saved choice, as [`repeat_last`] does.
pub(crate) fn run_in_terminal(catalog: &ProductCatalog, last: bool) -> Result<u8> {
    check_terminal(io::stdin().is_terminal() && io::stderr().is_terminal())?;
    let workspace = Workspace::open()?;
    let (mut console, progress) = terminal_console()?;
    let mut install = |options: &InstallOptions, progress: &Progress| stage_install(&workspace, catalog, options, progress);
    let result = if last {
        repeat_last(catalog, console.as_mut(), &SystemHost, &workspace.root, &progress, &mut install)
    } else {
        dialog(catalog, console.as_mut(), &SystemHost, &workspace.root, &progress, &mut install)
    };
    console.end(&result);
    result
}

/// The console and the progress of the dialog: the frame of menus, messages and a spinner, or the numbered lines with
/// `TERM=dumb`.
fn terminal_console() -> Result<(Box<dyn Console>, Progress)> {
    if std::env::var_os("TERM").is_some_and(|term| term == "dumb") {
        return Ok((Box::new(LineConsole), Progress::open(None)?));
    }
    let home = SystemHost.home_dir().map(|home| home.display().to_string());
    Ok((Box::new(terminal::TerminalConsole::new(home)), Progress::styled()))
}

/// Refuses the dialog without a terminal. Git Bash with mintty gives a pipe as stdin, so it also gets this refusal.
pub(crate) fn check_terminal(terminal: bool) -> Result<()> {
    if !terminal {
        bail!("--home is required; run in a terminal for the dialog\n{USAGE}");
    }
    Ok(())
}

/// Runs the dialog and returns the exit code: 0 after the replacement, [`STOPPED`] for a stop before it.
/// `install` builds and stages the home, as [`stage_install`] does.
pub(crate) fn dialog(
    catalog: &ProductCatalog,
    console: &mut dyn Console,
    host: &dyn Host,
    root: &Path,
    progress: &Progress,
    install: &mut dyn FnMut(&InstallOptions, &Progress) -> Result<Staged>,
) -> Result<u8> {
    let saved_file = root.join(SAVED_CHOICE_FILE);
    let saved = read_saved_choice(&saved_file, progress);
    let (home, product) = match choose_home(catalog, console, host, saved.as_ref())? {
        Answer::Value(choice) => choice,
        Answer::EndOfInput => return Ok(stop(console, "\nThe input ended.")),
        Answer::Declined => return Ok(stop(console, "The update stops.")),
    };
    let plugins_dir = host
        .ide_env()
        .filter(|_| fs::symlink_metadata(&home).is_ok())
        .and_then(|env| ide_paths::resolve(&home, &home, &env).ok())
        .map(|paths| paths.plugins);
    let default = saved.as_ref().map_or(Plugins::Installed, |saved| saved.plugins);
    let plugins = match choose_plugins(console, default, plugins_dir.as_deref())? {
        Answer::Value(plugins) => plugins,
        Answer::EndOfInput => return Ok(stop(console, "\nThe input ended.")),
        Answer::Declined => return Ok(stop(console, "The update stops.")),
    };
    write_saved_choice(&saved_file, saved.as_ref(), &home, &product.key, plugins)?;
    update_home(
        catalog,
        console,
        host,
        saved.as_ref(),
        (home, product, plugins),
        progress,
        install,
        Start::Ask,
    )
}

/// Repeats the saved choice without a question: the saved home and plugins, and then the start of the updated IDE.
/// Refuses when the checkout has no saved choice, or the saved home does not pass the checks of the flag form.
pub(crate) fn repeat_last(
    catalog: &ProductCatalog,
    console: &mut dyn Console,
    host: &dyn Host,
    root: &Path,
    progress: &Progress,
    install: &mut dyn FnMut(&InstallOptions, &Progress) -> Result<Staged>,
) -> Result<u8> {
    let saved_file = root.join(SAVED_CHOICE_FILE);
    let Some(saved) = read_saved_choice(&saved_file, progress) else {
        bail!(
            "{} holds no saved choice. Run update-ide without arguments once",
            saved_file.display()
        );
    };
    let base = check_home(&saved.home)?;
    let product = if fs::symlink_metadata(&base).is_ok() {
        resolve_product(catalog, &base, None)?
    } else {
        saved
            .homes
            .iter()
            .find(|(_, home)| **home == saved.home)
            .and_then(|(key, _)| catalog.by_key(key))
            .with_context(|| {
                format!(
                    "{} does not exist. Run update-ide without arguments to choose a home",
                    base.display()
                )
            })?
    };
    console.message(
        Tone::Info,
        &format!("Update {} with {}.", display_name(&base), saved.plugins.label()),
    );
    let choice = (saved.home.clone(), product, saved.plugins);
    update_home(catalog, console, host, Some(&saved), choice, progress, install, Start::Updated)
}

/// What to start after the replacement.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Start {
    /// Ask which IDE to start.
    Ask,
    /// Start the updated IDE.
    Updated,
}

/// Builds and stages the home of the choice, waits until its IDE stops, replaces the home and starts an IDE.
/// Returns the exit code of [`dialog`].
fn update_home(
    catalog: &ProductCatalog,
    console: &mut dyn Console,
    host: &dyn Host,
    saved: Option<&SavedChoice>,
    (home, product, plugins): (PathBuf, &Product, Plugins),
    progress: &Progress,
    install: &mut dyn FnMut(&InstallOptions, &Progress) -> Result<Staged>,
    start: Start,
) -> Result<u8> {
    let base = staging_base(&home)?;
    let name = display_name(&base);
    let watch = Watch::new(&base);
    if host
        .ancestors()
        .iter()
        .any(|process| watch.is_ide(process) || watch.is_below(&process.executable))
    {
        console.message(
            Tone::Error,
            &format!("This terminal belongs to {name}, which the update replaces. When you quit that IDE, the dialog stops too."),
        );
        console.message(
            Tone::Detail,
            "Run the dialog in another terminal, or use the DevKit action \"Update IDE from Sources\".",
        );
        return Ok(STOPPED);
    }
    if let Some(processes) = host.processes()
        && !watch.blocking(&processes).is_empty()
    {
        console.message(
            Tone::Info,
            &format!("{name} runs. The build goes on, and you quit the IDE when the new home is staged."),
        );
    }

    let options = InstallOptions {
        home,
        product: Some(product.key.clone()),
        all_plugins: plugins == Plugins::All,
        installed_plugins: plugins != Plugins::None,
        ..InstallOptions::default()
    };
    let staged = match install(&options, progress) {
        Ok(staged) => staged,
        Err(error) => {
            let Some(failed) = error.downcast_ref::<BuildFailed>() else {
                return Err(error);
            };
            report_build_failure(console, failed);
            return Ok(STOPPED);
        }
    };

    if !wait_for_exit(console, host, &watch, &name) {
        console.message(Tone::Info, "Quit the IDE if it runs, then press Enter.");
        if console.read_line()?.is_none() {
            console.message(
                Tone::Warning,
                &format!(
                    "The staged home {} stays. The next run removes it.",
                    suffixed(&staged.base, stage::NEW_SUFFIX).display()
                ),
            );
            return Ok(STOPPED);
        }
    }
    stage::apply(&staged.base, progress)?;
    if let Some(plugins) = &staged.plugins {
        user_plugins::replace_plugins(plugins, progress);
    }

    let start = match start {
        Start::Ask => choose_start(console, (product, &staged.base), &other_homes(catalog, host, saved, product))?,
        Start::Updated => Some(staged.base.clone()),
    };
    if let Some(start) = start
        && let Err(error) = host.launch(&start)
    {
        console.message(
            Tone::Warning,
            &format!("The home is replaced, but {} did not start: {error:#}", display_name(&start)),
        );
    }
    Ok(0)
}

/// Writes the reason of a stop before the build and returns [`STOPPED`].
fn stop(console: &mut dyn Console, reason: &str) -> u8 {
    console.message(Tone::Detail, &format!("{reason} The dialog changed nothing."));
    STOPPED
}

/// Writes the summary of a failed build: the exit code and the first error lines of Bazel. The full output of Bazel is
/// above it in the terminal.
fn report_build_failure(console: &mut dyn Console, failed: &BuildFailed) {
    console.message(Tone::Error, &format!("The build failed (bazel exit {}).", failed.exit_code));
    for error in failed.errors.iter().take(SHOWN_BUILD_ERRORS) {
        console.message(Tone::Detail, error);
    }
    if failed.errors.len() > SHOWN_BUILD_ERRORS {
        console.message(
            Tone::Detail,
            &format!("… and {} more error lines.", failed.errors.len() - SHOWN_BUILD_ERRORS),
        );
    }
    console.message(Tone::Detail, "The full Bazel output is above. The IDE home did not change.");
}

/// The name of the IDE in a prompt: the name of the staging base, such as `Idea.app`.
fn display_name(base: &Path) -> String {
    base.file_name()
        .map_or_else(|| base.display().to_string(), |name| name.to_string_lossy().into_owned())
}

/// Reads the saved choice. A file that the dialog cannot read, or with an unknown version, counts as absent. A file of
/// version 1 has no homes per product.
pub(crate) fn read_saved_choice(file: &Path, progress: &Progress) -> Option<SavedChoice> {
    let bytes = match fs::read(file) {
        Ok(bytes) => bytes,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return None,
        Err(error) => {
            progress.line(&format!(
                "cannot read the saved choice {}: {error}. The dialog starts without it",
                file.display()
            ));
            return None;
        }
    };
    match serde_json::from_slice::<SavedChoice>(&bytes) {
        Ok(saved) if saved.version == SAVED_CHOICE_VERSION || saved.version == SAVED_CHOICE_VERSION_WITHOUT_HOMES => Some(saved),
        Ok(saved) => {
            progress.line(&format!(
                "the saved choice {} has the version {}, not {SAVED_CHOICE_VERSION}. The dialog starts without it",
                file.display(),
                saved.version
            ));
            None
        }
        Err(error) => {
            progress.line(&format!(
                "cannot read the saved choice {}: {error}. The dialog starts without it",
                file.display()
            ));
            None
        }
    }
}

/// Writes the choice: the home, its product key and the plugins, and keeps the saved homes of other products.
fn write_saved_choice(file: &Path, previous: Option<&SavedChoice>, home: &Path, product_key: &str, plugins: Plugins) -> Result<()> {
    let mut homes = previous.map_or_default(|saved| saved.homes.clone());
    homes.insert(product_key.to_owned(), home.to_path_buf());
    let saved = SavedChoice {
        version: SAVED_CHOICE_VERSION,
        home: home.to_path_buf(),
        plugins,
        homes,
    };
    if let Some(parent) = file.parent() {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    let mut json = serde_json::to_vec_pretty(&saved)?;
    json.push(b'\n');
    fs::write(file, json).with_context(|| format!("cannot write {}", file.display()))
}

/// The answer to a question of the dialog.
#[derive(Debug, Clone, PartialEq, Eq)]
enum Answer<T> {
    Value(T),
    /// The input ended.
    EndOfInput,
    /// The user declined to go on.
    Declined,
}

/// One row of the list of homes.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum Row<'a> {
    /// An existing home of a product.
    Existing {
        product: &'a Product,
        base: PathBuf,
        /// The home in the form of `--home`.
        home: PathBuf,
        summary: HomeSummary,
    },
    /// The default place of a new home, for a product that has no home in the list.
    New {
        product: &'a Product,
        base: PathBuf,
        home: PathBuf,
    },
}

impl<'a> Row<'a> {
    const fn product(&self) -> &'a Product {
        match self {
            Self::Existing { product, .. } | Self::New { product, .. } => product,
        }
    }

    fn home(&self) -> &Path {
        match self {
            Self::Existing { home, .. } | Self::New { home, .. } => home,
        }
    }
}

/// The home of a staging base, in the form of `--home`: `Contents` of the `.app` on macOS, the base elsewhere.
fn home_of_base(base: &Path) -> PathBuf {
    if cfg!(target_os = "macos") {
        base.join("Contents")
    } else {
        base.to_path_buf()
    }
}

/// Returns the rows of the list, grouped by product in the order of `catalog`. The homes come from the bundles of the
/// app roots, then from the saved choice, without the bundles of other IDEs. A product without a home gets the row of a
/// new home in the parent of a new home when that directory exists.
pub(crate) fn home_rows<'a>(catalog: &'a ProductCatalog, host: &dyn Host, saved: Option<&SavedChoice>) -> Vec<Row<'a>> {
    let mut existing: Vec<(&'a Product, PathBuf, HomeSummary)> = Vec::new();
    let mut add = |base: PathBuf, summary: HomeSummary| {
        if let Some(product) = catalog.of_code(&summary.product_code)
            && !existing.iter().any(|(_, known, _)| *known == base)
        {
            existing.push((product, base, summary));
        }
    };
    for bundle in list_bundles(&host.app_roots()) {
        add(bundle.path, bundle.summary);
    }
    let saved_homes = saved
        .into_iter()
        .flat_map(|saved| std::iter::once(&saved.home).chain(saved.homes.values()));
    for home in saved_homes {
        if let Ok(base) = staging_base(home)
            && let Some(summary) = read_summary(&base)
        {
            add(base, summary);
        }
    }

    let new_parent = host.new_home_parent().filter(|parent| parent.is_dir());
    let mut rows = Vec::new();
    for product in catalog.all() {
        let before = rows.len();
        for (owner, base, summary) in &existing {
            if owner.key == product.key {
                rows.push(Row::Existing {
                    product,
                    base: base.clone(),
                    home: home_of_base(base),
                    summary: summary.clone(),
                });
            }
        }
        if rows.len() == before
            && let Some(parent) = &new_parent
        {
            let base = if cfg!(target_os = "macos") {
                parent.join(format!("{}.app", product.name))
            } else {
                parent.join(&product.name)
            };
            if fs::symlink_metadata(&base).is_err() {
                rows.push(Row::New {
                    product,
                    home: home_of_base(&base),
                    base,
                });
            }
        }
    }
    rows
}

/// What the user picked in the list.
enum Pick<'a> {
    Row(Row<'a>),
    AnotherPath,
}

/// Asks for the home and its product until the answer passes the checks of the flag form. The list of homes comes each
/// time, with the saved home as the default; without rows the dialog asks for a path.
fn choose_home<'a>(
    catalog: &'a ProductCatalog,
    console: &mut dyn Console,
    host: &dyn Host,
    saved: Option<&SavedChoice>,
) -> Result<Answer<(PathBuf, &'a Product)>> {
    loop {
        let rows = home_rows(catalog, host, saved);
        let pick = if rows.is_empty() {
            Pick::AnotherPath
        } else {
            match ask_row(console, rows, saved)? {
                Answer::Value(pick) => pick,
                Answer::EndOfInput => return Ok(Answer::EndOfInput),
                Answer::Declined => return Ok(Answer::Declined),
            }
        };
        let answer = match pick {
            Pick::Row(Row::New { product, home, .. }) => confirm_home(catalog, console, &home, Some(product))?,
            Pick::Row(row) => confirm_home(catalog, console, row.home(), None)?,
            Pick::AnotherPath => {
                let Some(home) = ask_path(console, host)? else {
                    return Ok(Answer::EndOfInput);
                };
                confirm_home(catalog, console, &home, None)?
            }
        };
        if let Some(answer) = answer {
            return Ok(answer);
        }
    }
}

/// Shows the rows and "Another path" as a menu. The default is the row of the saved home, else the first.
fn ask_row<'a>(console: &mut dyn Console, rows: Vec<Row<'a>>, saved: Option<&SavedChoice>) -> Result<Answer<Pick<'a>>> {
    let saved_index = saved.and_then(|saved| rows.iter().position(|row| row.home() == saved.home));
    let default = saved_index.unwrap_or(0);
    let mut groups: Vec<MenuGroup> = Vec::new();
    let mut group_product: Option<&str> = None;
    for (index, row) in rows.iter().enumerate() {
        if group_product != Some(row.product().key.as_str()) {
            group_product = Some(row.product().key.as_str());
            groups.push(MenuGroup {
                header: Some(row.product().name.clone()),
                options: Vec::new(),
            });
        }
        let option = match row {
            Row::Existing { base, summary, .. } => MenuOption::new(format!(
                "{} {} ({})",
                or_unknown(&summary.name),
                or_unknown(&summary.version),
                or_unknown(&summary.build_number)
            ))
            .with_detail(base.display().to_string()),
            Row::New { product, base, .. } => MenuOption::new(format!("New {}", product.name)).with_detail(base.display().to_string()),
        };
        let option = if saved_index == Some(index) {
            option.with_tag("last used")
        } else {
            option
        };
        groups.last_mut().expect("a group of the row").options.push(option);
    }
    groups.push(MenuGroup {
        header: None,
        options: vec![MenuOption::new("Another path")],
    });
    let menu = Menu {
        title: "Update which IDE?".to_owned(),
        kind: MenuKind::List { prompt: "Select a home" },
        groups,
        default,
    };
    Ok(match console.select(&menu)? {
        Choice::Picked(index) if index < rows.len() => Answer::Value(Pick::Row(rows.into_iter().nth(index).expect("a row of the index"))),
        Choice::Picked(_) => Answer::Value(Pick::AnotherPath),
        Choice::Declined => Answer::Declined,
        Choice::EndOfInput => Answer::EndOfInput,
    })
}

/// Checks a home and returns it with its product. An existing home decides the product, and the dialog asks to confirm
/// a release home. An absent home takes `new_product`, the product of a row of a new home; for an entered path the
/// dialog asks to confirm the new home and for its product. Returns `None` to ask for the home again.
fn confirm_home<'a>(
    catalog: &'a ProductCatalog,
    console: &mut dyn Console,
    home: &Path,
    new_product: Option<&'a Product>,
) -> Result<Option<Answer<(PathBuf, &'a Product)>>> {
    let base = match check_home(home) {
        Ok(base) => base,
        Err(error) => {
            console.message(Tone::Error, &format!("{error:#}"));
            return Ok(None);
        }
    };
    if fs::symlink_metadata(&base).is_err() {
        let product = if let Some(product) = new_product {
            product
        } else {
            let question = format!("{} does not exist. Install a new IDE there?", base.display());
            match ask_yes_no(console, &question)? {
                Answer::Value(true) => {}
                Answer::Value(false) => return Ok(None),
                Answer::EndOfInput => return Ok(Some(Answer::EndOfInput)),
                Answer::Declined => return Ok(Some(Answer::Declined)),
            }
            match choose_product(catalog, console)? {
                Answer::Value(product) => product,
                Answer::EndOfInput => return Ok(Some(Answer::EndOfInput)),
                Answer::Declined => return Ok(Some(Answer::Declined)),
            }
        };
        return Ok(Some(Answer::Value((home.to_path_buf(), product))));
    }
    let product = match resolve_product(catalog, &base, None) {
        Ok(product) => product,
        Err(error) => {
            console.message(Tone::Error, &format!("{error:#}"));
            return Ok(None);
        }
    };
    if let Some(summary) = read_summary(&base)
        && !summary.build_number.ends_with(".SNAPSHOT")
    {
        console.message(
            Tone::Warning,
            &format!(
                "{} holds the release build {}. The update makes it a build from sources, and Toolbox and patch updates do not \
                 apply to it after that.",
                base.display(),
                or_unknown(&summary.build_number)
            ),
        );
        return Ok(Some(match ask_yes_no(console, "Continue?")? {
            Answer::Value(true) => Answer::Value((home.to_path_buf(), product)),
            Answer::Value(false) | Answer::Declined => Answer::Declined,
            Answer::EndOfInput => Answer::EndOfInput,
        }));
    }
    Ok(Some(Answer::Value((home.to_path_buf(), product))))
}

/// Asks for the product of a new home. The default is the first configured product.
fn choose_product<'a>(catalog: &'a ProductCatalog, console: &mut dyn Console) -> Result<Answer<&'a Product>> {
    let products = catalog.all();
    if let [only] = products {
        return Ok(Answer::Value(only));
    }
    let options = products.iter().map(|product| MenuOption::new(&product.name)).collect();
    let menu = Menu::flat("Product", MenuKind::Inline, options, 0);
    Ok(answer(console.select(&menu)?).map(|index| &products[index]))
}

/// Returns the base of a home for each configured product that the dialog did not update: its saved home, else its
/// first bundle of the app roots.
fn other_homes<'a>(
    catalog: &'a ProductCatalog,
    host: &dyn Host,
    saved: Option<&SavedChoice>,
    updated: &Product,
) -> Vec<(&'a Product, PathBuf)> {
    let bundles = list_bundles(&host.app_roots());
    let mut others = Vec::new();
    for other in catalog.all().iter().filter(|product| product.key != updated.key) {
        let saved_base = saved
            .and_then(|saved| saved.homes.get(&other.key))
            .and_then(|home| staging_base(home).ok());
        if let Some(base) = saved_base
            .into_iter()
            .chain(bundles.iter().map(|bundle| bundle.path.clone()))
            .find(|base| {
                read_summary(base).is_some_and(|summary| catalog.of_code(&summary.product_code).is_some_and(|found| found.key == other.key))
            })
        {
            others.push((other, base));
        }
    }
    others
}

/// Asks which IDE to start after the replacement: the updated one (the default), the home of another product when it
/// has one, or nothing. Returns the base to start, and `None` for nothing, for Esc or at the end of the input.
fn choose_start(console: &mut dyn Console, updated: (&Product, &Path), others: &[(&Product, PathBuf)]) -> Result<Option<PathBuf>> {
    let mut choices: Vec<(&str, Option<PathBuf>)> = vec![(updated.0.name.as_str(), Some(updated.1.to_path_buf()))];
    for (product, base) in others {
        choices.push((product.name.as_str(), Some(base.clone())));
    }
    choices.push(("nothing", None));
    let options = choices.iter().map(|(label, _)| MenuOption::new(*label)).collect();
    let menu = Menu::flat("Start", MenuKind::Inline, options, 0);
    Ok(match console.select(&menu)? {
        Choice::Picked(index) => choices.swap_remove(index).1,
        Choice::Declined | Choice::EndOfInput => None,
    })
}

/// The answer of a menu, with the index of the picked option as the value.
const fn answer(choice: Choice) -> Answer<usize> {
    match choice {
        Choice::Picked(index) => Answer::Value(index),
        Choice::Declined => Answer::Declined,
        Choice::EndOfInput => Answer::EndOfInput,
    }
}

impl<T> Answer<T> {
    fn map<U>(self, function: impl FnOnce(T) -> U) -> Answer<U> {
        match self {
            Self::Value(value) => Answer::Value(function(value)),
            Self::EndOfInput => Answer::EndOfInput,
            Self::Declined => Answer::Declined,
        }
    }
}

const fn or_unknown(text: &str) -> &str {
    if text.is_empty() { "unknown" } else { text }
}

/// One IDE home of the app roots, by its staging base.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Bundle {
    pub(crate) path: PathBuf,
    pub(crate) summary: HomeSummary,
}

/// Returns each staging base directly in the roots with a readable `product-info.json`, in the order of the roots, and
/// then of the names. On macOS a base is a `*.app`. A staged or a previous home of the updater is not a base of the list.
pub(crate) fn list_bundles(roots: &[PathBuf]) -> Vec<Bundle> {
    let mut bundles = Vec::new();
    for root in roots {
        let Ok(entries) = fs::read_dir(root) else { continue };
        let mut paths: Vec<PathBuf> = entries
            .filter_map(|entry| entry.ok().map(|entry| entry.path()))
            .filter(|path| is_listed_base(path) && path.is_dir())
            .collect();
        paths.sort();
        for path in paths {
            if let Some(summary) = read_summary(&path) {
                bundles.push(Bundle { path, summary });
            }
        }
    }
    bundles
}

/// Whether the name of a directory can be a staging base of the list.
fn is_listed_base(path: &Path) -> bool {
    let Some(name) = path.file_name().and_then(|name| name.to_str()) else {
        return false;
    };
    if name.contains(stage::NEW_SUFFIX) || name.contains(stage::OLD_SUFFIX) {
        return false;
    }
    !cfg!(target_os = "macos") || path.extension().is_some_and(|extension| extension == "app")
}

/// Asks for the path of a home until it is absolute and plain. Returns `None` at the end of the input.
fn ask_path(console: &mut dyn Console, host: &dyn Host) -> Result<Option<PathBuf>> {
    let prompt = if cfg!(target_os = "macos") {
        "Path of the .app or of its Contents directory: "
    } else {
        "Path of the IDE home: "
    };
    loop {
        let Some(line) = console.ask_line(prompt)? else {
            return Ok(None);
        };
        match home_of_input(line.trim(), host.home_dir().as_deref(), cfg!(target_os = "macos")) {
            Ok(home) => return Ok(Some(home)),
            Err(message) => console.message(Tone::Error, &message),
        }
    }
}

/// Returns the home of an entered path: an absolute path or `~/...`, with the `.` and `..` rule of `--home`. On macOS
/// the path is a `.app` or its `Contents` directory, and the home is the `Contents` directory.
pub(crate) fn home_of_input(input: &str, home_dir: Option<&Path>, macos: bool) -> Result<PathBuf, String> {
    let input = unquoted(input);
    let input = input.as_str();
    let path = match (input.strip_prefix("~/"), home_dir) {
        (Some(rest), Some(home_dir)) => home_dir.join(rest),
        (Some(_), None) => return Err("The home directory of the user is unknown. Enter an absolute path.".to_owned()),
        (None, _) => PathBuf::from(input),
    };
    if input.is_empty() || !path.is_absolute() {
        return Err("Enter an absolute path, or a path that starts with ~/.".to_owned());
    }
    if !is_plain(&path) {
        return Err("The path must not hold . or .. and must end with a name.".to_owned());
    }
    if !macos {
        return Ok(path);
    }
    let is_app = |path: &Path| path.extension().is_some_and(|extension| extension == "app");
    if is_app(&path) {
        return Ok(path.join("Contents"));
    }
    if path.file_name().is_some_and(|name| name == "Contents") && path.parent().is_some_and(is_app) {
        return Ok(path);
    }
    Err("On macOS, enter a .app or its Contents directory.".to_owned())
}

/// Returns a path as the terminal pastes a dropped file: without one pair of surrounding quotes, and with `\ ` as a
/// space.
fn unquoted(input: &str) -> String {
    for quote in ['\'', '"'] {
        if let Some(inner) = input.strip_prefix(quote).and_then(|rest| rest.strip_suffix(quote)) {
            return inner.to_owned();
        }
    }
    if cfg!(windows) {
        input.to_owned()
    } else {
        input.replace("\\ ", " ")
    }
}

/// Asks for the plugins, with the saved choice as the default. `plugins_dir` is the user plugins directory of the
/// existing home, the detail of the first choice.
fn choose_plugins(console: &mut dyn Console, default: Plugins, plugins_dir: Option<&Path>) -> Result<Answer<Plugins>> {
    let options = Plugins::ALL
        .iter()
        .map(|choice| match (choice, plugins_dir) {
            (Plugins::Installed, Some(directory)) => MenuOption::new(choice.label()).with_detail(directory.display().to_string()),
            _ => MenuOption::new(choice.label()),
        })
        .collect();
    let default_index = Plugins::ALL.iter().position(|choice| *choice == default).unwrap_or(0);
    let menu = Menu::flat("Plugins", MenuKind::Inline, options, default_index);
    Ok(answer(console.select(&menu)?).map(|index| Plugins::ALL[index]))
}

/// Asks a yes or no question. The default is no.
fn ask_yes_no(console: &mut dyn Console, question: &str) -> Result<Answer<bool>> {
    Ok(answer(console.select(&Menu::yes_no(question, false))?).map(|index| index == 0))
}

/// Polls the processes until no launcher of the home runs on two checks in a row, with a pause between them. It starts
/// one wait of the console for the running launchers, and ends it before it returns. Then it writes the other processes
/// of the home that still run. Returns `false` when the system gives no process list.
fn wait_for_exit(console: &mut dyn Console, host: &dyn Host, watch: &Watch, name: &str) -> bool {
    let mut announced = false;
    let mut once_empty = false;
    loop {
        let Some(processes) = host.processes() else {
            if announced {
                console.wait_end();
            }
            return false;
        };
        let blocking = watch.blocking(&processes);
        if blocking.is_empty() {
            if once_empty {
                if announced {
                    console.wait_end();
                }
                write_others(console, &watch.others(&processes));
                return true;
            }
            once_empty = true;
            host.sleep(POLL_INTERVAL);
            continue;
        }
        once_empty = false;
        if !announced {
            let pids: Vec<String> = blocking.iter().map(|process| process.pid.to_string()).collect();
            console.wait_begin(&format!(
                "Quit {name} to replace it. Waiting for the process(es) {}...",
                pids.join(", ")
            ));
            announced = true;
        }
        host.sleep(POLL_INTERVAL);
    }
}

fn write_others(console: &mut dyn Console, others: &[&ProcessInfo]) {
    if others.is_empty() {
        return;
    }
    console.message(
        Tone::Warning,
        "These processes run from files of the home. They do not stop the replacement, and they lose these files when \
         the old home goes away:",
    );
    for process in others {
        console.message(Tone::Detail, &format!("  {} {}", process.pid, process.executable.display()));
    }
}

/// The paths that identify the processes of a home, each as a [`path_key`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Watch {
    /// The staging base as given, and its real path when it differs.
    bases: Vec<PathBuf>,
    /// The directories of the launchers of the existing home, with each link resolved.
    launchers: Vec<PathBuf>,
}

/// Returns the path that a comparison of [`Watch`] uses. Windows compares names without case, and the executable of a
/// process can have another case than the home that the user typed.
fn path_key(path: &Path) -> PathBuf {
    if cfg!(windows) {
        PathBuf::from(path.to_string_lossy().to_lowercase())
    } else {
        path.to_path_buf()
    }
}

impl Watch {
    /// Reads the launchers of the existing home at `base`. The running IDE belongs to that home, not to the export.
    pub(crate) fn new(base: &Path) -> Self {
        let launchers = if cfg!(target_os = "macos") {
            vec![base.join("Contents/MacOS")]
        } else {
            launcher_directories(base, &base.join("product-info.json"))
        };
        Self::with_launchers(base, &launchers)
    }

    pub(crate) fn with_launchers(base: &Path, launchers: &[PathBuf]) -> Self {
        let mut bases = vec![path_key(base)];
        if let Ok(real) = fscopy::real_path(base)
            && real != base
        {
            bases.push(path_key(&real));
        }
        let launchers = launchers
            .iter()
            .map(|directory| path_key(&fscopy::real_path(directory).unwrap_or_else(|_| directory.clone())))
            .collect();
        Self { bases, launchers }
    }

    pub(crate) fn is_below(&self, path: &Path) -> bool {
        let path = path_key(path);
        self.bases.iter().any(|base| path.starts_with(base))
    }

    /// Returns whether the process is an IDE of the home: its executable is a launcher of the home, or it is a Java
    /// process with the main class of the IDE that runs from the home.
    pub(crate) fn is_ide(&self, process: &ProcessInfo) -> bool {
        if process
            .executable
            .parent()
            .is_some_and(|directory| self.launchers.contains(&path_key(directory)))
        {
            return true;
        }
        process.arguments.iter().any(|argument| argument == IDE_MAIN_CLASS)
            && (self.is_below(&process.executable)
                || process
                    .arguments
                    .iter()
                    .any(|argument| std::env::split_paths(argument).any(|entry| self.is_below(&entry))))
    }

    /// The IDE processes of the home, which the replacement waits for.
    pub(crate) fn blocking<'a>(&self, processes: &'a [ProcessInfo]) -> Vec<&'a ProcessInfo> {
        processes.iter().filter(|process| self.is_ide(process)).collect()
    }

    /// The other processes whose executable is below the home, such as a Gradle daemon on the bundled JBR.
    pub(crate) fn others<'a>(&self, processes: &'a [ProcessInfo]) -> Vec<&'a ProcessInfo> {
        processes
            .iter()
            .filter(|process| !self.is_ide(process) && self.is_below(&process.executable))
            .collect()
    }
}

/// Returns the directories of the `launcherPath` entries of `product_info`, each relative to the directory of the file.
/// A file without a `launcherPath`, or a file that the dialog cannot read, gives `<home>/bin`.
pub(crate) fn launcher_directories(home: &Path, product_info: &Path) -> Vec<PathBuf> {
    let mut directories: Vec<PathBuf> = Vec::new();
    for launcher in launchers(product_info) {
        if let Some(directory) = launcher.parent()
            && !directories.iter().any(|known| known == directory)
        {
            directories.push(directory.to_path_buf());
        }
    }
    if directories.is_empty() {
        directories.push(home.join("bin"));
    }
    directories
}

/// Returns the launchers of `product_info` in the order of its launch entries, each with its links resolved when it
/// exists.
fn launchers(product_info: &Path) -> Vec<PathBuf> {
    let Some(info) = fs::read(product_info)
        .ok()
        .and_then(|bytes| serde_json::from_slice::<ProductInfo>(&bytes).ok())
    else {
        return Vec::new();
    };
    let directory = product_info.parent().unwrap_or(Path::new(""));
    info.launch
        .iter()
        .filter_map(|launch| launch.launcher_path.as_deref())
        .map(|path| {
            let joined = directory.join(path);
            fscopy::real_path(&joined).unwrap_or(joined)
        })
        .collect()
}

/// The numbered line form in the terminal: stdin for the answers, stderr for the prompts.
struct LineConsole;

impl Console for LineConsole {
    fn read_line(&mut self) -> Result<Option<String>> {
        let mut line = String::new();
        if io::stdin().lock().read_line(&mut line).context("cannot read the answer")? == 0 {
            return Ok(None);
        }
        let trimmed = line.trim_end_matches(['\r', '\n']).len();
        line.truncate(trimmed);
        Ok(Some(line))
    }

    fn write(&mut self, text: &str) {
        let mut stderr = io::stderr().lock();
        let _ = stderr.write_all(text.as_bytes());
        let _ = stderr.flush();
    }
}

/// The real system.
struct SystemHost;

impl Host for SystemHost {
    fn app_roots(&self) -> Vec<PathBuf> {
        let Some(env) = Env::system() else {
            return Vec::new();
        };
        let mut roots = roots::app_roots(&env);
        roots.extend(roots::toolbox_channel_roots(&roots::toolbox_apps(&env), env.os));
        roots
    }

    fn new_home_parent(&self) -> Option<PathBuf> {
        Env::system().map(|env| roots::new_home_parent(&env))
    }

    fn home_dir(&self) -> Option<PathBuf> {
        let name = if cfg!(windows) { "USERPROFILE" } else { "HOME" };
        std::env::var_os(name).filter(|value| !value.is_empty()).map(PathBuf::from)
    }

    fn ancestors(&self) -> Vec<ProcessInfo> {
        os::ancestors()
    }

    fn processes(&self) -> Option<Vec<ProcessInfo>> {
        os::processes()
    }

    fn launch(&self, base: &Path) -> Result<()> {
        if cfg!(target_os = "macos") {
            let status = Command::new("open")
                .arg(base)
                .stdin(Stdio::null())
                .status()
                .with_context(|| format!("cannot run open {}", base.display()))?;
            if !status.success() {
                bail!("open {} failed with {status}", base.display());
            }
            return Ok(());
        }
        let product_info = base.join("product-info.json");
        let Some(launcher) = launchers(&product_info).into_iter().next() else {
            bail!("{} names no launcherPath", product_info.display());
        };
        let mut command = Command::new(&launcher);
        command.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
        if let Some(home) = self.home_dir() {
            command.current_dir(home);
        }
        detach(&mut command);
        command.spawn().with_context(|| format!("cannot start {}", launcher.display()))?;
        Ok(())
    }

    fn sleep(&self, duration: Duration) {
        std::thread::sleep(duration);
    }

    fn ide_env(&self) -> Option<Env> {
        Env::system()
    }
}

#[cfg(unix)]
fn detach(command: &mut Command) {
    use std::os::unix::process::CommandExt as _;
    // A group of its own: a Ctrl-C in the terminal of the dialog does not reach the IDE.
    command.process_group(0);
}

#[cfg(windows)]
fn detach(command: &mut Command) {
    use std::os::windows::process::CommandExt as _;
    const DETACHED_PROCESS: u32 = 0x0000_0008;
    const CREATE_NEW_PROCESS_GROUP: u32 = 0x0000_0200;
    command.creation_flags(DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP);
}

/// Returns the parent pid of the bytes of `/proc/<pid>/stat`. The name of the program can hold `)`, so the fields start
/// after the last `)`.
#[cfg(any(target_os = "linux", test))]
pub(crate) fn parent_of_stat(stat: &[u8]) -> Option<u32> {
    let end = stat.iter().rposition(|byte| *byte == b')')?;
    let fields = std::str::from_utf8(&stat[end + 1..]).ok()?;
    fields.split_whitespace().nth(1)?.parse().ok()
}

/// Returns the arguments of the bytes of `/proc/<pid>/cmdline`, which ends each argument with a zero byte.
#[cfg(any(target_os = "linux", test))]
pub(crate) fn arguments_of_cmdline(cmdline: &[u8]) -> Vec<String> {
    cmdline
        .split(|byte| *byte == 0)
        .filter(|argument| !argument.is_empty())
        .map(|argument| String::from_utf8_lossy(argument).into_owned())
        .collect()
}

/// The parent processes, through a function that gives the parent of a pid and one that gives its facts.
#[cfg(any(target_os = "macos", target_os = "linux", windows))]
fn ancestors_of(start: u32, parent: impl Fn(u32) -> Option<u32>, info: impl Fn(u32) -> Option<ProcessInfo>) -> Vec<ProcessInfo> {
    let mut result = Vec::new();
    let mut pid = start;
    // A depth limit, so a cycle of a reused pid cannot loop.
    for _ in 0..64 {
        if pid <= 1 {
            break;
        }
        if let Some(process) = info(pid) {
            result.push(process);
        }
        match parent(pid) {
            Some(next) if next != pid => pid = next,
            _ => break,
        }
    }
    result
}

#[cfg(target_os = "macos")]
pub(crate) mod os {
    use std::ffi::{OsStr, c_int, c_void};
    use std::os::unix::ffi::OsStrExt as _;
    use std::path::PathBuf;

    use super::{ProcessInfo, ancestors_of};

    pub(crate) fn ancestors() -> Vec<ProcessInfo> {
        ancestors_of(std::os::unix::process::parent_id(), parent, info)
    }

    /// The processes of `proc_listallpids`, or `None` when the call fails.
    pub(crate) fn processes() -> Option<Vec<ProcessInfo>> {
        Some(
            pids()?
                .into_iter()
                .filter_map(|pid| u32::try_from(pid).ok())
                .filter(|pid| *pid > 0)
                .filter_map(info)
                .collect(),
        )
    }

    /// The facts of `pid`. macOS gives no arguments here, because each launcher of an IDE is a file in `Contents/MacOS`.
    fn info(pid: u32) -> Option<ProcessInfo> {
        Some(ProcessInfo {
            pid,
            executable: executable(pid)?,
            arguments: Vec::new(),
        })
    }

    /// The pids of `proc_listallpids`, which returns a count of pids. A full buffer can miss a pid, so the call then
    /// repeats with a buffer twice as large.
    fn pids() -> Option<Vec<libc::pid_t>> {
        // SAFETY: a null buffer with the size 0 asks only for the count.
        let estimate = unsafe { libc::proc_listallpids(std::ptr::null_mut(), 0) };
        let estimate = usize::try_from(estimate).ok()?;
        // Room for the processes that start between the two calls.
        let mut capacity = estimate + 64;
        for _ in 0..8 {
            let mut buffer: Vec<libc::pid_t> = vec![0; capacity];
            let size = c_int::try_from(buffer.len() * size_of::<libc::pid_t>()).ok()?;
            // SAFETY: `proc_listallpids` writes at most `size` bytes to `buffer`.
            let count = unsafe { libc::proc_listallpids(buffer.as_mut_ptr().cast::<c_void>(), size) };
            let count = usize::try_from(count).ok()?;
            if count < buffer.len() {
                buffer.truncate(count);
                return Some(buffer);
            }
            capacity *= 2;
        }
        None
    }

    /// The executable of `pid` with `proc_pidpath`.
    fn executable(pid: u32) -> Option<PathBuf> {
        let pid = c_int::try_from(pid).ok()?;
        let mut buffer = vec![0_u8; usize::try_from(libc::PROC_PIDPATHINFO_MAXSIZE).ok()?];
        let size = u32::try_from(buffer.len()).ok()?;
        // SAFETY: `proc_pidpath` writes at most `size` bytes to `buffer`.
        let written = unsafe { libc::proc_pidpath(pid, buffer.as_mut_ptr().cast::<c_void>(), size) };
        let written = usize::try_from(written).ok().filter(|written| *written > 0)?;
        Some(PathBuf::from(OsStr::from_bytes(&buffer[..written])))
    }

    /// The parent of `pid` with `proc_pidinfo(PROC_PIDTBSDINFO)`.
    fn parent(pid: u32) -> Option<u32> {
        let pid = c_int::try_from(pid).ok()?;
        // SAFETY: `proc_bsdinfo` is a C struct of integers and arrays, so all zero bytes are a valid value.
        let mut info: libc::proc_bsdinfo = unsafe { std::mem::zeroed() };
        let size = c_int::try_from(size_of::<libc::proc_bsdinfo>()).ok()?;
        // SAFETY: `proc_pidinfo` writes at most `size` bytes to `info`.
        let written = unsafe { libc::proc_pidinfo(pid, libc::PROC_PIDTBSDINFO, 0, (&raw mut info).cast::<c_void>(), size) };
        (written == size).then_some(info.pbi_ppid)
    }
}

#[cfg(target_os = "linux")]
pub(crate) mod os {
    use std::fs;
    use std::path::PathBuf;

    use super::{ProcessInfo, ancestors_of, arguments_of_cmdline, parent_of_stat};

    pub(crate) fn ancestors() -> Vec<ProcessInfo> {
        ancestors_of(std::os::unix::process::parent_id(), parent, info)
    }

    /// The processes of `/proc`, or `None` when `/proc` cannot be read. A process whose executable link the dialog
    /// cannot read is skipped.
    pub(crate) fn processes() -> Option<Vec<ProcessInfo>> {
        let entries = fs::read_dir("/proc").ok()?;
        Some(
            entries
                .filter_map(|entry| entry.ok()?.file_name().to_str()?.parse::<u32>().ok())
                .filter_map(info)
                .collect(),
        )
    }

    fn info(pid: u32) -> Option<ProcessInfo> {
        Some(ProcessInfo {
            pid,
            executable: executable(pid)?,
            arguments: fs::read(format!("/proc/{pid}/cmdline"))
                .map(|bytes| arguments_of_cmdline(&bytes))
                .unwrap_or_default(),
        })
    }

    fn executable(pid: u32) -> Option<PathBuf> {
        fs::read_link(format!("/proc/{pid}/exe")).ok()
    }

    fn parent(pid: u32) -> Option<u32> {
        parent_of_stat(&fs::read(format!("/proc/{pid}/stat")).ok()?)
    }
}

#[cfg(windows)]
pub(crate) mod os {
    use std::collections::BTreeMap;
    use std::ffi::OsString;
    use std::os::windows::ffi::OsStringExt as _;
    use std::path::PathBuf;

    use windows_sys::Win32::Foundation::{CloseHandle, HANDLE, INVALID_HANDLE_VALUE};
    use windows_sys::Win32::System::Diagnostics::ToolHelp::{
        CreateToolhelp32Snapshot, PROCESSENTRY32W, Process32FirstW, Process32NextW, TH32CS_SNAPPROCESS,
    };
    use windows_sys::Win32::System::Threading::{
        OpenProcess, PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION, QueryFullProcessImageNameW,
    };

    use super::{ProcessInfo, ancestors_of};

    /// The buffer sizes of [`executable`] in UTF-16 units: a usual path first, then the longest path of Windows.
    const PATH_CAPACITIES: [usize; 2] = [1024, 32_768];

    pub(crate) fn ancestors() -> Vec<ProcessInfo> {
        let Some(parents) = parents() else {
            return Vec::new();
        };
        let Some(&start) = parents.get(&std::process::id()) else {
            return Vec::new();
        };
        ancestors_of(start, |pid| parents.get(&pid).copied(), info)
    }

    /// The processes of a Toolhelp snapshot, or `None` when the snapshot fails. A process whose executable the dialog
    /// cannot read, such as a process of another user, is skipped.
    pub(crate) fn processes() -> Option<Vec<ProcessInfo>> {
        Some(parents()?.into_keys().filter_map(info).collect())
    }

    /// Windows gives no arguments here, because the launcher of an IDE runs the JVM in its own process.
    fn info(pid: u32) -> Option<ProcessInfo> {
        Some(ProcessInfo {
            pid,
            executable: executable(pid)?,
            arguments: Vec::new(),
        })
    }

    /// A handle that this module owns and closes.
    struct Handle(HANDLE);

    impl Drop for Handle {
        fn drop(&mut self) {
            // SAFETY: the handle is open, and only this value closes it.
            unsafe { CloseHandle(self.0) };
        }
    }

    /// The parent of each process of a Toolhelp snapshot, by pid.
    fn parents() -> Option<BTreeMap<u32, u32>> {
        // SAFETY: the call takes no pointer.
        let snapshot = unsafe { CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0) };
        if snapshot == INVALID_HANDLE_VALUE {
            return None;
        }
        let snapshot = Handle(snapshot);
        // SAFETY: `PROCESSENTRY32W` is a C struct of integers and arrays, so all zero bytes are a valid value.
        let mut entry: PROCESSENTRY32W = unsafe { std::mem::zeroed() };
        entry.dwSize = u32::try_from(size_of::<PROCESSENTRY32W>()).ok()?;
        let mut parents = BTreeMap::new();
        // SAFETY: `entry` is a `PROCESSENTRY32W` with its size in `dwSize`.
        let mut more = unsafe { Process32FirstW(snapshot.0, &raw mut entry) } != 0;
        while more {
            parents.insert(entry.th32ProcessID, entry.th32ParentProcessID);
            // SAFETY: as for `Process32FirstW`.
            more = unsafe { Process32NextW(snapshot.0, &raw mut entry) } != 0;
        }
        Some(parents)
    }

    /// The executable of `pid` with `QueryFullProcessImageNameW`.
    fn executable(pid: u32) -> Option<PathBuf> {
        // SAFETY: the call takes no pointer.
        let process = unsafe { OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid) };
        if process.is_null() {
            return None;
        }
        let process = Handle(process);
        for capacity in PATH_CAPACITIES {
            let mut buffer = vec![0_u16; capacity];
            let mut size = u32::try_from(capacity).ok()?;
            // SAFETY: the call writes at most `size` units to `buffer`, and then the count without the terminator.
            let written = unsafe { QueryFullProcessImageNameW(process.0, PROCESS_NAME_WIN32, buffer.as_mut_ptr(), &raw mut size) };
            if written != 0 {
                buffer.truncate(usize::try_from(size).ok()?);
                return Some(PathBuf::from(OsString::from_wide(&buffer)));
            }
        }
        None
    }
}

/// No detection: the dialog asks the user to quit the IDE, and the rename of the apply step retries.
#[cfg(not(any(target_os = "macos", target_os = "linux", windows)))]
pub(crate) mod os {
    use super::ProcessInfo;

    pub(crate) const fn ancestors() -> Vec<ProcessInfo> {
        Vec::new()
    }

    pub(crate) const fn processes() -> Option<Vec<ProcessInfo>> {
        None
    }
}

#[cfg(test)]
mod tests;
