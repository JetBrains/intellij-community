// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The staged home and the two renames that replace the IDE home with it.
//!
//! The staging base is the `.app` on macOS and the home elsewhere. The updater copies the export into
//! `<base>.update-ide-new.tmp-<pid>`, and a rename makes it `<base>.update-ide-new`. The apply step renames `<base>` to
//! `<base>.update-ide-old` and `<base>.update-ide-new` to `<base>`. Each rename stays in the directory of the base, so
//! it is atomic on one volume. Only the updater writes a directory with these names, so it removes one of an earlier
//! run.

use std::ffi::{OsStr, OsString};
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::Duration;

use anyhow::{Context as _, Result, bail};

use crate::bazel::join_slash;
use crate::update::Progress;
use crate::update::repository::{remove_leftovers, suffixed};
use homearchive::home::{HomePlan, copy_plan};

/// The suffix of the staged home. Only the updater writes a directory with this name, so it removes one of an earlier run.
pub(crate) const NEW_SUFFIX: &str = ".update-ide-new";
/// The suffix of the previous home during the apply step. Only the updater writes a directory with this name.
pub(crate) const OLD_SUFFIX: &str = ".update-ide-old";

/// The staged home before its rename to `<base>.update-ide-new`.
#[derive(Debug)]
pub(crate) struct StagedHome {
    /// `<base>.update-ide-new.tmp-<pid>`.
    pub(crate) root: PathBuf,
    /// The home inside `root`: `root/Contents` on macOS, `root` elsewhere.
    pub(crate) home: PathBuf,
}

/// Copies the export home into `<base>.update-ide-new.tmp-<pid>` by the plan. `prefix` is the path of the home in the
/// staging directory: `Contents` on macOS and empty elsewhere.
pub(crate) fn copy_home(export_home: &Path, plan: &HomePlan, base: &Path, prefix: &str) -> Result<StagedHome> {
    let root = suffixed(base, &format!("{NEW_SUFFIX}.tmp-{}", std::process::id()));
    let home = if prefix.is_empty() { root.clone() } else { root.join(prefix) };
    fs::create_dir_all(&home).with_context(|| format!("cannot create {}", home.display()))?;
    let staged = StagedHome { root, home };
    if let Err(error) = copy_plan(export_home, plan, &staged.home) {
        let _ = fs::remove_dir_all(&staged.root);
        return Err(error);
    }
    Ok(staged)
}

/// The path of `product-info.json` relative to the staging base.
pub(crate) const PRODUCT_INFO_IN_BASE: &str = if cfg!(target_os = "macos") {
    "Contents/Resources/product-info.json"
} else {
    "product-info.json"
};

/// Refuses a staging base that exists and has no `product-info.json`. The apply step removes the previous home, so a
/// wrong `--home` must not remove a directory that is not an IDE home.
pub(crate) fn check_existing_home(base: &Path) -> Result<()> {
    if fs::symlink_metadata(base).is_ok() && !join_slash(base, PRODUCT_INFO_IN_BASE).is_file() {
        bail!(
            "{} exists and has no {PRODUCT_INFO_IN_BASE}, so it is not an IDE home. The updater replaces only an IDE home",
            base.display()
        );
    }
    Ok(())
}

/// Refuses a `<base>.update-ide-old` when `<base>` does not exist. A failed restore leaves that state, and the directory
/// is then the only copy of the previous home.
pub(crate) fn check_orphan_old_home(base: &Path) -> Result<()> {
    let old = suffixed(base, OLD_SUFFIX);
    if fs::symlink_metadata(&old).is_ok() && fs::symlink_metadata(base).is_err() {
        bail!(
            "{} holds the previous IDE home, and {} does not exist. Rename it back to {}",
            old.display(),
            base.display(),
            base.display()
        );
    }
    Ok(())
}

