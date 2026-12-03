// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `VS_VERSIONINFO` resource, as `com.pme.exe.res.vi.VersionInfo` of the launcher generator reads and writes it.
//!
//! The writer of the generator differs from the format of the resource compiler. The `wLength` of a node counts its
//! trailing padding, and every node is written again, also a node that no value changes. So the tool keeps the
//! structure of the generator: a node is a header, a content and its children. A padding aligns to four bytes from the
//! start of the resource.

use anyhow::{Context, bail};

use super::{u16_at, u32_at};

/// `VS_FIXEDFILEINFO.dwSignature`.
const FIXED_FILE_INFO_SIGNATURE: u32 = 0xFEEF_04BD;

/// The size of `VS_FIXEDFILEINFO`.
const FIXED_FILE_INFO_SIZE: usize = 52;

/// The offset of `dwProductVersionMS` in `VS_FIXEDFILEINFO`. `dwProductVersionLS` follows it.
const PRODUCT_VERSION_OFFSET: usize = 16;

/// The content of a node between its header and its children.
enum Content {
    /// `VS_FIXEDFILEINFO` of the root, then a padding.
    Fixed([u8; FIXED_FILE_INFO_SIZE]),
    /// The value of a `String`, as UTF-16 code units without the terminating zero, then a padding.
    Text(Vec<u16>),
    /// The translations of a `Var`, `wValueLength / 4` double words.
    Words(Vec<u32>),
    /// A node with children only.
    None,
}

/// One node of the resource.
struct Node {
    value_length: u16,
    kind: u16,
    key: Vec<u16>,
    content: Content,
    children: Vec<Self>,
}

/// The `VS_VERSIONINFO` resource of a launcher.
pub(super) struct VersionInfo {
    root: Node,
}

/// A reader over the resource. A position is relative to the start of the resource.
struct Reader<'a> {
    data: &'a [u8],
    position: usize,
}

impl Reader<'_> {
    fn u16(&mut self) -> anyhow::Result<u16> {
        let value = u16_at(self.data, self.position).context("the version info ends early")?;
        self.position += 2;
        Ok(value)
    }

    fn u32(&mut self) -> anyhow::Result<u32> {
        let value = u32_at(self.data, self.position).context("the version info ends early")?;
        self.position += 4;
        Ok(value)
    }

    /// A zero-terminated UTF-16 string, without the zero.
    fn text(&mut self) -> anyhow::Result<Vec<u16>> {
        let mut text = Vec::new();
        loop {
            match self.u16()? {
                0 => return Ok(text),
                unit => text.push(unit),
            }
        }
    }

    const fn align(&mut self) {
        self.position = self.position.next_multiple_of(4);
    }

    /// The header of a node: `wLength`, `wValueLength`, `wType` and the key, then a padding. It returns `wLength` too.
    fn header(&mut self, expected_key: Option<&str>) -> anyhow::Result<(usize, Node)> {
        let length = usize::from(self.u16()?);
        let value_length = self.u16()?;
        let kind = self.u16()?;
        let key = self.text()?;
        self.align();
        if let Some(expected) = expected_key
            && key != expected.encode_utf16().collect::<Vec<u16>>()
        {
            bail!(
                "the version info has the key {:?} where {expected} is expected",
                String::from_utf16_lossy(&key)
            );
        }
        Ok((
            length,
            Node {
                value_length,
                kind,
                key,
                content: Content::None,
                children: Vec::new(),
            },
        ))
    }

    /// The children of the node that starts at `start` with `length`, each read by `read_child`.
    fn children(
        &mut self,
        start: usize,
        length: usize,
        mut read_child: impl FnMut(&mut Self) -> anyhow::Result<Node>,
    ) -> anyhow::Result<Vec<Node>> {
        let mut children = Vec::new();
        while self.position < start + length {
            children.push(read_child(self)?);
        }
        Ok(children)
    }

    /// A container with children: `StringFileInfo` or `VarFileInfo`.
    fn container(&mut self, key: &str, read_child: impl FnMut(&mut Self) -> anyhow::Result<Node>) -> anyhow::Result<Node> {
        let start = self.position;
        let (length, mut node) = self.header(Some(key))?;
        node.children = self.children(start, length, read_child)?;
        Ok(node)
    }

    /// A `StringTable` with its `String` children.
    fn string_table(&mut self) -> anyhow::Result<Node> {
        let start = self.position;
        let (length, mut node) = self.header(None)?;
        node.children = self.children(start, length, Self::string)?;
        Ok(node)
    }

    /// A `String`: the header and the value, then a padding.
    fn string(&mut self) -> anyhow::Result<Node> {
        let (_, mut node) = self.header(None)?;
        node.content = Content::Text(self.text()?);
        self.align();
        Ok(node)
    }

    /// A `Var` with `wValueLength / 4` translations.
    fn var(&mut self) -> anyhow::Result<Node> {
        let (_, mut node) = self.header(Some("Translation"))?;
        let words = (0..node.value_length / 4)
            .map(|_| self.u32())
            .collect::<anyhow::Result<Vec<u32>>>()?;
        node.content = Content::Words(words);
        Ok(node)
    }
}

