// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The check of the entries of a signed archive against the archive that the signing service got.

use std::collections::HashMap;
use std::path::Path;

use anyhow::{Result, bail};
use ziparchive::{S_IFDIR, S_IFLNK, S_IFMT, ZipEntryLocation, list_zip_entries};

const EXECUTABLE_BITS: u32 = 0o111;
const PRODUCT_INFO_NAME: &str = "/product-info.json";

/// Fails when `signed` lacks a file of `unsigned`, or has it with another type, link target or executable permission.
///
/// The service changes the content of the binaries and adds the files of the signature. It must not change `product-info.json`.
pub(crate) fn check_signed(unsigned: &Path, signed: &Path) -> Result<()> {
    let signed_entries = list_zip_entries(signed)?;
    let by_name: HashMap<&str, &ZipEntryLocation> = signed_entries.iter().map(|entry| (entry.name.as_str(), entry)).collect();
    let problems: Vec<String> = list_zip_entries(unsigned)?
        .iter()
        .filter(|entry| entry.unix_mode & S_IFMT != S_IFDIR && !entry.name.ends_with('/'))
        .filter_map(|entry| {
            let difference = by_name
                .get(entry.name.as_str())
                .map_or(Some("is missing"), |signed| difference(entry, signed))?;
            Some(format!("{} {difference}", entry.name))
        })
        .collect();
    if problems.is_empty() {
        return Ok(());
    }
    bail!(
        "the signing service damaged {} files of the archive:\n{}",
        problems.len(),
        problems.join("\n")
    );
}

fn difference(unsigned: &ZipEntryLocation, signed: &ZipEntryLocation) -> Option<&'static str> {
    let is_link = unsigned.unix_mode & S_IFMT == S_IFLNK;
    if (signed.unix_mode & S_IFMT == S_IFLNK) != is_link {
        Some(if is_link { "is not a link" } else { "is a link" })
    } else if is_link && signed.crc32 != unsigned.crc32 {
        Some("has another link target")
    } else if !is_link && (signed.unix_mode & EXECUTABLE_BITS == 0) != (unsigned.unix_mode & EXECUTABLE_BITS == 0) {
        Some("has another executable permission")
    } else if unsigned.name.ends_with(PRODUCT_INFO_NAME) && signed.crc32 != unsigned.crc32 {
        Some("has another content")
    } else {
        None
    }
}