/// Removes a staged home of an earlier run: `<base>.update-ide-new` and each `<base>.update-ide-new.tmp-*`.
pub(crate) fn remove_staged_leftovers(base: &Path) -> Result<()> {
    let new = suffixed(base, NEW_SUFFIX);
    if fs::symlink_metadata(&new).is_ok() {
        fs::remove_dir_all(&new).with_context(|| format!("cannot remove {}, a leftover of an earlier run", new.display()))?;
    }
    remove_leftovers(base, &format!("{NEW_SUFFIX}.tmp-"))
}

/// The environment variable that names the code signing identity of the staged `.app` on macOS. The value `-` keeps the
/// ad-hoc signature, as `codesign --sign -` names it.
pub(crate) const CODESIGN_IDENTITY_VARIABLE: &str = "DIST_CODESIGN_IDENTITY";

const CODESIGN: &str = "/usr/bin/codesign";
const PLIST_BUDDY: &str = "/usr/libexec/PlistBuddy";
const SECURITY: &str = "/usr/bin/security";

/// Runs a program with its arguments. It returns the standard output, or an error with the exit status and the standard
/// error.
pub(crate) type RunTool<'a> = dyn FnMut(&Path, &[&OsStr]) -> Result<Vec<u8>> + 'a;

/// How the updater signs the staged `.app` on macOS.
#[derive(Debug, PartialEq, Eq)]
pub(crate) enum Signing {
    /// [`CODESIGN_IDENTITY_VARIABLE`] is `-`: no signing tool runs, and the home keeps its ad-hoc signature.
    AdHoc,
    /// [`CODESIGN_IDENTITY_VARIABLE`] names this identity. A failed signature fails the update.
    Configured(OsString),
    /// [`CODESIGN_IDENTITY_VARIABLE`] is absent or empty: the updater looks up an identity in the keychain. A failure is
    /// a progress line, and the home keeps its ad-hoc signature.
    Discover,
}

impl Signing {
    /// Reads the value of [`CODESIGN_IDENTITY_VARIABLE`].
    pub(crate) fn from_variable(value: Option<OsString>) -> Self {
        match value {
            None => Self::Discover,
            Some(value) if value.is_empty() => Self::Discover,
            Some(value) if value == "-" => Self::AdHoc,
            Some(value) => Self::Configured(value),
        }
    }
}

/// A valid code signing identity of the keychain, as `security find-identity -v -p codesigning` prints it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Identity {
    /// The SHA-1 hash of the certificate. `codesign --sign` takes it, and two certificates of one name stay apart.
    pub(crate) hash: String,
    pub(crate) name: String,
}

