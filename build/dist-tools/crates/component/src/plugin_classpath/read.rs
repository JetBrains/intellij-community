use anyhow::{Context as _, Result, bail};

use super::FORMAT_VERSION;

/// The record of one plugin.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Record<'a> {
    /// The directory of the plugin below `plugins/`.
    pub plugin_directory: &'a str,
    pub descriptor: &'a str,
    /// The classpath jars relative to the plugin directory.
    pub jars: Vec<&'a str>,
}

/// The records of a complete `plugins/plugin-classpath.txt`.
pub fn read_file(data: &[u8]) -> Result<Vec<Record<'_>>> {
    let mut reader = Reader::new(data);
    reader.prefix()?;
    let count = reader.u16()?;
    let records = (0..count).map(|_| reader.record()).collect::<Result<_>>()?;
    reader.finish()?;
    Ok(records)
}

/// Reads the fields of the file one after the other.
pub struct Reader<'a> {
    data: &'a [u8],
    offset: usize,
}

impl<'a> Reader<'a> {
    pub const fn new(data: &'a [u8]) -> Self {
        Self { data, offset: 0 }
    }

    pub const fn is_empty(&self) -> bool {
        self.offset == self.data.len()
    }

    fn bytes(&mut self, length: usize) -> Result<&'a [u8]> {
        let Some(slice) = self.data.get(self.offset..self.offset + length) else {
            bail!("the data ends at byte {} inside a field of {length} bytes", self.data.len());
        };
        self.offset += length;
        Ok(slice)
    }

    fn u16(&mut self) -> Result<u16> {
        let bytes = self.bytes(2)?;
        Ok(u16::from_be_bytes([bytes[0], bytes[1]]))
    }

    fn text(&mut self, length: usize) -> Result<&'a str> {
        let offset = self.offset;
        std::str::from_utf8(self.bytes(length)?).with_context(|| format!("the text at byte {offset} is not UTF-8"))
    }

    /// Java `readUTF` of an ASCII name: a big-endian `u16` length and the text.
    fn java_utf(&mut self) -> Result<&'a str> {
        let length = self.u16()?;
        self.text(usize::from(length))
    }

    /// A big-endian `u32` length and the text.
    fn sized_text(&mut self) -> Result<&'a str> {
        let bytes = self.bytes(4)?;
        let length = u32::from_be_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
        self.text(usize::try_from(length).context("the size does not fit the host")?)
    }

    /// The prefix of the file: the format version and the sized product descriptor, which it returns.
    pub fn prefix(&mut self) -> Result<&'a str> {
        let version = self.bytes(1)?[0];
        if version != FORMAT_VERSION {
            bail!("the prefix has the format version {version}, not {FORMAT_VERSION}");
        }
        self.sized_text()
    }

    /// One record, as [`super::record`] writes it.
    pub fn record(&mut self) -> Result<Record<'a>> {
        let count = self.u16()?;
        Ok(Record {
            plugin_directory: self.java_utf()?,
            descriptor: self.sized_text()?,
            jars: (0..count).map(|_| self.java_utf()).collect::<Result<_>>()?,
        })
    }

    /// Fails when a byte is left.
    pub fn finish(&self) -> Result<()> {
        if !self.is_empty() {
            bail!("{} bytes follow the last field", self.data.len() - self.offset);
        }
        Ok(())
    }
}
