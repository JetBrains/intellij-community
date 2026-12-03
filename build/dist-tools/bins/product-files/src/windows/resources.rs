// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The resource tree of the `.rsrc` section, as `ResourceSectionReader` of the launcher generator reads and writes it.
//!
//! The generator writes the tree level by level. Level 0 holds the root directory. Each later level holds the entries
//! of the level before it, in their order: a subdirectory or a data entry for a directory, and the data for a data
//! entry. A level of data only is sorted by the offset of the data in the template. An entry that the generator adds goes
//! to the end of its level. Each data ends with a padding to eight bytes, and the section ends with a padding to the
//! file alignment.

use anyhow::{Context, bail};

use super::{u16_at, u32_at};

/// The resource type of a string table.
pub(super) const RT_STRING: u32 = 6;

/// The resource type of an icon image.
pub(super) const RT_ICON: u32 = 3;

/// The resource type of a group icon.
pub(super) const RT_GROUP_ICON: u32 = 14;

/// The resource type of the version info.
pub(super) const RT_VERSION: u32 = 16;

/// The bit of `OffsetToData` that marks a subdirectory, and the bit of `Name` that marks a name string.
const HIGH_BIT: u32 = 0x8000_0000;

/// The size of `IMAGE_RESOURCE_DIRECTORY`.
const DIRECTORY_SIZE: usize = 16;

/// The size of `IMAGE_RESOURCE_DIRECTORY_ENTRY`.
const DIRECTORY_ENTRY_SIZE: usize = 8;

/// The size of `IMAGE_RESOURCE_DATA_ENTRY`.
const DATA_ENTRY_SIZE: usize = 16;

/// The alignment of each data.
const DATA_ALIGNMENT: usize = 8;

/// One item of a level.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Item {
    Directory(usize),
    DataEntry(usize),
    Data(usize),
}

/// The target of an entry of a directory.
#[derive(Clone, Copy)]
enum Target {
    Directory(usize),
    DataEntry(usize),
}

struct Entry {
    /// `Name`: the identifier of a type, a resource or a language.
    id: u32,
    target: Target,
}

struct Directory {
    /// `Characteristics`, `TimeDateStamp`, `MajorVersion` and `MinorVersion`, as the template states them.
    header: [u8; 12],
    /// The identifier entries, in their order.
    entries: Vec<Entry>,
}

struct DataEntry {
    code_page: u32,
    reserved: u32,
    data: usize,
}

struct Data {
    /// The offset of the data in the section of the template, which orders a level of data. An added data has none.
    template_offset: Option<usize>,
    bytes: Vec<u8>,
}

/// The resource tree of a launcher.
pub(super) struct Resources {
    directories: Vec<Directory>,
    data_entries: Vec<DataEntry>,
    data: Vec<Data>,
    levels: Vec<Vec<Item>>,
}

impl Resources {
    /// Reads the tree of the section `section`, whose first byte has the relative virtual address `virtual_address`.
    ///
    /// The tool supports the identifier entries that the launcher has. It refuses a name entry, because the generator
    /// keeps its name string nowhere.
    pub(super) fn parse(section: &[u8], virtual_address: u32) -> anyhow::Result<Self> {
        let mut resources = Self {
            directories: Vec::new(),
            data_entries: Vec::new(),
            data: Vec::new(),
            levels: Vec::new(),
        };
        resources.read_directory(section, 0, virtual_address, 0)?;
        resources.levels.push(vec![Item::Directory(0)]);
        loop {
            let mut next = Vec::new();
            for item in resources.levels.last().expect("level 0 exists") {
                match *item {
                    Item::Directory(index) => next.extend(resources.directories[index].entries.iter().map(|entry| match entry.target {
                        Target::Directory(child) => Item::Directory(child),
                        Target::DataEntry(child) => Item::DataEntry(child),
                    })),
                    Item::DataEntry(index) => next.push(Item::Data(resources.data_entries[index].data)),
                    Item::Data(_) => {}
                }
            }
            if next.is_empty() {
                break;
            }
            if next.iter().all(|item| matches!(item, Item::Data(_))) {
                next.sort_by_key(|item| match *item {
                    Item::Data(index) => resources.data[index].template_offset,
                    _ => unreachable!("the level holds data only"),
                });
            }
            resources.levels.push(next);
        }
        Ok(resources)
    }

