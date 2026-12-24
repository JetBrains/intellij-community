// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::{OsStr, OsString};
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use testkit::{TempDir, permission_bits, read_text, require_absent, require_error, write_file};

use crate::test_support::write_export;
use crate::update::Progress;
use crate::update::stage::{
    Choice, Identity, PRODUCT_INFO_IN_BASE, Signing, StagedHome, apply_with, check_existing_home, check_orphan_old_home, choose_identity,
    copy_home, parse_identities, publish, remove_staged_leftovers, sign_with, staged_binary,
};
use homestage::home::{ExportLinks, Metadata, plan_home};

#[test]
fn the_staged_home_has_the_modes_of_the_layout() {
    let temporary = TempDir::new();
    let export = temporary.path().join("export/Contents");
    let layout = write_export(&export);
    let plan = plan_home(&export, &layout, Metadata::Copy, ExportLinks::Written).unwrap();
    let base = temporary.path().join("IDEA.app");
    let staged = copy_home(&export, &plan, &base, "Contents").unwrap();
    assert_eq!(staged.home, staged.root.join("Contents"));
    let mode = |path: &str| permission_bits(&fs::symlink_metadata(staged.home.join(path)).unwrap());
    if cfg!(unix) {
        assert_eq!(mode("bin/idea"), 0o755);
        assert_eq!(mode("bin/idea.vmoptions"), 0o644);
        assert_eq!(mode("fingerprint.txt"), 0o644);
        assert_eq!(mode("plugins/x/bin/tool"), 0o750);
        assert_eq!(mode("plugins/x/empty"), 0o700);
        assert_eq!(mode("lib"), 0o755);
    }
    assert_eq!(fs::read_link(staged.home.join("bin/app.jar")).unwrap(), Path::new("../lib/app.jar"));
    assert_eq!(read_text(staged.home.join("bin/app.jar")), "jar");

    let new = publish(&staged, &base).unwrap();
    assert_eq!(new, temporary.path().join("IDEA.app.update-ide-new"));
    require_absent(&staged.root);
    assert_eq!(read_text(new.join("Contents/bin/idea")), "launcher");
}

#[test]
fn the_leftovers_of_an_earlier_stage_go_away() {
    let temporary = TempDir::new();
    let base = temporary.path().join("home");
    write_file(temporary.path().join("home.update-ide-new/bin/idea"), "old staged");
    write_file(temporary.path().join("home.update-ide-new.tmp-17/bin/idea"), "crashed");
    write_file(temporary.path().join("home/bin/idea"), "installed");
    write_file(temporary.path().join("home.newer/bin/idea"), "a neighbour");
    write_file(temporary.path().join("home.update-ide-new.tmp-notes/a.txt"), "a neighbour");
    remove_staged_leftovers(&base).unwrap();
    require_absent(temporary.path().join("home.update-ide-new"));
    require_absent(temporary.path().join("home.update-ide-new.tmp-17"));
    assert_eq!(read_text(base.join("bin/idea")), "installed");
    assert_eq!(read_text(temporary.path().join("home.newer/bin/idea")), "a neighbour");
    assert_eq!(
        read_text(temporary.path().join("home.update-ide-new.tmp-notes/a.txt")),
        "a neighbour"
    );
}

#[test]
fn the_staged_binary_is_beside_the_base() {
    let name = if cfg!(windows) { "IDEA.app.dist.exe" } else { "IDEA.app.dist" };
    assert_eq!(staged_binary(Path::new("/a/IDEA.app")), Path::new("/a").join(name));
}

/// Windows installer detection asks for elevation when an executable has no manifest and its name holds one of these
/// words. A base name such as `idea-patched` can hold one, so the test checks the part after the base.
#[test]
fn the_staged_binary_suffix_holds_no_word_that_windows_installer_detection_reads() {
    for base in ["IDEA.app", "idea-patched"] {
        let name = staged_binary(&Path::new("/a").join(base))
            .file_name()
            .unwrap()
            .to_string_lossy()
            .into_owned();
        let suffix = name.strip_prefix(base).unwrap().to_lowercase();
        for word in ["update", "setup", "install", "patch", "upgrade"] {
            assert!(
                !suffix.contains(word),
                "the suffix {suffix} of the staged binary {name} holds {word}"
            );
        }
    }
}

