// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `notary-client` notarizes macOS archives with the Notary API of Apple, and writes the logs of Apple:
//!
//! ```text
//! notary-client submit --credentials=<file> --out=<submission> <file>
//! notary-client wait --credentials=<file> --log-directory=<directory> <submission>...
//! notary-client --credentials=<file> --log=<file> <file>
//! ```
//!
//! `submit` uploads the archive to the storage of Apple and writes the identifier of the submission. `wait` needs only
//! that file and waits for the decision, so another build on a small agent can run it, and run it again. The form
//! without a command does both for one archive.
//!
//! The tool leaves the archive unchanged, because Apple keeps the ticket and `stapler` attaches it to a `.dmg`. A refused
//! archive is an error that states the log. No error states the key, the credentials of the upload or the signed link
//! of the log.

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
use crate::notarization::{Archive, Timing, submit, wait, wait_for_all};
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
        execute(&service, &arguments.command, &timing)
    });
    cli::exit_code(errors, result, 1)
}

fn execute(service: &Service, command: &Command, timing: &Timing<'_>) -> anyhow::Result<()> {
    match command {
        Command::Submit { archive, out } => submit(service, archive, timing)
            .and_then(|submission| submission.write(out))
            .with_context(|| archive.file.display().to_string()),
        Command::Wait {
            submissions,
            log_directory,
        } => wait_for_all(service, submissions, log_directory, timing),
        Command::SubmitAndWait { archive, log } => submit(service, archive, timing)
            .and_then(|submission| wait(service, &submission, log, timing))
            .with_context(|| archive.file.display().to_string()),
    }
}

#[derive(Debug)]
struct Arguments {
    credentials: PathBuf,
    command: Command,
}

#[derive(Debug)]
enum Command {
    Submit { archive: Archive, out: PathBuf },
    Wait { submissions: Vec<PathBuf>, log_directory: PathBuf },
    SubmitAndWait { archive: Archive, log: PathBuf },
}

fn parse(args: impl IntoIterator<Item = OsString>) -> anyhow::Result<Arguments> {
    let mut options = cli::parse(args)?;
    let credentials = PathBuf::from(options.require("--credentials")?);
    let positionals = options.positionals();
    let command = match positionals.split_first() {
        Some((command, files)) if command == "submit" => Command::Submit {
            out: PathBuf::from(options.require("--out")?),
            archive: archive(files)?,
        },
        Some((command, files)) if command == "wait" => {
            if files.is_empty() {
                bail!("expected the files of `notary-client submit`");
            }
            Command::Wait {
                log_directory: PathBuf::from(options.require("--log-directory")?),
                submissions: files.iter().map(PathBuf::from).collect(),
            }
        }
        _ => Command::SubmitAndWait {
            log: PathBuf::from(options.require("--log")?),
            archive: archive(&positionals)?,
        },
    };
    options.finish()?;
    Ok(Arguments { credentials, command })
}

fn archive(files: &[String]) -> anyhow::Result<Archive> {
    let [file] = files else {
        bail!("expected one file to notarize");
    };
    let file = PathBuf::from(file);
    let name = submission_name(&file)?;
    Ok(Archive { file, name })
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
