// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `codesign-client` signs one file with the JetBrains signing service, and writes the signed file under its own name:
//!
//! ```text
//! codesign-client -log-format=text -signed-files-dir=<dir> [-server-url=<url>] -denoted-content-type=<type> \
//!   [-extensions=<name>=<value>,...] <file>
//! ```
//!
//! The options are the subset of the public client of the service that the `codesign` crate passes. An option has one
//! or two leading dashes. The tool refuses every other option of the public client. The environment variables
//! `SERVICE_ACCOUNT_NAME` and `SERVICE_ACCOUNT_TOKEN` hold the account. No error states the token or the signed link.
//!
//! The `codesign` crate reads the error text to select the errors that it retries. So an error that a later run can
//! clear states `service unavailable`.

mod service;
mod signing;
#[cfg(test)]
mod test_support;

use std::ffi::OsString;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;
use std::time::Duration;

use anyhow::{Context as _, bail};

use crate::service::{Account, Service};
use crate::signing::{Timing, UploadRequest, sign};

const DEFAULT_SERVER_URL: &str = "https://codesign.labs.jb.gg";
const ACCOUNT_NAME: &str = "SERVICE_ACCOUNT_NAME";
const ACCOUNT_TOKEN: &str = "SERVICE_ACCOUNT_TOKEN";

/// The time from the upload to the last poll. The service drops a task that is older.
const MAX_WAIT: Duration = Duration::from_mins(30);

fn main() -> ExitCode {
    cli::main(run)
}

/// Runs the tool and returns the exit code: 1 for every error. A run that succeeds writes nothing to the output streams.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    let account = |name: &str| std::env::var(name).ok().filter(|value| !value.is_empty());
    let timing = Timing {
        max_wait: MAX_WAIT,
        sleep: &std::thread::sleep,
    };
    let result = parse(args).and_then(|arguments| {
        let account = Account {
            name: account(ACCOUNT_NAME).with_context(|| format!("{ACCOUNT_NAME} is not set"))?,
            token: account(ACCOUNT_TOKEN).with_context(|| format!("{ACCOUNT_TOKEN} is not set"))?,
        };
        let mut service = Service::new(&arguments.server_url, account);
        sign(&mut service, &arguments.upload, &arguments.signed_files_dir, &timing)
            .with_context(|| arguments.upload.file.display().to_string())
    });
    cli::exit_code(errors, result, 1)
}

#[derive(Debug)]
struct Arguments {
    server_url: String,
    signed_files_dir: PathBuf,
    upload: UploadRequest,
}

fn parse(args: impl IntoIterator<Item = OsString>) -> anyhow::Result<Arguments> {
    let mut options = cli::parse(args.into_iter().map(double_dash))?;
    if let Some(format) = options.take("--log-format")?
        && format != "text"
    {
        bail!("--log-format={format} is not supported, only `text` is");
    }
    let server_url = options.take("--server-url")?.unwrap_or_else(|| DEFAULT_SERVER_URL.to_owned());
    if !server_url.starts_with("https://") && !server_url.starts_with("http://") {
        bail!("--server-url={server_url} is not an HTTP URL");
    }
    let signed_files_dir = PathBuf::from(options.require("--signed-files-dir")?);
    let content_type = options.require("--denoted-content-type")?;
    let extensions = parse_extensions(&options.take("--extensions")?.unwrap_or_default())?;
    let mut files = options.positionals();
    options.finish()?;
    let (Some(file), true) = (files.pop(), files.is_empty()) else {
        bail!("expected one file to sign");
    };
    let file = PathBuf::from(file);
    let name = file_name(&file)?;
    Ok(Arguments {
        server_url: server_url.trim_end_matches('/').to_owned(),
        signed_files_dir,
        upload: UploadRequest {
            file,
            name,
            content_type,
            extensions,
        },
    })
}

/// Gives an option of the public client, `-name=value`, the form that the `cli` crate reads.
fn double_dash(argument: OsString) -> OsString {
    match argument.to_str() {
        Some(text) if text.starts_with('-') && !text.starts_with("--") => format!("-{text}").into(),
        _ => argument,
    }
}

/// Reads `name=value,name=value`. A value can hold `=`, as Base64 text does, and it cannot hold a comma.
fn parse_extensions(text: &str) -> anyhow::Result<Vec<(String, String)>> {
    let entries = text.split(',').filter(|_| !text.is_empty());
    entries
        .map(|entry| match entry.split_once('=') {
            Some((name, value)) if !name.is_empty() && !value.is_empty() => Ok((name.to_owned(), value.to_owned())),
            _ => bail!("expected name=value in --extensions, got {entry:?}"),
        })
        .collect()
}

fn file_name(file: &Path) -> anyhow::Result<String> {
    let name = file.file_name().and_then(|name| name.to_str());
    name.map(str::to_owned)
        .with_context(|| format!("the path has no file name: {}", file.display()))
}

#[cfg(test)]
mod tests;