/// The identity that [`choose_identity`] takes from the keychain.
#[derive(Debug, PartialEq, Eq)]
pub(crate) enum Choice<'a> {
    None,
    One(&'a Identity),
    /// The identities of the best kind have different names, so the choice is the user's.
    Ambiguous(Vec<&'a Identity>),
}

/// Signs the staged `.app` on macOS as [`Signing::from_variable`] reads [`CODESIGN_IDENTITY_VARIABLE`]. On another OS it
/// runs no tool, and a configured identity gets a progress line.
pub(crate) fn sign(staged: &StagedHome, progress: &Progress) -> Result<()> {
    let signing = Signing::from_variable(std::env::var_os(CODESIGN_IDENTITY_VARIABLE));
    if !cfg!(target_os = "macos") {
        if matches!(signing, Signing::Configured(_)) {
            progress.warn(&format!(
                "{CODESIGN_IDENTITY_VARIABLE} applies only on macOS, so the updater ignores it"
            ));
        }
        return Ok(());
    }
    sign_with(staged, &signing, progress, &mut run_tool)
}

/// [`sign`] on macOS with the signing and the tool run as parameters, so a test can check the command lines and fail one.
///
/// The signature takes `CFBundleIdentifier` of `Contents/Info.plist` as its identifier, so each update has the same one.
/// A failed signature of a configured identity removes the staged home, so no apply step can install an unsigned home.
pub(crate) fn sign_with(staged: &StagedHome, signing: &Signing, progress: &Progress, run: &mut RunTool<'_>) -> Result<()> {
    match signing {
        Signing::AdHoc => Ok(()),
        Signing::Configured(identity) => {
            progress.line(&format!("signing the staged home with the identity {}", identity.display()));
            if let Err(error) = sign_bundle(&staged.root, identity, run) {
                let _ = fs::remove_dir_all(&staged.root);
                return Err(error).with_context(|| {
                    format!(
                        "cannot sign the staged home with the identity {} of {CODESIGN_IDENTITY_VARIABLE}. \
                         Set {CODESIGN_IDENTITY_VARIABLE}=- to install the home with its ad-hoc signature",
                        identity.display()
                    )
                });
            }
            progress.done(&format!("signed the staged home with the identity {}", identity.display()));
            Ok(())
        }
        Signing::Discover => {
            sign_with_keychain_identity(&staged.root, progress, run);
            Ok(())
        }
    }
}

/// Signs the `.app` with the identity that [`choose_identity`] takes from the keychain. Each failure is a progress line.
fn sign_with_keychain_identity(app: &Path, progress: &Progress, run: &mut RunTool<'_>) {
    let printed = match run(
        Path::new(SECURITY),
        &[
            OsStr::new("find-identity"),
            OsStr::new("-v"),
            OsStr::new("-p"),
            OsStr::new("codesigning"),
        ],
    ) {
        Ok(printed) => printed,
        Err(error) => {
            progress.warn(&format!(
                "cannot list the code signing identities, so the home keeps its ad-hoc signature: {error:#}"
            ));
            return;
        }
    };
    let identities = parse_identities(&String::from_utf8_lossy(&printed));
    let identity = match choose_identity(&identities) {
        Choice::One(identity) => identity,
        Choice::None => {
            progress.line(&format!(
                "the keychain has no code signing identity, so macOS forgets the privacy grants of the IDE after the update. \
                 Set {CODESIGN_IDENTITY_VARIABLE} to an identity to keep them"
            ));
            return;
        }
        Choice::Ambiguous(candidates) => {
            let listed = candidates
                .iter()
                .map(|identity| format!("{CODESIGN_IDENTITY_VARIABLE}={} for \"{}\"", identity.hash, identity.name))
                .collect::<Vec<_>>()
                .join(", ");
            progress.warn(&format!(
                "several code signing identities fit, so the home keeps its ad-hoc signature. Choose one: {listed}"
            ));
            return;
        }
    };
    progress.line(&format!(
        "signing the staged home with \"{}\" of the keychain. {CODESIGN_IDENTITY_VARIABLE}=- turns it off",
        identity.name
    ));
    if let Err(error) = sign_bundle(app, OsStr::new(&identity.hash), run) {
        progress.warn(&format!(
            "cannot sign the staged home with \"{}\", so the home keeps its ad-hoc signature: {error:#}",
            identity.name
        ));
        return;
    }
    progress.done(&format!("signed the staged home with \"{}\"", identity.name));
}

/// Reads the lines `N) <SHA-1> "<name>"` of `security find-identity`. It skips every other line, such as the count and an
/// identity with a trailing `(CSSMERR_...)` status, and a repeated hash.
pub(crate) fn parse_identities(text: &str) -> Vec<Identity> {
    let mut identities: Vec<Identity> = Vec::new();
    for line in text.lines() {
        let Some((index, rest)) = line.trim().split_once(") ") else {
            continue;
        };
        let Some((hash, quoted)) = rest.split_once(' ') else {
            continue;
        };
        let Some(name) = quoted.strip_prefix('"').and_then(|name| name.strip_suffix('"')) else {
            continue;
        };
        let is_hash = hash.len() == 40 && hash.bytes().all(|byte| byte.is_ascii_hexdigit());
        if index.is_empty() || !index.bytes().all(|byte| byte.is_ascii_digit()) || !is_hash || name.is_empty() {
            continue;
        }
        if identities.iter().all(|identity| identity.hash != hash) {
            identities.push(Identity {
                hash: hash.to_owned(),
                name: name.to_owned(),
            });
        }
    }
    identities
}

/// Takes the identity of the best kind: `Apple Development` (`Mac Developer` before 2019), then `Developer ID
/// Application`, then any other. Identities of one name have the same designated requirement, so the lowest hash of them
/// is the choice. Different names are [`Choice::Ambiguous`].
pub(crate) fn choose_identity(identities: &[Identity]) -> Choice<'_> {
    let Some(best) = identities.iter().map(identity_rank).min() else {
        return Choice::None;
    };
    let mut candidates = identities
        .iter()
        .filter(|identity| identity_rank(identity) == best)
        .collect::<Vec<_>>();
    candidates.sort_by(|left, right| left.hash.cmp(&right.hash));
    if candidates.iter().all(|identity| identity.name == candidates[0].name) {
        Choice::One(candidates[0])
    } else {
        Choice::Ambiguous(candidates)
    }
}

