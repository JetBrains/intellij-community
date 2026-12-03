// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `.ico` file of a launcher and the group icon resource that `IconResourceInjector.updateGroupIcon` writes from it.

use anyhow::bail;

use super::{u16_at, u32_at};

/// The size of the header of an `.ico` file and of a group icon resource: `idReserved`, `idType`, `idCount`.
const HEADER_SIZE: usize = 6;

/// The size of one entry of an `.ico` file: the twelve bytes of [`IconImage::entry`], then `dwImageOffset`.
const FILE_ENTRY_SIZE: usize = 16;

/// One image of an `.ico` file.
pub(super) struct IconImage {
    /// `bWidth`, `bHeight`, `bColorCount`, `bReserved`, `wPlanes`, `wBitCount` and `dwBytesInRes`, as the file states them.
    entry: [u8; 12],
    /// The image bytes, `dwBytesInRes` bytes at `dwImageOffset`.
    pub(super) bytes: Vec<u8>,
}

/// An `.ico` file: its header and its images, in the order of its entries.
pub(super) struct IconFile {
    /// `idReserved` and `idType`, which the group icon resource copies.
    reserved_and_type: [u8; 4],
    pub(super) images: Vec<IconImage>,
}

/// Reads an `.ico` file as `IconFile.read` does.
///
/// `IconFile.read` reads the images in the order of the entries and cannot seek back. So the tool refuses an image that
/// starts before the end of the entries or of the image before it.
pub(super) fn parse_icon(data: &[u8]) -> anyhow::Result<IconFile> {
    if data.len() < HEADER_SIZE {
        bail!("the icon file has {} bytes, fewer than its header", data.len());
    }
    let count = usize::from(u16_at(data, 4)?);
    let mut position = HEADER_SIZE + count * FILE_ENTRY_SIZE;
    if data.len() < position {
        bail!("the icon file states {count} images, but has {} bytes", data.len());
    }
    let mut images = Vec::with_capacity(count);
    for index in 0..count {
        let entry_offset = HEADER_SIZE + index * FILE_ENTRY_SIZE;
        let entry: [u8; 12] = data[entry_offset..entry_offset + 12].try_into()?;
        let size = usize::try_from(u32_at(data, entry_offset + 8)?)?;
        let offset = usize::try_from(u32_at(data, entry_offset + 12)?)?;
        if offset < position {
            bail!("the image {index} of the icon file starts at {offset:#x}, before the end {position:#x} of the data before it");
        }
        let Some(bytes) = data.get(offset..offset + size) else {
            bail!("the image {index} of the icon file ends past the end of the file");
        };
        images.push(IconImage {
            entry,
            bytes: bytes.to_vec(),
        });
        position = offset + size;
    }
    Ok(IconFile {
        reserved_and_type: data[..4].try_into()?,
        images,
    })
}

/// The group icon resource of `file`: the header, then one entry per image with the identifier `index + 1`.
pub(super) fn group_icon(file: &IconFile) -> anyhow::Result<Vec<u8>> {
    let count = u16::try_from(file.images.len())?;
    let mut bytes = Vec::with_capacity(HEADER_SIZE + file.images.len() * 14);
    bytes.extend_from_slice(&file.reserved_and_type);
    bytes.extend_from_slice(&count.to_le_bytes());
    for (index, image) in (1u16..).zip(&file.images) {
        bytes.extend_from_slice(&image.entry);
        bytes.extend_from_slice(&index.to_le_bytes());
    }
    Ok(bytes)
}
