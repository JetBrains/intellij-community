// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The PE image of a launcher, as `ExeReader` of the launcher generator reads and writes it.
//!
//! The generator keeps the headers and every section but `.rsrc` as bytes. After it writes `.rsrc` again, it lays the
//! sections out one after another from `SizeOfHeaders`. Then it moves the virtual address of each section to the end
//! of the section before it, aligned to `SectionAlignment`. `.rsrc` gets its padded size as its virtual size. The
//! directories of the resources and of the base relocations take the address and the virtual size of their sections,
//! and `SizeOfImage` follows the last section.
//!
//! The tool supports the subset that the launcher template has. The sections follow the headers without a gap, and no
//! data follows the last section. The image has no certificate, because the generator drops the bytes after the last
//! section and keeps the certificate directory.

use anyhow::{Context, bail};

use super::{u16_at, u32_at};

/// The name of the resource section.
pub(super) const RESOURCES_SECTION: &str = ".rsrc";

/// The name of the base relocation section.
const RELOCATIONS_SECTION: &str = ".reloc";

/// The index of the resource directory in the data directories.
const RESOURCE_DIRECTORY: usize = 2;

/// The index of the certificate directory in the data directories.
const CERTIFICATE_DIRECTORY: usize = 4;

/// The index of the base relocation directory in the data directories.
const RELOCATION_DIRECTORY: usize = 5;

/// The size of a section header.
const SECTION_HEADER_SIZE: usize = 40;

/// The offsets in the optional header, which PE32 and PE32+ share.
const SECTION_ALIGNMENT_OFFSET: usize = 32;
const FILE_ALIGNMENT_OFFSET: usize = 36;
const SIZE_OF_IMAGE_OFFSET: usize = 56;
const SIZE_OF_HEADERS_OFFSET: usize = 60;

struct Section {
    /// The name, the non-zero bytes of the eight name bytes, as `CharStringFS` reads it.
    name: String,
    virtual_size: u32,
    virtual_address: u32,
    raw: Vec<u8>,
}

/// A PE image.
pub(super) struct Image {
    /// The bytes before the first section: the headers and the padding after them.
    headers: Vec<u8>,
    /// The offset of the optional header.
    optional_header: usize,
    /// The offset of the first data directory.
    data_directories: usize,
    /// The offset of the first section header.
    section_headers: usize,
    section_alignment: u32,
    file_alignment: u32,
    sections: Vec<Section>,
}

impl Image {
    pub(super) fn parse(data: &[u8]) -> anyhow::Result<Self> {
        if data.get(..2) != Some(b"MZ") {
            bail!("the launcher does not start with MZ");
        }
        let pe_header = usize::try_from(u32_at(data, 0x3C)?)?;
        if data.get(pe_header..pe_header + 4) != Some(b"PE\0\0") {
            bail!("the launcher has no PE signature at {pe_header:#x}");
        }
        let section_count = usize::from(u16_at(data, pe_header + 6)?);
        let optional_header_size = usize::from(u16_at(data, pe_header + 20)?);
        let optional_header = pe_header + 24;
        let (directory_count_offset, data_directories) = match u16_at(data, optional_header)? {
            0x10B => (optional_header + 92, optional_header + 96),
            0x20B => (optional_header + 108, optional_header + 112),
            magic => bail!("the launcher has the optional header magic {magic:#x}, which is neither PE32 nor PE32+"),
        };
        let directory_count = usize::try_from(u32_at(data, directory_count_offset)?)?;
        // The generator reads the section headers right after the data directories.
        let section_headers = data_directories + 8 * directory_count;
        if section_headers - optional_header != optional_header_size {
            bail!(
                "the optional header of the launcher has {optional_header_size} bytes, but its data directories end at {section_headers:#x}"
            );
        }
        if directory_count <= RELOCATION_DIRECTORY {
            bail!("the launcher has {directory_count} data directories, and the base relocation directory is the 6th");
        }
        if u32_at(data, data_directories + 8 * CERTIFICATE_DIRECTORY)? != 0 {
            bail!("the launcher has a certificate, which the generator would keep in the directory and drop from the file");
        }
        let section_alignment = u32_at(data, optional_header + SECTION_ALIGNMENT_OFFSET)?;
        let file_alignment = u32_at(data, optional_header + FILE_ALIGNMENT_OFFSET)?;
        if !file_alignment.is_power_of_two() || file_alignment < 8 || section_alignment == 0 {
            bail!("the launcher has the file alignment {file_alignment:#x} and the section alignment {section_alignment:#x}");
        }
        let size_of_headers = usize::try_from(u32_at(data, optional_header + SIZE_OF_HEADERS_OFFSET)?)?;
        if section_headers + section_count * SECTION_HEADER_SIZE > size_of_headers {
            bail!("the section headers of the launcher end past SizeOfHeaders {size_of_headers:#x}");
        }
        let mut sections = Vec::with_capacity(section_count);
        let mut end = size_of_headers;
        for index in 0..section_count {
            let header = section_headers + index * SECTION_HEADER_SIZE;
            let name: String = data[header..header + 8]
                .iter()
                .filter(|byte| **byte != 0)
                .map(|byte| char::from(*byte))
                .collect();
            let size = usize::try_from(u32_at(data, header + 16)?)?;
            let pointer = usize::try_from(u32_at(data, header + 20)?)?;
            if pointer != end {
                bail!("the section {name} of the launcher starts at {pointer:#x}, and the section before it ends at {end:#x}");
            }
            let raw = data
                .get(pointer..pointer + size)
                .with_context(|| format!("the section {name} ends past the launcher"))?;
            sections.push(Section {
                virtual_size: u32_at(data, header + 8)?,
                virtual_address: u32_at(data, header + 12)?,
                raw: raw.to_vec(),
                name,
            });
            end = pointer + size;
        }
        if end != data.len() {
            bail!(
                "the launcher has {} bytes after its last section, which the generator drops",
                data.len() - end
            );
        }
        let image = Self {
            headers: data[..size_of_headers].to_vec(),
            optional_header,
            data_directories,
            section_headers,
            section_alignment,
            file_alignment,
            sections,
        };
        if image.sections.iter().filter(|section| section.name == RESOURCES_SECTION).count() != 1 {
            bail!("the launcher must have one {RESOURCES_SECTION} section");
        }
        image.section(RELOCATIONS_SECTION)?;
        Ok(image)
    }