fn identity_rank(identity: &Identity) -> u8 {
    let name = identity.name.as_str();
    if name.starts_with("Apple Development: ") || name.starts_with("Mac Developer: ") {
        0
    } else if name.starts_with("Developer ID Application: ") {
        1
    } else {
        2
    }
}

fn sign_bundle(app: &Path, identity: &OsStr, run: &mut RunTool<'_>) -> Result<()> {
    let plist = app.join("Contents/Info.plist");
    let printed = run(
        Path::new(PLIST_BUDDY),
        &[OsStr::new("-c"), OsStr::new("Print :CFBundleIdentifier"), plist.as_os_str()],
    )?;
    let identifier = String::from_utf8(printed)
        .ok()
        .map(|text| text.trim().to_owned())
        .filter(|text| !text.is_empty())
        .with_context(|| format!("{} has no CFBundleIdentifier", plist.display()))?;
    run(
        Path::new(CODESIGN),
        &[
            OsStr::new("--force"),
            OsStr::new("--deep"),
            OsStr::new("--sign"),
            identity,
            OsStr::new("--identifier"),
            OsStr::new(&identifier),
            app.as_os_str(),
        ],
    )?;
    Ok(())
}

fn run_tool(program: &Path, args: &[&OsStr]) -> Result<Vec<u8>> {
    let output = Command::new(program)
        .args(args)
        .output()
        .with_context(|| format!("cannot run {}", program.display()))?;
    if !output.status.success() {
        bail!(
            "{} failed with {}: {}",
            program.display(),
            output.status,
            String::from_utf8_lossy(&output.stderr).trim()
        );
    }
    Ok(output.stdout)
}

/// Renames the staged home to `<base>.update-ide-new`.
pub(crate) fn publish(staged: &StagedHome, base: &Path) -> Result<PathBuf> {
    let new = suffixed(base, NEW_SUFFIX);
    if let Err(error) = fs::rename(&staged.root, &new) {
        let _ = fs::remove_dir_all(&staged.root);
        return Err(error).with_context(|| format!("cannot rename {} to {}", staged.root.display(), new.display()));
    }
    Ok(new)
}

/// The copy of the updater that the apply step runs: `<base>.dist`, with `.exe` on Windows.
///
/// Windows installer detection asks for elevation when an executable has no manifest and its name holds a word such
/// as "update". So the suffix holds no such word. The base name can hold one, and the `asInvoker` manifest of the
/// Windows binary covers that case.
pub(crate) fn staged_binary(base: &Path) -> PathBuf {
    suffixed(base, if cfg!(windows) { ".dist.exe" } else { ".dist" })
}

/// Copies the running binary to [`staged_binary`], so a rebuild of the tool before the restart does not change the
/// apply step. A copy of an earlier run goes away first.
pub(crate) fn copy_binary(base: &Path) -> Result<PathBuf> {
    let source = std::env::current_exe().context("cannot find the running binary")?;
    let destination = staged_binary(base);
    remove_file_if_present(&destination)?;
    fscopy::copy_with_mode(&source, &destination, true, None)
        .with_context(|| format!("cannot copy {} to {}", source.display(), destination.display()))?;
    Ok(destination)
}

