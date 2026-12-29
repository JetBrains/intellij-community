// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The installer validation checks for distribution exports and JPS homes.

mod archive_signatures;
mod check_archive;
mod class_files;
mod commands;
mod cross_platform_zip;
mod installer_jars;
mod jar_checksums;
mod jar_rewrite;
mod junk_files;
mod native_signatures;
mod overlay_cache;
mod plugin_versions;
mod primitives;
mod resolved_layout;
mod runtime_layout;
mod searchable_options;

use std::ffi::OsString;
use std::io::Write;
use std::process::ExitCode;

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    run_with_output(args, &mut std::io::stdout(), errors)
}

pub(crate) fn run_with_output(args: impl IntoIterator<Item = OsString>, output: &mut dyn Write, errors: &mut dyn Write) -> u8 {
    match commands::run(args, output) {
        Ok(commands::Outcome::Passed) => 0,
        Ok(commands::Outcome::Failed) => 1,
        Err(error) => {
            cli::report(errors, &error);
            1
        }
    }
}

#[cfg(test)]
mod tests;