    fn section(&self, name: &str) -> anyhow::Result<usize> {
        self.sections
            .iter()
            .position(|section| section.name == name)
            .with_context(|| format!("the launcher has no {name} section"))
    }

    /// The virtual addresses of the sections after the layout of the generator.
    fn laid_out_virtual_addresses(&self) -> Vec<u32> {
        let mut address = self.sections.first().map_or(0, |section| section.virtual_address);
        self.sections
            .iter()
            .map(|section| {
                address = address.next_multiple_of(self.section_alignment);
                let result = address;
                address += section.virtual_size;
                result
            })
            .collect()
    }

    /// The bytes of `.rsrc` and its virtual address in the template.
    pub(super) fn resources(&self) -> (&[u8], u32) {
        let section = &self.sections[self.section(RESOURCES_SECTION).expect("the parser checks it")];
        (&section.raw, section.virtual_address)
    }

    /// Replaces `.rsrc` with what `write` returns for its file offset, its laid-out virtual address and the file
    /// alignment. The returned section must hold its padding, because its length becomes its virtual size.
    pub(super) fn replace_resources(&mut self, write: impl FnOnce(usize, u32, usize) -> anyhow::Result<Vec<u8>>) -> anyhow::Result<()> {
        let index = self.section(RESOURCES_SECTION)?;
        // The address of a section depends on the sections before it only.
        let virtual_address = self.laid_out_virtual_addresses()[index];
        let file_offset = self.headers.len() + self.sections[..index].iter().map(|section| section.raw.len()).sum::<usize>();
        let raw = write(file_offset, virtual_address, usize::try_from(self.file_alignment)?)?;
        let section = &mut self.sections[index];
        section.virtual_size = u32::try_from(raw.len())?;
        section.raw = raw;
        Ok(())
    }

    /// Writes the image with the layout of the generator.
    pub(super) fn write(&self) -> anyhow::Result<Vec<u8>> {
        let mut headers = self.headers.clone();
        let addresses = self.laid_out_virtual_addresses();
        let mut pointer = self.headers.len();
        for (index, (section, address)) in self.sections.iter().zip(&addresses).enumerate() {
            let header = self.section_headers + index * SECTION_HEADER_SIZE;
            put_u32(&mut headers, header + 8, section.virtual_size);
            put_u32(&mut headers, header + 12, *address);
            put_u32(&mut headers, header + 16, u32::try_from(section.raw.len())?);
            put_u32(&mut headers, header + 20, u32::try_from(pointer)?);
            pointer += section.raw.len();
        }
        for (directory, name) in [(RESOURCE_DIRECTORY, RESOURCES_SECTION), (RELOCATION_DIRECTORY, RELOCATIONS_SECTION)] {
            let index = self.section(name)?;
            put_u32(&mut headers, self.data_directories + 8 * directory, addresses[index]);
            put_u32(
                &mut headers,
                self.data_directories + 8 * directory + 4,
                self.sections[index].virtual_size,
            );
        }
        // `ExeReader.virtualSizeInBytes`: the end of the last section with an address.
        let image_end = self
            .sections
            .iter()
            .zip(&addresses)
            .rfind(|(_, address)| **address != 0)
            .map_or(0, |(section, address)| address + section.virtual_size);
        put_u32(
            &mut headers,
            self.optional_header + SIZE_OF_IMAGE_OFFSET,
            image_end.next_multiple_of(self.section_alignment),
        );
        let mut bytes = headers;
        for section in &self.sections {
            bytes.extend_from_slice(&section.raw);
        }
        Ok(bytes)
    }
}

fn put_u32(bytes: &mut [u8], offset: usize, value: u32) {
    bytes[offset..offset + 4].copy_from_slice(&value.to_le_bytes());
}
