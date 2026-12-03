// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The libraries that an ELF shared object needs, and the load order of a set of libraries, as `ElfHelper.kt` derives
//! them. The supported subset is a 64-bit little-endian object, as every package of the tree has.

use std::collections::{BTreeMap, HashSet};

use anyhow::{Context, bail};

const SHT_PROGBITS: u32 = 1;
const SHT_DYNSYM: u32 = 11;
const SHT_DYNAMIC: u32 = 6;
const DT_NULL: u64 = 0;
const DT_NEEDED: u64 = 1;
const STT_FUNC: u8 = 2;
const STT_GNU_IFUNC: u8 = 10;
const STB_GLOBAL: u8 = 1;
const STB_WEAK: u8 = 2;

/// One section header: the fields that the reader needs.
struct Section {
    kind: u32,
    offset: usize,
    size: usize,
    link: usize,
    entry_size: usize,
}

/// Reads the `DT_NEEDED` names of the shared object `bytes`, in their order, each name once.
///
/// It also checks each exported function of the dynamic symbol table, as `ElfHelper.readLibrary` does: the section of
/// the symbol must be a `PROGBITS` section.
pub(crate) fn needed_libraries(name: &str, bytes: &[u8]) -> anyhow::Result<Vec<String>> {
    if bytes.get(..4) != Some(b"\x7fELF") {
        bail!("{name} is not an ELF file");
    }
    if bytes[4] != 2 || bytes[5] != 1 {
        bail!("{name} is not a 64-bit little-endian ELF file");
    }
    let section_offset = read_offset(bytes, 0x28)?;
    let section_entry_size = usize::from(read_u16(bytes, 0x3A)?);
    let section_count = usize::from(read_u16(bytes, 0x3C)?);
    let sections = (0..section_count)
        .map(|index| {
            let base = section_offset + index * section_entry_size;
            Ok(Section {
                kind: read_u32(bytes, base + 4)?,
                offset: read_offset(bytes, base + 0x18)?,
                size: read_offset(bytes, base + 0x20)?,
                link: read_u32(bytes, base + 0x28)? as usize,
                entry_size: read_offset(bytes, base + 0x38)?,
            })
        })
        .collect::<anyhow::Result<Vec<_>>>()
        .with_context(|| format!("cannot read the section headers of {name}"))?;

    if let Some(symbols) = sections.iter().find(|section| section.kind == SHT_DYNSYM) {
        for index in 0..symbols.size / symbols.entry_size.max(1) {
            let base = symbols.offset + index * symbols.entry_size;
            let info = *bytes.get(base + 4).context("a symbol lies outside the file")?;
            let (kind, binding) = (info & 0xF, info >> 4);
            let section_index = usize::from(read_u16(bytes, base + 6)?);
            if (kind == STT_FUNC || kind == STT_GNU_IFUNC) && (binding == STB_GLOBAL || binding == STB_WEAK) && section_index != 0 {
                let section = sections
                    .get(section_index)
                    .with_context(|| format!("{name} names the section {section_index}"))?;
                if section.kind != SHT_PROGBITS {
                    bail!("Unhandled symbol section type {} in {name}", section.kind);
                }
            }
        }
    }

    let mut needed = Vec::new();
    let mut seen = HashSet::new();
    let Some(dynamic) = sections.iter().find(|section| section.kind == SHT_DYNAMIC) else {
        return Ok(needed);
    };
    let strings = sections.get(dynamic.link).context("the dynamic section links no string table")?;
    for index in 0..dynamic.size / 16 {
        let base = dynamic.offset + index * 16;
        let tag = read_u64(bytes, base)?;
        if tag == DT_NULL {
            break;
        }
        if tag == DT_NEEDED {
            let start = strings.offset + read_offset(bytes, base + 8)?;
            let end = bytes[start..]
                .iter()
                .position(|&byte| byte == 0)
                .context("a needed name has no NUL")?
                + start;
            let library = std::str::from_utf8(&bytes[start..end])?.to_owned();
            if seen.insert(library.clone()) {
                needed.push(library);
            }
        }
    }
    Ok(needed)
}

/// The load order of `libraries`, which maps each name to the names that it needs: each library comes after the
/// libraries of the set that it needs, as `ElfHelper.topSortLibs` orders them. The walk starts at the libraries in name
/// order and visits the needed libraries in their order. A cycle fails.
pub(crate) fn load_order(libraries: &BTreeMap<String, Vec<String>>) -> anyhow::Result<Vec<String>> {
    fn visit<'a>(
        name: &'a str,
        libraries: &'a BTreeMap<String, Vec<String>>,
        path: &mut Vec<&'a str>,
        loaded: &mut HashSet<&'a str>,
        result: &mut Vec<String>,
    ) -> anyhow::Result<()> {
        if loaded.contains(name) {
            return Ok(());
        }
        if path.contains(&name) {
            bail!("Cycle detected in library dependencies: {}->{name}", path.join("->"));
        }
        path.push(name);
        for needed in &libraries[name] {
            if let Some((provided, _)) = libraries.get_key_value(needed)
                && !loaded.contains(provided.as_str())
            {
                visit(provided, libraries, path, loaded, result)?;
            }
        }
        path.pop();
        loaded.insert(name);
        result.push(name.to_owned());
        Ok(())
    }

    let mut loaded = HashSet::new();
    let mut result = Vec::with_capacity(libraries.len());
    for name in libraries.keys() {
        visit(name, libraries, &mut Vec::new(), &mut loaded, &mut result)?;
    }
    Ok(result)
}

fn read_u16(bytes: &[u8], offset: usize) -> anyhow::Result<u16> {
    Ok(u16::from_le_bytes(
        bytes.get(offset..offset + 2).context("a field lies outside the file")?.try_into()?,
    ))
}

fn read_u32(bytes: &[u8], offset: usize) -> anyhow::Result<u32> {
    Ok(u32::from_le_bytes(
        bytes.get(offset..offset + 4).context("a field lies outside the file")?.try_into()?,
    ))
}

/// A 64-bit offset or size of the file as a `usize`.
fn read_offset(bytes: &[u8], offset: usize) -> anyhow::Result<usize> {
    Ok(usize::try_from(read_u64(bytes, offset)?)?)
}

fn read_u64(bytes: &[u8], offset: usize) -> anyhow::Result<u64> {
    Ok(u64::from_le_bytes(
        bytes.get(offset..offset + 8).context("a field lies outside the file")?.try_into()?,
    ))
}

#[cfg(test)]
mod tests;
