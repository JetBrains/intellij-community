// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The command line of the installer checks.

use std::ffi::OsString;
use std::fs;
use std::path::PathBuf;

use anyhow::{Context as _, Result, anyhow, bail};

use crate::{class_files, junk_files, native_signatures};

const USAGE: &str = "usage: dist-installer <command> [options]

  junk-files --dir=<dir> --out=<file>             check an installer home for junk files
  native-signatures --dir=<dir> --out=<file>      check the native files in the jars of an installer home for signatures
  check-class-files --dir=<dir> --rules=<file>... --out=<file>
                                                  check class files against version and path rules";

const JUNK_FILES_USAGE: &str = "usage: dist-installer junk-files --dir=<dir> --out=<file>

Fails when a path below a directory has the name __MACOSX or .DS_Store, in any case. It names each such path. It writes
the empty output file when the check passes.

  --dir=<dir>   the directory to check, such as an installer home
  --out=<file>  the empty file that the check writes when it passes";

const NATIVE_SIGNATURES_USAGE: &str = "usage: dist-installer native-signatures --dir=<dir> --out=<file>

Fails when an entry of a jar below a directory is a macOS or a Windows binary without a signature. It names each such
entry. It writes the empty output file when the check passes.

  --dir=<dir>   the directory to check, such as an installer home
  --out=<file>  the empty file that the check writes when it passes";

const CHECK_CLASS_FILES_USAGE: &str = "usage: dist-installer check-class-files --dir=<dir> --rules=<file>... --out=<file>

Checks class files in a directory, its jars, and nested jars against rule files. It names each problem and unmatched
version rule. It writes an empty output file when all checks pass.

  --dir=<dir>     the home of a distribution export, which the paths of the rules are relative to
  --rules=<file>  repeatable: a rule file of community/build/class-file-rules/ or build/class-file-rules/, read in order
  --out=<file>    the empty file that the check writes when it passes";

pub(crate) fn run(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut args = args.into_iter();
    let Some(command) = args.next() else {
        bail!("{USAGE}");
    };
    let command = command.to_string_lossy();
    if command == "--help" {
        println!("{USAGE}");
        return Ok(());
    }
    run_command(&command, args.collect())
}

pub(crate) fn run_command(command: &str, arguments: Vec<OsString>) -> Result<()> {
    match command {
        "junk-files" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                println!("{JUNK_FILES_USAGE}");
                return Ok(());
            }
            let dir = required(&mut options, "--dir", JUNK_FILES_USAGE)?;
            let out = required(&mut options, "--out", JUNK_FILES_USAGE)?;
            finish(options, JUNK_FILES_USAGE)?;
            junk_files::check(&dir)?;
            fs::write(&out, "").with_context(|| format!("cannot write {}", out.display()))?;
            Ok(())
        }
        "native-signatures" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                println!("{NATIVE_SIGNATURES_USAGE}");
                return Ok(());
            }
            let dir = required(&mut options, "--dir", NATIVE_SIGNATURES_USAGE)?;
            let out = required(&mut options, "--out", NATIVE_SIGNATURES_USAGE)?;
            finish(options, NATIVE_SIGNATURES_USAGE)?;
            native_signatures::check(&dir)?;
            fs::write(&out, "").with_context(|| format!("cannot write {}", out.display()))?;
            Ok(())
        }
        "check-class-files" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                println!("{CHECK_CLASS_FILES_USAGE}");
                return Ok(());
            }
            let dir = required(&mut options, "--dir", CHECK_CLASS_FILES_USAGE)?;
            let rules: Vec<PathBuf> = options.take_all("--rules")?.into_iter().map(PathBuf::from).collect();
            let out = required(&mut options, "--out", CHECK_CLASS_FILES_USAGE)?;
            finish(options, CHECK_CLASS_FILES_USAGE)?;
            if rules.is_empty() {
                bail!("--rules is required\n{CHECK_CLASS_FILES_USAGE}");
            }
            class_files::check(&class_files::read_rules(&rules)?, &dir)?;
            fs::write(&out, "").with_context(|| format!("cannot write {}", out.display()))?;
            Ok(())
        }
        _ => bail!("unknown command '{command}'\n{USAGE}"),
    }
}

fn required(options: &mut cli::Options, name: &str, usage: &str) -> Result<PathBuf> {
    let value = options.require(name).map_err(|error| anyhow!("{error:#}\n{usage}"))?;
    Ok(PathBuf::from(value))
}

fn finish(options: cli::Options, usage: &str) -> Result<()> {
    options.finish().map_err(|error| anyhow!("{error:#}\n{usage}"))
}