    /// Reads the directory at `offset` and everything below it. `depth` stops a loop of directories.
    fn read_directory(&mut self, section: &[u8], offset: usize, virtual_address: u32, depth: usize) -> anyhow::Result<usize> {
        if depth > 8 {
            bail!("the resource directory at {offset:#x} is nested deeper than 8 levels");
        }
        let header: [u8; 12] = section
            .get(offset..offset + 12)
            .with_context(|| format!("the resource directory at {offset:#x} ends past the section"))?
            .try_into()?;
        let named = usize::from(u16_at(section, offset + 12)?);
        let ids = usize::from(u16_at(section, offset + 14)?);
        if named != 0 {
            bail!("the resource directory at {offset:#x} has {named} name entries, and the tool supports identifier entries only");
        }
        let index = self.directories.len();
        self.directories.push(Directory {
            header,
            entries: Vec::new(),
        });
        for entry_index in 0..ids {
            let entry_offset = offset + DIRECTORY_SIZE + entry_index * DIRECTORY_ENTRY_SIZE;
            let id = u32_at(section, entry_offset)?;
            if id & HIGH_BIT != 0 {
                bail!("the resource directory at {offset:#x} has a name entry among its identifier entries");
            }
            let target_offset = u32_at(section, entry_offset + 4)?;
            let target = if target_offset & HIGH_BIT == 0 {
                Target::DataEntry(self.read_data_entry(section, usize::try_from(target_offset)?, virtual_address)?)
            } else {
                Target::Directory(self.read_directory(section, usize::try_from(target_offset & !HIGH_BIT)?, virtual_address, depth + 1)?)
            };
            self.directories[index].entries.push(Entry { id, target });
        }
        Ok(index)
    }

    fn read_data_entry(&mut self, section: &[u8], offset: usize, virtual_address: u32) -> anyhow::Result<usize> {
        let rva = u32_at(section, offset)?;
        let size = usize::try_from(u32_at(section, offset + 4)?)?;
        let Some(data_offset) = rva.checked_sub(virtual_address) else {
            bail!("the resource data entry at {offset:#x} points to {rva:#x}, before the section at {virtual_address:#x}");
        };
        let data_offset = usize::try_from(data_offset)?;
        let bytes = section
            .get(data_offset..data_offset + size)
            .with_context(|| format!("the resource data at {rva:#x} ends past the section"))?
            .to_vec();
        self.data.push(Data {
            template_offset: Some(data_offset),
            bytes,
        });
        self.data_entries.push(DataEntry {
            code_page: u32_at(section, offset + 8)?,
            reserved: u32_at(section, offset + 12)?,
            data: self.data.len() - 1,
        });
        Ok(self.data_entries.len() - 1)
    }

    /// The subdirectory `id` of the directory `directory`.
    fn subdirectory(&self, directory: usize, id: u32) -> Option<usize> {
        self.directories[directory].entries.iter().find_map(|entry| match entry.target {
            Target::Directory(child) if entry.id == id => Some(child),
            _ => None,
        })
    }

    /// The subdirectory `id` of the root, which holds the resources of one type.
    pub(super) fn type_directory(&self, id: u32) -> Option<usize> {
        self.subdirectory(0, id)
    }

    /// The identifiers of the subdirectories of `directory`, in their order.
    pub(super) fn subdirectory_ids(&self, directory: usize) -> Vec<u32> {
        self.directories[directory]
            .entries
            .iter()
            .filter(|entry| matches!(entry.target, Target::Directory(_)))
            .map(|entry| entry.id)
            .collect()
    }