fn rename(from: &Path, to: &Path) -> io::Result<()> {
    fs::rename(from, to)
}

/// Writes an IDE home at `directory`: `product-info.json` and `build.txt` with the text.
fn write_home(directory: &Path, text: &str) {
    write_file(directory.join(PRODUCT_INFO_IN_BASE), "{}");
    write_file(directory.join("build.txt"), text);
}

#[test]
fn two_renames_replace_the_home_and_remove_the_old_one() {
    let temporary = TempDir::new();
    let base = temporary.path().join("home");
    write_home(&base, "old");
    write_home(&temporary.path().join("home.update-ide-new"), "new");
    write_file(staged_binary(&base), "binary");
    apply_with(&base, &Progress::silent(), &mut rename).unwrap();
    assert_eq!(read_text(base.join("build.txt")), "new");
    require_absent(temporary.path().join("home.update-ide-new"));
    require_absent(temporary.path().join("home.update-ide-old"));
    require_absent(staged_binary(&base));
}

#[test]
fn the_first_install_needs_one_rename() {
    let temporary = TempDir::new();
    let base = temporary.path().join("home");
    write_home(&temporary.path().join("home.update-ide-new"), "new");
    let mut calls = Vec::new();
    apply_with(&base, &Progress::silent(), &mut |from: &Path, to: &Path| {
        calls.push((from.to_path_buf(), to.to_path_buf()));
        fs::rename(from, to)
    })
    .unwrap();
    assert_eq!(calls, [(temporary.path().join("home.update-ide-new"), base.clone())]);
    assert_eq!(read_text(base.join("build.txt")), "new");
}

fn failing_rename(failing: &Path) -> impl FnMut(&Path, &Path) -> io::Result<()> + '_ {
    move |from: &Path, to: &Path| {
        if from == failing {
            return Err(io::Error::new(io::ErrorKind::PermissionDenied, "the old IDE holds a file"));
        }
        fs::rename(from, to)
    }
}

#[test]
fn a_failed_second_rename_restores_the_home() {
    let temporary = TempDir::new();
    let base = temporary.path().join("home");
    let new = temporary.path().join("home.update-ide-new");
    write_home(&base, "old");
    write_home(&new, "new");
    let result = apply_with(&base, &Progress::silent(), &mut failing_rename(&new));
    require_error(result, "The previous home is back in place: the old IDE holds a file");
    assert_eq!(read_text(base.join("build.txt")), "old");
    assert_eq!(read_text(new.join("build.txt")), "new");
    require_absent(temporary.path().join("home.update-ide-old"));

    fs::remove_dir_all(&base).unwrap();
    let result = apply_with(&base, &Progress::silent(), &mut failing_rename(&new));
    require_error(result, "No home was in place: the old IDE holds a file");
    require_absent(&base);
}

#[test]
fn the_apply_step_refuses_without_a_staged_home_or_with_an_orphan_old_home() {
    let temporary = TempDir::new();
    let base = temporary.path().join("home");
    require_error(
        apply_with(&base, &Progress::silent(), &mut rename),
        "home.update-ide-new does not exist. Run update-ide without --apply-staged first",
    );

    write_home(&temporary.path().join("home.update-ide-new"), "new");
    write_home(&temporary.path().join("home.update-ide-old"), "previous");
    require_error(
        apply_with(&base, &Progress::silent(), &mut rename),
        "holds the previous IDE home, and",
    );
    assert_eq!(read_text(temporary.path().join("home.update-ide-old/build.txt")), "previous");

    // With the home in place, a `.update-ide-old` is a leftover of an earlier apply step.
    write_home(&base, "current");
    apply_with(&base, &Progress::silent(), &mut rename).unwrap();
    assert_eq!(read_text(base.join("build.txt")), "new");
    require_absent(temporary.path().join("home.update-ide-old"));
}

