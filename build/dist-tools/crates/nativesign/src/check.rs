// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The check of the signed outputs: every file that a signing client signed carries a signature of the pinned
//! certificate. A signable file that the run kept, because it came with a signature, carries a signature.
//!
//! The signing service holds the certificate, so a new certificate changes no input of a signing action. The pins in
//! the signing options key the signing actions, and this check, which no cache keeps, fails a build whose files carry
//! another certificate. The error names the pin to change.

use std::collections::HashSet;
use std::fs::{self, File};
use std::io::Read as _;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, bail};
use nativesig::State;

use crate::options::SignOptions;

/// Checks each signable file of each tree, `.tar` archive or `.zip` overlay of `signed`, and writes each checked file into `stamp`.
///
/// Each output comes with the list of the files that its run signed, see [`crate::signing::sign`]. A listed file must
/// carry a signature of the pin of the options file `options`, and the stamp names the fingerprint. Each other signable
/// file must carry a signature of any signer, because the run keeps a file with a signature, and the stamp marks it as
/// kept.
pub fn check(options: &Path, signed: &[(PathBuf, PathBuf)], stamp: &Path) -> anyhow::Result<()> {
    let options = SignOptions::read(options)?;
    let mut checked = String::new();
    let mut failures = Vec::new();
    let mut properties = Vec::new();
    for (output, list) in signed {
        let text = fs::read_to_string(list).with_context(|| list.display().to_string())?;
        let mut listed: HashSet<&str> = text.lines().collect();
        for (relative_path, data) in files(output)? {
            let shown = format!("{}/{relative_path}", output.display());
            let name = relative_path.rsplit('/').next().unwrap_or(&relative_path);
            let Some(kind) = nativesig::candidate_kind(name, &data).with_context(|| shown.clone())? else {
                continue;
            };
            let pin = &options.profile(kind).certificate;
            let State::Signed(signatures) = nativesig::state(kind, &data).with_context(|| shown.clone())? else {
                failures.push(format!("{shown}: no signature"));
                continue;
            };
            if !listed.remove(relative_path.as_str()) {
                checked.push_str(&format!("{shown} kept\n"));
                continue;
            }
            for cms in signatures {
                let fingerprint = nativesig::signer_fingerprint(&cms).with_context(|| shown.clone())?;
                if fingerprint == pin.fingerprint {
                    checked.push_str(&format!("{shown} {fingerprint}\n"));
                } else {
                    failures.push(format!(
                        "{shown}: the signer certificate is {fingerprint}, and {} pins {}",
                        pin.property, pin.fingerprint
                    ));
                    if !properties.contains(&pin.property) {
                        properties.push(pin.property.clone());
                    }
                }
            }
        }
        let mut missing: Vec<&str> = listed.into_iter().collect();
        missing.sort_unstable();
        for path in missing {
            failures.push(format!(
                "{}/{path}: listed in {}, but the output holds no signable file of the path",
                output.display(),
                list.display()
            ));
        }
    }
    if !failures.is_empty() {
        let advice = if properties.is_empty() {
            String::new()
        } else {
            format!(
                "\nWhen the signing service signs with a new certificate, set {} to the fingerprint of the new certificate.",
                properties.join(" and ")
            )
        };
        bail!(
            "the signatures of the native files differ from the pins:\n{}{advice}",
            failures.join("\n")
        );
    }
    fs::write(stamp, checked).with_context(|| stamp.display().to_string())
}

/// The regular files of a tree, of a `.tar` archive or of a `.zip` overlay, each with its slash path, in path order.
fn files(output: &Path) -> anyhow::Result<Vec<(String, Vec<u8>)>> {
    let mut files = Vec::new();
    if output.is_dir() {
        collect_tree(output, "", &mut files)?;
    } else if output.extension().is_some_and(|extension| extension == "zip") {
        let jar = jarpack::Jar::open(output)?;
        for entry in jar.entries() {
            let data = jar.data(&entry).with_context(|| output.display().to_string())?;
            files.push((entry.name.to_owned(), data.into_owned()));
        }
    } else if output.extension().is_some_and(|extension| extension.eq_ignore_ascii_case("exe")) {
        let name = output
            .file_name()
            .and_then(|name| name.to_str())
            .unwrap_or("installer.exe")
            .to_owned();
        let data = fs::read(output).with_context(|| output.display().to_string())?;
        files.push((name, data));
    } else {
        let at_output = || output.display().to_string();
        let mut archive = tar::Archive::new(File::open(output).with_context(at_output)?);
        for entry in archive.entries().with_context(at_output)? {
            let mut entry = entry.with_context(at_output)?;
            if !entry.header().entry_type().is_file() {
                continue;
            }
            let path = entry.path().with_context(at_output)?.to_string_lossy().into_owned();
            let mut data = Vec::new();
            entry.read_to_end(&mut data).with_context(at_output)?;
            files.push((path, data));
        }
    }
    files.sort_by(|first, second| first.0.cmp(&second.0));
    Ok(files)
}

fn collect_tree(directory: &Path, prefix: &str, files: &mut Vec<(String, Vec<u8>)>) -> anyhow::Result<()> {
    let at_directory = || directory.display().to_string();
    for entry in fs::read_dir(directory).with_context(at_directory)? {
        let entry = entry.with_context(at_directory)?;
        let name = entry.file_name().to_string_lossy().into_owned();
        let path = entry.path();
        let relative_path = if prefix.is_empty() { name } else { format!("{prefix}/{name}") };
        if path.is_dir() {
            collect_tree(&path, &relative_path, files)?;
        } else {
            let data = fs::read(&path).with_context(|| path.display().to_string())?;
            files.push((relative_path, data));
        }
    }
    Ok(())
}