impl VersionInfo {
    /// Reads the resource as `VersionInfo.read` does: the root, `VS_FIXEDFILEINFO`, `StringFileInfo` and `VarFileInfo`.
    pub(super) fn parse(data: &[u8]) -> anyhow::Result<Self> {
        let mut reader = Reader { data, position: 0 };
        let (length, mut root) = reader.header(Some("VS_VERSION_INFO"))?;
        let Some(fixed) = data.get(reader.position..reader.position + FIXED_FILE_INFO_SIZE) else {
            bail!("the version info ends in VS_FIXEDFILEINFO");
        };
        let fixed: [u8; FIXED_FILE_INFO_SIZE] = fixed.try_into()?;
        let signature = u32_at(&fixed, 0)?;
        if signature != FIXED_FILE_INFO_SIGNATURE {
            bail!("VS_FIXEDFILEINFO has the signature {signature:#010x}, not {FIXED_FILE_INFO_SIGNATURE:#010x}");
        }
        reader.position += FIXED_FILE_INFO_SIZE;
        reader.align();
        root.content = Content::Fixed(fixed);
        let string_file_info = reader.container("StringFileInfo", Reader::string_table)?;
        let var_file_info = reader.container("VarFileInfo", Reader::var)?;
        if reader.position != length {
            bail!(
                "the version info states the length {length:#x}, but its nodes end at {:#x}",
                reader.position
            );
        }
        root.children = vec![string_file_info, var_file_info];
        Ok(Self { root })
    }

    /// Sets the value of the `String` `key` of the one `StringTable`, as `StringTable.setStringValue` does.
    pub(super) fn set_string(&mut self, key: &str, value: &str) -> anyhow::Result<()> {
        let string_file_info = &mut self.root.children[0];
        let [table] = string_file_info.children.as_mut_slice() else {
            bail!(
                "StringFileInfo holds {} string tables, and the tool supports one",
                string_file_info.children.len()
            );
        };
        let key_units: Vec<u16> = key.encode_utf16().collect();
        let Some(entry) = table.children.iter_mut().find(|entry| entry.key == key_units) else {
            bail!("the string table of the version info has no string {key}");
        };
        let units: Vec<u16> = value.encode_utf16().collect();
        entry.value_length = u16::try_from(units.len() + 1).with_context(|| format!("the value of {key} is too long"))?;
        entry.content = Content::Text(units);
        Ok(())
    }

    /// Sets `dwProductVersionMS` and `dwProductVersionLS` of `VS_FIXEDFILEINFO` to the four parts of `version`.
    pub(super) fn set_product_version(&mut self, version: [u16; 4]) {
        let Content::Fixed(fixed) = &mut self.root.content else {
            unreachable!("the root holds VS_FIXEDFILEINFO");
        };
        let most = (u32::from(version[0]) << 16) | u32::from(version[1]);
        let least = (u32::from(version[2]) << 16) | u32::from(version[3]);
        fixed[PRODUCT_VERSION_OFFSET..PRODUCT_VERSION_OFFSET + 4].copy_from_slice(&most.to_le_bytes());
        fixed[PRODUCT_VERSION_OFFSET + 4..PRODUCT_VERSION_OFFSET + 8].copy_from_slice(&least.to_le_bytes());
    }

    /// Writes the resource as `VersionInfo.write` does after `resetOffsets(0)`.
    pub(super) fn write(&self) -> anyhow::Result<Vec<u8>> {
        let mut bytes = Vec::new();
        write_node(&mut bytes, &self.root)?;
        Ok(bytes)
    }
}

/// Pads `bytes` with zeros to a multiple of four.
fn align(bytes: &mut Vec<u8>) {
    bytes.resize(bytes.len().next_multiple_of(4), 0);
}

fn write_units(bytes: &mut Vec<u8>, units: &[u16]) {
    for unit in units {
        bytes.extend_from_slice(&unit.to_le_bytes());
    }
    bytes.extend_from_slice(&[0, 0]);
}

fn write_node(bytes: &mut Vec<u8>, node: &Node) -> anyhow::Result<()> {
    let start = bytes.len();
    bytes.extend_from_slice(&[0, 0]);
    bytes.extend_from_slice(&node.value_length.to_le_bytes());
    bytes.extend_from_slice(&node.kind.to_le_bytes());
    write_units(bytes, &node.key);
    align(bytes);
    match &node.content {
        Content::Fixed(fixed) => {
            bytes.extend_from_slice(fixed);
            align(bytes);
        }
        Content::Text(units) => {
            write_units(bytes, units);
            align(bytes);
        }
        Content::Words(words) => {
            for word in words {
                bytes.extend_from_slice(&word.to_le_bytes());
            }
        }
        Content::None => {}
    }
    for child in &node.children {
        write_node(bytes, child)?;
    }
    let length = u16::try_from(bytes.len() - start).with_context(|| {
        format!(
            "the version info node {} is longer than 0xffff bytes",
            String::from_utf16_lossy(&node.key)
        )
    })?;
    bytes[start..start + 2].copy_from_slice(&length.to_le_bytes());
    Ok(())
}
