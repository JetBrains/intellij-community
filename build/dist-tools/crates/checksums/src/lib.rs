// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The SHA-256 and SHA-1 checksums that a software bill of materials states for a file, and the table of the jar
//! checksums of a distribution. `dist-installer jar-checksums` writes the table, and `sbom` reads it.

mod sha1;

use std::collections::BTreeMap;
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::Read as _;
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use serde::{Deserialize, Serialize};
use sha2::{Digest as _, Sha256};

use crate::sha1::Sha1;

const JAR_CHECKSUMS_VERSION: u32 = 1;
const BUFFER_SIZE: usize = 256 * 1024;

/// The checksums of one file, as lowercase hex digits.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Checksums {
    pub sha256: String,
    pub sha1: String,
}

impl Checksums {
    /// Computes both checksums in one read of the file.
    pub fn of_file(path: &Path) -> Result<Self> {
        let mut file = File::open(path).with_context(|| format!("cannot open {}", path.display()))?;
        let mut buffer = vec![0_u8; BUFFER_SIZE];
        let mut sha256 = Sha256::new();
        let mut sha1 = Sha1::new();
        loop {
            let read = file.read(&mut buffer).with_context(|| format!("cannot read {}", path.display()))?;
            if read == 0 {
                break;
            }
            sha256.update(&buffer[..read]);
            sha1.update(&buffer[..read]);
        }
        Ok(Self {
            sha256: hex_lower(&sha256.finalize()),
            sha1: hex_lower(&sha1.finalize()),
        })
    }

    /// Refuses a checksum with a wrong length or with a character that is no lowercase hex digit.
    pub fn validate(&self) -> Result<()> {
        for (name, value, length) in [("SHA-256", &self.sha256, 64), ("SHA-1", &self.sha1, 40)] {
            if value.len() != length || !value.bytes().all(|byte| matches!(byte, b'0'..=b'9' | b'a'..=b'f')) {
                bail!("{value:?} is not a {name} checksum");
            }
        }
        Ok(())
    }
}

/// The checksums of the jars of a distribution, by the path of a jar relative to the home.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct JarChecksums {
    version: u32,
    pub jars: BTreeMap<String, Checksums>,
}

impl JarChecksums {
    pub const fn new(jars: BTreeMap<String, Checksums>) -> Self {
        Self {
            version: JAR_CHECKSUMS_VERSION,
            jars,
        }
    }

    /// Reads the table. It refuses another version of the format and an invalid checksum.
    pub fn read(path: &Path) -> Result<Self> {
        let text = fs::read_to_string(path).with_context(|| format!("cannot read {}", path.display()))?;
        let table: Self = serde_json::from_str(&text).with_context(|| format!("{} is not a jar checksums table", path.display()))?;
        if table.version != JAR_CHECKSUMS_VERSION {
            bail!("{} has the unsupported version {}", path.display(), table.version);
        }
        for (jar, checksums) in &table.jars {
            checksums.validate().with_context(|| format!("{}: {jar}", path.display()))?;
        }
        Ok(table)
    }
}

/// The SHA-1 of `bytes`, as lowercase hex digits.
pub fn sha1_hex(bytes: &[u8]) -> String {
    let mut sha1 = Sha1::new();
    sha1.update(bytes);
    hex_lower(&sha1.finalize())
}

fn hex_lower(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        let _ = write!(out, "{byte:02x}");
    }
    out
}

#[cfg(test)]
mod tests;