/// A wrong `--home` names a directory that is not an IDE home. The apply step would remove it with `<base>.update-ide-old`.
#[test]
fn a_directory_that_is_not_an_ide_home_is_refused() {
    let temporary = TempDir::new();
    let base = temporary.path().join("home");
    write_file(base.join("notes.txt"), "user data");
    write_home(&temporary.path().join("home.update-ide-new"), "new");
    require_error(check_existing_home(&base), "so it is not an IDE home");
    require_error(apply_with(&base, &Progress::silent(), &mut rename), "so it is not an IDE home");
    assert_eq!(read_text(base.join("notes.txt")), "user data");
    check_existing_home(&temporary.path().join("absent")).unwrap();
}

/// When the restore fails too, the error names both directories, and the next apply step refuses the orphan.
#[test]
fn a_failed_restore_names_both_directories() {
    let temporary = TempDir::new();
    let base = temporary.path().join("home");
    let new = temporary.path().join("home.update-ide-new");
    let old = temporary.path().join("home.update-ide-old");
    write_home(&base, "old");
    write_home(&new, "new");
    let result = apply_with(&base, &Progress::silent(), &mut |from: &Path, to: &Path| {
        if from == new || from == old {
            return Err(io::Error::new(io::ErrorKind::PermissionDenied, "locked"));
        }
        fs::rename(from, to)
    });
    require_error(result, "and cannot rename");
    assert_eq!(read_text(old.join("build.txt")), "old");
    require_error(check_orphan_old_home(&base), "holds the previous IDE home");
}

/// The command lines of the signing tools. PlistBuddy prints the identifier, `security` prints `identities`, and codesign
/// fails when `codesign_fails` is set.
struct Tools {
    calls: Vec<(PathBuf, Vec<OsString>)>,
    identities: &'static str,
    codesign_fails: bool,
}

impl Tools {
    const fn new(identities: &'static str, codesign_fails: bool) -> Self {
        Self {
            calls: Vec::new(),
            identities,
            codesign_fails,
        }
    }

    fn run(&mut self, program: &Path, args: &[&OsStr]) -> anyhow::Result<Vec<u8>> {
        self.calls
            .push((program.to_path_buf(), args.iter().map(|arg| arg.to_os_string()).collect()));
        match program.file_name().and_then(OsStr::to_str) {
            Some("PlistBuddy") => Ok(b"com.jetbrains.unified.ide\n".to_vec()),
            Some("security") => Ok(self.identities.as_bytes().to_vec()),
            Some("codesign") if self.codesign_fails => anyhow::bail!("errSecInternalComponent"),
            _ => Ok(Vec::new()),
        }
    }

    fn sign(&mut self, staged: &StagedHome, signing: &Signing) -> anyhow::Result<()> {
        sign_with(staged, signing, &Progress::silent(), &mut |program: &Path, args: &[&OsStr]| {
            self.run(program, args)
        })
    }

    fn programs(&self) -> Vec<&str> {
        self.calls
            .iter()
            .map(|(program, _)| program.file_name().and_then(OsStr::to_str).unwrap_or_default())
            .collect()
    }
}

const APPLE_DEVELOPMENT: &str = "78D992EA8C34F67A6E5FC4C8F03776B94A0F3E52";
const SELF_SIGNED: &str = "1111111111111111111111111111111111111111";

/// The output of `security find-identity -v -p codesigning` with one Apple Development identity and one self-signed one.
const TWO_IDENTITIES: &str = "  1) 1111111111111111111111111111111111111111 \"JetBrains Dev\"\n  \
    2) 78D992EA8C34F67A6E5FC4C8F03776B94A0F3E52 \"Apple Development: dev@example.com (46J77T9RW3)\"\n     \
    2 valid identities found\n";

/// A staged `.app` at `home.update-ide-new.tmp-1`, and the home `home` beside it.
fn staged_app(temporary: &TempDir) -> (PathBuf, StagedHome) {
    let base = temporary.path().join("home");
    write_home(&base, "old");
    let root = temporary.path().join("home.update-ide-new.tmp-1");
    write_home(&root, "new");
    let home = root.join("Contents");
    (base, StagedHome { root, home })
}

