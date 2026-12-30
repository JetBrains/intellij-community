// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `notary-client` notarizes one macOS archive with the Notary API of Apple, and writes the log of Apple:
//!
//! ```text
//! notary-client --credentials=<file> --log=<file> <file>
//! ```
//!
//! The tool submits the archive, uploads it to the storage of Apple and waits for the decision. It leaves the archive
//! unchanged, because Apple keeps the ticket and `stapler` attaches it to a `.dmg`. A refused archive is an error that
//! states the log. No error states the key, the credentials of the upload or the signed link of the log.

mod api_key;
mod notarization;
mod service;
mod storage;
#[cfg(test)]
mod test_support;

use std::ffi::OsString;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;
use std::time::Duration;

use anyhow::{Context as _, bail};

use crate::api_key::ApiKey;
use crate::notarization::{Submission, Timing, notarize};
use crate::service::Service;

const SERVER_URL: &str = "https://appstoreconnect.apple.com";

/// The time from the end of the upload to the last poll. Apple usually answers in about an hour.
const MAX_WAIT: Duration = Duration::from_hours(5);
const POLL_PERIOD: Duration = Duration::from_mins(1);

fn main() -> ExitCode {
    cli::main(run)
}

/// Runs the tool and returns the exit code: 1 for every error. A run that succeeds writes nothing to the output streams.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    let result = parse(args).and_then(|arguments| {
        let service = Service::new(SERVER_URL, None, ApiKey::read(&arguments.credentials)?);
        let timing = Timing {
            max_wait: MAX_WAIT,
            poll_period: POLL_PERIOD,
            sleep: &std::thread::sleep,
        };
        notarize(&service, &arguments.submission, &timing).with_context(|| arguments.submission.file.display().to_string())
    });
    cli::exit_code(errors, result, 1)
}

#[derive(Debug)]
struct Arguments {
    credentials: PathBuf,
    submission: Submission,
}

fn parse(args: impl IntoIterator<Item = OsString>) -> anyhow::Result<Arguments> {
    let mut options = cli::parse(args)?;
    let credentials = PathBuf::from(options.require("--credentials")?);
    let log = PathBuf::from(options.require("--log")?);
    let mut files = options.positionals();
    options.finish()?;
    let (Some(file), true) = (files.pop(), files.is_empty()) else {
        bail!("expected one file to notarize");
    };
    let file = PathBuf::from(file);
    let name = submission_name(&file)?;
    Ok(Arguments {
        credentials,
        submission: Submission { file, name, log },
    })
}

/// The name that Apple shows for the submission. Apple accepts only a few file types, so a `.sit` file, which is a zip
/// archive, gets the name of one.
fn submission_name(file: &Path) -> anyhow::Result<String> {
    let (Some(stem), Some("sit" | "zip")) = (
        file.file_stem().and_then(|stem| stem.to_str()),
        file.extension().and_then(|extension| extension.to_str()),
    ) else {
        bail!("only a .sit or a .zip file can be notarized: {}", file.display());
    };
    Ok(format!("{stem}.zip"))
}

#[cfg(test)]
mod tests;
