// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The payload of an RPM package: an XZ stream of a `newc` CPIO archive after the headers. `unrpmFiles` of
//! `RpmPackageUtil.kt` reads it the same way: the payload starts at the first XZ magic of the file.

use std::io::Read;

use anyhow::{Context, bail};

/// The magic bytes of an XZ stream.
const XZ_MAGIC: [u8; 6] = [0xFD, b'7', b'z', b'X', b'Z', 0x00];

/// The file type bits of a CPIO mode.
const TYPE_MASK: u32 = 0o170_000;
const TYPE_DIRECTORY: u32 = 0o040_000;
const TYPE_SYMLINK: u32 = 0o120_000;

/// One entry of the payload that is no directory: its path without the leading `./`, and its bytes.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct PayloadEntry {
    pub path: String,
    pub symlink: bool,
    pub data: Vec<u8>,
}

/// Reads the entries of the payload of the package `rpm`, in archive order. Directories are left out.
pub(crate) fn payload_entries(rpm: &[u8]) -> anyhow::Result<Vec<PayloadEntry>> {
    let Some(start) = rpm.windows(XZ_MAGIC.len()).position(|window| window == XZ_MAGIC) else {
        bail!("the package has no XZ payload");
    };
    let mut cpio = Vec::new();
    lzma_rust2::XzReader::new(&rpm[start..], false)
        .read_to_end(&mut cpio)
        .context("cannot decompress the XZ payload")?;
    cpio_entries(&cpio)
}

/// Reads a `newc` CPIO archive up to its trailer.
pub(crate) fn cpio_entries(archive: &[u8]) -> anyhow::Result<Vec<PayloadEntry>> {
    let mut entries = Vec::new();
    let mut offset = 0;
    loop {
        let header = archive.get(offset..offset + 110).context("the CPIO archive ends inside a header")?;
        let magic = &header[..6];
        if magic != b"070701" && magic != b"070702" {
            bail!("unsupported CPIO header at {offset}: {:?}", String::from_utf8_lossy(magic));
        }
        let field = |index: usize| -> anyhow::Result<u32> {
            let text = std::str::from_utf8(&header[6 + index * 8..14 + index * 8])?;
            u32::from_str_radix(text, 16).with_context(|| format!("invalid CPIO header field {text:?}"))
        };
        let mode = field(1)?;
        let file_size = field(6)? as usize;
        let name_size = field(11)? as usize;
        let name_start = offset + 110;
        let name_bytes = archive
            .get(name_start..name_start + name_size)
            .context("the CPIO archive ends inside a name")?;
        let name = std::str::from_utf8(name_bytes.strip_suffix(&[0]).context("a CPIO name has no NUL")?)?.to_owned();
        let data_start = align4(name_start + name_size);
        let data = archive
            .get(data_start..data_start + file_size)
            .context("the CPIO archive ends inside the data of an entry")?;
        offset = align4(data_start + file_size);
        if name == "TRAILER!!!" {
            return Ok(entries);
        }
        if mode & TYPE_MASK == TYPE_DIRECTORY {
            continue;
        }
        let Some(path) = name.strip_prefix("./") else {
            bail!("the CPIO entry {name} does not start with ./");
        };
        entries.push(PayloadEntry {
            path: path.to_owned(),
            symlink: mode & TYPE_MASK == TYPE_SYMLINK,
            data: data.to_vec(),
        });
    }
}

const fn align4(offset: usize) -> usize {
    (offset + 3) & !3
}

#[cfg(test)]
mod tests;
