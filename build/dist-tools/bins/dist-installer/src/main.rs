// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The installer validation checks for distribution exports and JPS homes.

mod class_files;
mod commands;
mod junk_files;
mod native_signatures;

use std::ffi::OsString;
use std::io::Write;
use std::process::ExitCode;

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, commands::run(args), 1)
}

#[cfg(test)]
mod tests;
