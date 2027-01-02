// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `archive-signer` signs one archive with the signing client, and writes the signed archive to `--out`:
//!
//! ```text
//! archive-signer --client=<file> --credentials=<file> --content-type=<type> [--extension=<name>=<value>]... \
//!   [--file-extension=<name>=<file>]... --out=<file> <file>
//! ```
//!
//! The service signs the application inside the archive, as `codesign` does. `--file-extension` states the content of a
//! file, such as the entitlements. The service gets the archive under the file name of `--out`. The `codesign` crate
//! runs the client and retries a transient failure.
//!
//! The service writes the archive again, so the tool then checks that the signed archive still has each file of the
//! application, see [`entries`].
//!
//! With `--extension=gpg-key-identity=<key>`, the service makes a detached GPG signature of a file of any type. The tool
//! then writes the signature to `--out`, and it checks that the answer is a signature.

mod entries;

use std::ffi::OsString;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, bail};
use base64::Engine as _;
use base64::prelude::BASE64_STANDARD;
use codesign::{ClientOptions, Credentials, GPG_KEY_IDENTITY, SignFileRequest, reset_directory, sign_file};
use flate2::Compression;
use flate2::write::GzEncoder;

fn main() -> ExitCode {
    cli::main(run)
}

/// Runs the tool and returns the exit code: 1 for every error. A run that succeeds writes nothing to the output streams.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    let result = parse(args).and_then(|arguments| sign(&arguments).with_context(|| arguments.file.display().to_string()));
    cli::exit_code(errors, result, 1)
}

#[derive(Debug)]
struct Arguments {
    client: PathBuf,
    credentials: PathBuf,
    options: ClientOptions,
    out: PathBuf,
    file: PathBuf,
}

fn parse(args: impl IntoIterator<Item = OsString>) -> Result<Arguments> {
    let mut options = cli::parse(args)?;
    let client = PathBuf::from(options.require("--client")?);
    let credentials = PathBuf::from(options.require("--credentials")?);
    let content_type = options.require("--content-type")?;
    let mut extensions = Vec::new();
    for raw in options.take_all("--extension")? {
        extensions.push(ClientOptions::parse_extension(&raw)?);
    }
    for raw in options.take_all("--file-extension")? {
        let (name, path) = ClientOptions::parse_extension(&raw)?;
        extensions.push((name, encode_file(Path::new(&path))?));
    }
    let out = PathBuf::from(options.require("--out")?);
    let mut files = options.positionals();
    options.finish()?;
    let (Some(file), true) = (files.pop(), files.is_empty()) else {
        bail!("expected one file to sign");
    };
    Ok(Arguments {
        client,
        credentials,
        options: ClientOptions { content_type, extensions },
        out,
        file: PathBuf::from(file),
    })
}

/// The Base64 text of the gzip bytes of the file, which is the form of a file extension in the signing service.
fn encode_file(path: &Path) -> Result<String> {
    let content = fs::read(path).with_context(|| format!("cannot read {}", path.display()))?;
    let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
    encoder.write_all(&content)?;
    Ok(BASE64_STANDARD.encode(encoder.finish()?))
}

fn sign(arguments: &Arguments) -> Result<()> {
    let credentials = Credentials::read(&arguments.credentials)?;
    let Some(name) = arguments.out.file_name() else {
        bail!("--out has no file name: {}", arguments.out.display());
    };
    // Beside the output, so the signed archive moves to it without a copy.
    let mut work_name = name.to_owned();
    work_name.push(".work");
    let work_dir = arguments.out.with_file_name(work_name);
    reset_directory(&work_dir)?;
    let result = sign_in(arguments, &credentials, &work_dir, &work_dir.join(name));
    let cleaned = fs::remove_dir_all(&work_dir).with_context(|| format!("cannot remove {}", work_dir.display()));
    result.and(cleaned)
}

fn sign_in(arguments: &Arguments, credentials: &Credentials, work_dir: &Path, staged: &Path) -> Result<()> {
    // An archive has gigabytes, so a copy is only for a volume that has no hard links.
    if fs::hard_link(&arguments.file, staged).is_err() {
        fs::copy(&arguments.file, staged).context("cannot read the file to sign")?;
    }
    let signed = sign_file(&SignFileRequest {
        client: &arguments.client,
        options: &arguments.options,
        credentials: Some(credentials),
        work_dir,
        file: staged,
    })?;
    if arguments.options.extensions.iter().any(|(name, _)| name == GPG_KEY_IDENTITY) {
        check_signature(&signed)?;
    } else {
        entries::check_signed(&arguments.file, &signed)?;
    }
    fs::rename(&signed, &arguments.out).with_context(|| format!("cannot write {}", arguments.out.display()))
}

/// Checks that the file starts with a signature packet of `OpenPGP`, whose tag is 2, see RFC 9580, section 4.2.
fn check_signature(path: &Path) -> Result<()> {
    let content = fs::read(path).with_context(|| format!("cannot read {}", path.display()))?;
    match content.first() {
        Some(0x88..=0x8b | 0xc2) => Ok(()),
        _ => bail!("the signing service returned no GPG signature"),
    }
}

#[cfg(test)]
mod tests;