fn args(values: &[&str]) -> Vec<OsString> {
    values.iter().map(OsString::from).collect()
}

fn identity(hash: &str, name: &str) -> Identity {
    Identity {
        hash: hash.to_owned(),
        name: name.to_owned(),
    }
}

fn codesign_call(staged: &StagedHome, identity: &str) -> (PathBuf, Vec<OsString>) {
    let root = staged.root.display().to_string();
    (
        PathBuf::from("/usr/bin/codesign"),
        args(&[
            "--force",
            "--deep",
            "--sign",
            identity,
            "--identifier",
            "com.jetbrains.unified.ide",
            &root,
        ]),
    )
}

#[test]
fn the_variable_selects_the_signing() {
    assert_eq!(Signing::from_variable(None), Signing::Discover);
    assert_eq!(Signing::from_variable(Some(OsString::new())), Signing::Discover);
    assert_eq!(Signing::from_variable(Some(OsString::from("-"))), Signing::AdHoc);
    assert_eq!(
        Signing::from_variable(Some(OsString::from("JetBrains Dev"))),
        Signing::Configured(OsString::from("JetBrains Dev"))
    );
}

#[test]
fn ad_hoc_runs_no_signing_tool() {
    let temporary = TempDir::new();
    let (_, staged) = staged_app(&temporary);
    let mut tools = Tools::new(TWO_IDENTITIES, false);
    tools.sign(&staged, &Signing::AdHoc).unwrap();
    assert!(tools.calls.is_empty(), "{:?}", tools.calls);
    assert_eq!(read_text(staged.root.join("build.txt")), "new");
}

#[test]
fn an_identity_signs_the_staged_app_with_the_identifier_of_its_info_plist() {
    let temporary = TempDir::new();
    let (_, staged) = staged_app(&temporary);
    let mut tools = Tools::new(TWO_IDENTITIES, false);
    tools.sign(&staged, &Signing::Configured(OsString::from("JetBrains Dev"))).unwrap();
    let plist = staged.root.join("Contents/Info.plist").display().to_string();
    assert_eq!(
        tools.calls,
        [
            (
                PathBuf::from("/usr/libexec/PlistBuddy"),
                args(&["-c", "Print :CFBundleIdentifier", &plist])
            ),
            codesign_call(&staged, "JetBrains Dev"),
        ]
    );
    assert_eq!(read_text(staged.root.join("build.txt")), "new");
}

/// A failed signature removes the staged home before its rename, so the apply step has nothing to install.
#[test]
fn a_failed_signature_removes_the_staged_home_before_the_renames() {
    let temporary = TempDir::new();
    let (base, staged) = staged_app(&temporary);
    let mut tools = Tools::new(TWO_IDENTITIES, true);
    let result = tools.sign(&staged, &Signing::Configured(OsString::from("JetBrains Dev")));
    require_error(
        result,
        "cannot sign the staged home with the identity JetBrains Dev of DIST_CODESIGN_IDENTITY. \
         Set DIST_CODESIGN_IDENTITY=- to install the home with its ad-hoc signature: errSecInternalComponent",
    );
    require_absent(&staged.root);
    let mut renames = Vec::new();
    let result = apply_with(&base, &Progress::silent(), &mut |from: &Path, to: &Path| {
        renames.push((from.to_path_buf(), to.to_path_buf()));
        fs::rename(from, to)
    });
    require_error(result, "home.update-ide-new does not exist");
    assert!(renames.is_empty(), "{renames:?}");
    assert_eq!(read_text(base.join("build.txt")), "old");
}

#[test]
fn without_the_variable_the_apple_development_identity_of_the_keychain_signs_the_staged_app() {
    let temporary = TempDir::new();
    let (_, staged) = staged_app(&temporary);
    let mut tools = Tools::new(TWO_IDENTITIES, false);
    tools.sign(&staged, &Signing::Discover).unwrap();
    assert_eq!(
        tools.calls[0],
        (
            PathBuf::from("/usr/bin/security"),
            args(&["find-identity", "-v", "-p", "codesigning"])
        )
    );
    assert_eq!(tools.programs(), ["security", "PlistBuddy", "codesign"]);
    assert_eq!(tools.calls[2], codesign_call(&staged, APPLE_DEVELOPMENT));
    assert_eq!(read_text(staged.root.join("build.txt")), "new");
}