    /// The data of the resource `id` of the type `kind`. The resource must have one language.
    fn resource_data(&self, kind: u32, id: u32) -> anyhow::Result<usize> {
        let directory = self
            .type_directory(kind)
            .and_then(|directory| self.subdirectory(directory, id))
            .with_context(|| format!("the launcher has no resource {id} of the type {kind}"))?;
        match self.directories[directory].entries.as_slice() {
            [
                Entry {
                    target: Target::DataEntry(entry),
                    ..
                },
            ] => Ok(self.data_entries[*entry].data),
            entries => bail!(
                "the resource {id} of the type {kind} has {} entries, and the tool supports one language",
                entries.len()
            ),
        }
    }

    /// The bytes of the resource `id` of the type `kind`.
    pub(super) fn bytes(&self, kind: u32, id: u32) -> anyhow::Result<&[u8]> {
        Ok(&self.data[self.resource_data(kind, id)?].bytes)
    }

    /// Replaces the bytes of the resource `id` of the type `kind`.
    pub(super) fn set_bytes(&mut self, kind: u32, id: u32, bytes: Vec<u8>) -> anyhow::Result<()> {
        let data = self.resource_data(kind, id)?;
        self.data[data].bytes = bytes;
        Ok(())
    }

    /// The language of the icons, as `IconResourceInjector.getLanguage` finds it: the one language of the icon images,
    /// else the one language of every resource.
    pub(super) fn icon_language(&self) -> anyhow::Result<u32> {
        let mut languages = Vec::new();
        let collect = |type_directory: usize, languages: &mut Vec<u32>| {
            for entry in &self.directories[type_directory].entries {
                if let Target::Directory(resource) = entry.target {
                    for language in &self.directories[resource].entries {
                        if matches!(language.target, Target::DataEntry(_)) && !languages.contains(&language.id) {
                            languages.push(language.id);
                        }
                    }
                }
            }
        };
        let icons = self.type_directory(RT_ICON).context("the launcher has no icon images")?;
        collect(icons, &mut languages);
        if let [language] = languages.as_slice() {
            return Ok(*language);
        }
        for entry in &self.directories[0].entries {
            if let Target::Directory(directory) = entry.target {
                collect(directory, &mut languages);
            }
        }
        match languages.as_slice() {
            [language] => Ok(*language),
            _ => bail!("the resources of the launcher have the languages {languages:?}, and the tool supports one"),
        }
    }

    /// Adds the resource `id` with one language and `bytes` to the type directory `type_directory`, as
    /// `IconResourceInjector.insertIcon` does. Each new entry goes to the end of its level.
    pub(super) fn add_resource(&mut self, type_directory: usize, id: u32, language: u32, bytes: Vec<u8>) {
        let level = self
            .levels
            .iter()
            .position(|items| items.contains(&Item::Directory(type_directory)))
            .expect("every directory is on a level");
        self.data.push(Data {
            template_offset: None,
            bytes,
        });
        self.data_entries.push(DataEntry {
            code_page: 0,
            reserved: 0,
            data: self.data.len() - 1,
        });
        let data_entry = self.data_entries.len() - 1;
        self.directories.push(Directory {
            header: [0; 12],
            entries: vec![Entry {
                id: language,
                target: Target::DataEntry(data_entry),
            }],
        });
        let directory = self.directories.len() - 1;
        self.directories[type_directory].entries.push(Entry {
            id,
            target: Target::Directory(directory),
        });
        for (depth, item) in [
            Item::Directory(directory),
            Item::DataEntry(data_entry),
            Item::Data(self.data.len() - 1),
        ]
        .into_iter()
        .enumerate()
        {
            let index = level + 1 + depth;
            if self.levels.len() == index {
                self.levels.push(Vec::new());
            }
            self.levels[index].push(item);
        }
    }