fn remove_file_if_present(path: &Path) -> Result<()> {
    match fs::remove_file(path) {
        Err(error) if error.kind() != io::ErrorKind::NotFound => Err(error).with_context(|| format!("cannot remove {}", path.display())),
        _ => Ok(()),
    }
}

/// Replaces `<base>` with `<base>.update-ide-new` through two renames. Then it removes `<base>.update-ide-old` and the
/// staged binary.
///
/// A `<base>.update-ide-old` of an earlier run goes away first when `<base>` exists. When `<base>` does not exist, that
/// directory can be the only copy of the previous home, and [`check_orphan_old_home`] refuses. When the second rename
/// fails, `<base>.update-ide-old` goes back to `<base>`. A failure to remove `<base>.update-ide-old` is a progress line,
/// because the home is in place.
pub(crate) fn apply(base: &Path, progress: &Progress) -> Result<()> {
    apply_with(base, progress, &mut rename_with_retry)
}

/// [`apply`] with the rename as a parameter, so a test can fail one rename.
pub(crate) fn apply_with(base: &Path, progress: &Progress, rename: &mut dyn FnMut(&Path, &Path) -> io::Result<()>) -> Result<()> {
    let new = suffixed(base, NEW_SUFFIX);
    let old = suffixed(base, OLD_SUFFIX);
    if fs::symlink_metadata(&new).is_err() {
        bail!("{} does not exist. Run update-ide without --apply-staged first", new.display());
    }
    check_existing_home(base)?;
    check_orphan_old_home(base)?;
    let has_home = fs::symlink_metadata(base).is_ok();
    if fs::symlink_metadata(&old).is_ok() {
        fs::remove_dir_all(&old).with_context(|| format!("cannot remove {}, a leftover of an earlier run", old.display()))?;
    }
    if has_home {
        rename(base, &old).with_context(|| format!("cannot rename the IDE home {} to {}", base.display(), old.display()))?;
    }
    if let Err(error) = rename(&new, base) {
        if has_home && let Err(restore) = rename(&old, base) {
            return Err(error).with_context(|| {
                format!(
                    "cannot rename {} to {}, and cannot rename {} back: {restore}",
                    new.display(),
                    base.display(),
                    old.display()
                )
            });
        }
        let state = if has_home {
            "The previous home is back in place"
        } else {
            "No home was in place"
        };
        return Err(error).with_context(|| format!("cannot rename {} to {}. {state}", new.display(), base.display()));
    }
    progress.done(&format!("installed {}", base.display()));
    if has_home && let Err(error) = fs::remove_dir_all(&old) {
        progress.warn(&format!("cannot remove {}: {error}", old.display()));
    }
    remove_staged_binary(&staged_binary(base), progress);
    Ok(())
}

/// Removes the staged binary. On Windows a running binary cannot remove itself, so the copy stays until the next stage
/// replaces it.
fn remove_staged_binary(binary: &Path, progress: &Progress) {
    let running = std::env::current_exe().ok().and_then(|path| fscopy::real_path(&path).ok());
    let staged = fscopy::real_path(binary).ok();
    if cfg!(windows) && running.is_some() && running == staged {
        return;
    }
    if let Err(error) = remove_file_if_present(binary) {
        progress.warn(&format!("{error:#}"));
    }
}

/// Renames the home or an installed plugin with [`fscopy::rename_with_retry`]. On Windows the old IDE can hold a file
/// open while it exits, so the deadline is 30 s.
pub(crate) fn rename_with_retry(from: &Path, to: &Path) -> io::Result<()> {
    fscopy::rename_with_retry(from, to, Duration::from_secs(30))
}

#[cfg(test)]
mod tests;