#[test]
fn an_empty_keychain_runs_no_codesign() {
    let temporary = TempDir::new();
    let (_, staged) = staged_app(&temporary);
    let mut tools = Tools::new("     0 valid identities found\n", false);
    tools.sign(&staged, &Signing::Discover).unwrap();
    assert_eq!(tools.programs(), ["security"]);
    assert_eq!(read_text(staged.root.join("build.txt")), "new");
}

#[test]
fn identities_of_different_names_run_no_codesign() {
    let temporary = TempDir::new();
    let (_, staged) = staged_app(&temporary);
    let mut tools = Tools::new(
        "  1) 78D992EA8C34F67A6E5FC4C8F03776B94A0F3E52 \"Apple Development: a@example.com (AAAAAAAAAA)\"\n  \
         2) 2222222222222222222222222222222222222222 \"Apple Development: b@example.com (BBBBBBBBBB)\"\n",
        false,
    );
    tools.sign(&staged, &Signing::Discover).unwrap();
    assert_eq!(tools.programs(), ["security"]);
    assert_eq!(read_text(staged.root.join("build.txt")), "new");
}

/// A keychain identity that cannot sign, as in an SSH session, leaves the update going with the staged home.
#[test]
fn a_failed_signature_with_a_keychain_identity_keeps_the_staged_home() {
    let temporary = TempDir::new();
    let (_, staged) = staged_app(&temporary);
    let mut tools = Tools::new(TWO_IDENTITIES, true);
    tools.sign(&staged, &Signing::Discover).unwrap();
    assert_eq!(tools.programs(), ["security", "PlistBuddy", "codesign"]);
    assert_eq!(read_text(staged.root.join("build.txt")), "new");
}

#[test]
fn the_identities_come_from_the_numbered_lines_once_each() {
    let printed = "Policy: Code Signing\n  Matching identities\n  \
        1) 78D992EA8C34F67A6E5FC4C8F03776B94A0F3E52 \"Apple Development: dev@example.com (46J77T9RW3)\"\n  \
        2) 3333333333333333333333333333333333333333 \"Old Cert\" (CSSMERR_TP_CERT_EXPIRED)\n     \
        2 identities found\n\n  Valid identities only\n  \
        1) 78D992EA8C34F67A6E5FC4C8F03776B94A0F3E52 \"Apple Development: dev@example.com (46J77T9RW3)\"\n     \
        1 valid identities found\n";
    assert_eq!(
        parse_identities(printed),
        [identity(APPLE_DEVELOPMENT, "Apple Development: dev@example.com (46J77T9RW3)")]
    );
}

#[test]
fn apple_development_comes_before_developer_id_and_a_self_signed_identity() {
    let identities = [
        identity(SELF_SIGNED, "JetBrains Dev"),
        identity(
            "2222222222222222222222222222222222222222",
            "Developer ID Application: Dev (46J77T9RW3)",
        ),
        identity(APPLE_DEVELOPMENT, "Apple Development: dev@example.com (46J77T9RW3)"),
    ];
    assert_eq!(choose_identity(&identities), Choice::One(&identities[2]));
    assert_eq!(choose_identity(&identities[..2]), Choice::One(&identities[1]));
    assert_eq!(choose_identity(&[]), Choice::None);
}

/// Two certificates of one name, such as one per Mac, have one designated requirement, so the lower hash signs.
#[test]
fn identities_of_one_name_take_the_lower_hash() {
    let identities = [
        identity(APPLE_DEVELOPMENT, "Apple Development: dev@example.com (46J77T9RW3)"),
        identity(
            "2222222222222222222222222222222222222222",
            "Apple Development: dev@example.com (46J77T9RW3)",
        ),
    ];
    assert_eq!(choose_identity(&identities), Choice::One(&identities[1]));
}