    /// Writes the section, whose first byte is at the file offset `file_offset` and has the relative virtual address
    /// `virtual_address`. The section ends with a padding to `file_alignment`.
    pub(super) fn write(&self, file_offset: usize, virtual_address: u32, file_alignment: usize) -> anyhow::Result<Vec<u8>> {
        // The offset of each item, relative to the section.
        let mut directory_offsets = vec![0; self.directories.len()];
        let mut data_entry_offsets = vec![0; self.data_entries.len()];
        let mut data_offsets = vec![0; self.data.len()];
        let mut offset = 0;
        for item in self.levels.iter().flatten() {
            match *item {
                Item::Directory(index) => {
                    directory_offsets[index] = offset;
                    offset += DIRECTORY_SIZE + DIRECTORY_ENTRY_SIZE * self.directories[index].entries.len();
                }
                Item::DataEntry(index) => {
                    data_entry_offsets[index] = offset;
                    offset += DATA_ENTRY_SIZE;
                }
                Item::Data(index) => {
                    data_offsets[index] = offset;
                    offset = padded(file_offset, offset + self.data[index].bytes.len(), DATA_ALIGNMENT);
                }
            }
        }
        let size = padded(file_offset, offset, file_alignment);

        let mut bytes = Vec::with_capacity(size);
        for item in self.levels.iter().flatten() {
            match *item {
                Item::Directory(index) => {
                    let directory = &self.directories[index];
                    bytes.extend_from_slice(&directory.header);
                    bytes.extend_from_slice(&0u16.to_le_bytes());
                    bytes.extend_from_slice(&u16::try_from(directory.entries.len())?.to_le_bytes());
                    for entry in &directory.entries {
                        let target = match entry.target {
                            Target::Directory(child) => u32::try_from(directory_offsets[child])? | HIGH_BIT,
                            Target::DataEntry(child) => u32::try_from(data_entry_offsets[child])?,
                        };
                        bytes.extend_from_slice(&entry.id.to_le_bytes());
                        bytes.extend_from_slice(&target.to_le_bytes());
                    }
                }
                Item::DataEntry(index) => {
                    let entry = &self.data_entries[index];
                    let rva = virtual_address
                        .checked_add(u32::try_from(data_offsets[entry.data])?)
                        .context("the resource data ends past the address space")?;
                    bytes.extend_from_slice(&rva.to_le_bytes());
                    bytes.extend_from_slice(&u32::try_from(self.data[entry.data].bytes.len())?.to_le_bytes());
                    bytes.extend_from_slice(&entry.code_page.to_le_bytes());
                    bytes.extend_from_slice(&entry.reserved.to_le_bytes());
                }
                Item::Data(index) => {
                    bytes.extend_from_slice(&self.data[index].bytes);
                    bytes.resize(padded(file_offset, bytes.len(), DATA_ALIGNMENT), 0);
                }
            }
        }
        bytes.resize(size, 0);
        Ok(bytes)
    }
}

/// The section offset `offset` moved up to a file offset that is a multiple of `alignment`, as `Bin.Padding` pads.
const fn padded(file_offset: usize, offset: usize, alignment: usize) -> usize {
    (file_offset + offset).next_multiple_of(alignment) - file_offset
}

/// A string table of 16 strings, as `com.pme.exe.res.StringTable` reads and writes it: each string is its length in
/// UTF-16 code units, then the code units. The writer drops any byte after the 16th string.
pub(super) fn rewrite_string_table(bytes: &[u8]) -> anyhow::Result<Vec<u8>> {
    let mut position = 0;
    for _ in 0..16 {
        let length = usize::from(u16_at(bytes, position).context("the string table ends before its 16th string")?);
        position += 2 + 2 * length;
        if position > bytes.len() {
            bail!("a string of the string table ends past the table");
        }
    }
    Ok(bytes[..position].to_vec())
}
