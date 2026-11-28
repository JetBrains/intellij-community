// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The reader of a class file. It reads only the facts that decide whether a class is a test unit.

use anyhow::{Result, bail};

const MAGIC: u32 = 0xCAFE_BABE;
const ACC_STATIC: u16 = 0x0008;
const ACC_INTERFACE: u16 = 0x0200;
const ACC_ABSTRACT: u16 = 0x0400;
const ACC_ANNOTATION: u16 = 0x2000;

/// The facts of one class file that the plan reads.
#[derive(Debug, Clone, PartialEq, Eq)]
#[expect(
    clippy::struct_excessive_bools,
    reason = "each flag is one fact of the class file that the unit rule reads"
)]
pub struct ClassFile {
    /// The binary name, such as `pkg.Outer$Inner`.
    pub name: String,
    /// The binary name of the superclass. It is `None` for `java.lang.Object`.
    pub super_name: Option<String>,
    /// The access flags of the class file.
    pub access_flags: u16,
    /// Whether the class has the attribute `EnclosingMethod`. The JVM specification gives it to a local or an anonymous
    /// class only.
    pub has_enclosing_method: bool,
    /// The entry of the class itself in its attribute `InnerClasses`. A top-level class has none.
    pub nesting: Option<Nesting>,
    /// The binary names of the interfaces that the class implements directly.
    pub interfaces: Vec<String>,
    /// Whether a method of the class has a runtime-visible annotation or a name that starts with `test`.
    pub has_test_method: bool,
    /// Whether the class has a static method `suite`, as a JUnit 3 suite has.
    pub has_suite_method: bool,
    /// Whether the attribute `InnerClasses` names a member class of this class without `ACC_STATIC`.
    pub has_non_static_inner: bool,
    /// The binary names of the types of the runtime-visible annotations of the class.
    pub annotations: Vec<String>,
}

/// The entry of a class in its own attribute `InnerClasses`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Nesting {
    /// The binary name of the class that declares this class as a member. It is `None` for a local or an anonymous
    /// class.
    pub outer: Option<String>,
    /// The access flags of the entry. Only these flags hold `ACC_STATIC` of a nested class.
    pub flags: u16,
}

impl ClassFile {
    /// Reads the class file `bytes`. It refuses a file that is not a class file or that ends early.
    pub fn read(bytes: &[u8]) -> Result<Self> {
        let mut reader = Reader { bytes, offset: 0 };
        if reader.u4()? != MAGIC {
            bail!("not a class file: the magic number is not 0xCAFEBABE");
        }
        // the minor and the major version
        reader.skip(4)?;
        let pool = ConstantPool::read(&mut reader)?;
        let access_flags = reader.u2()?;
        let this_index = reader.u2()?;
        let name = pool.class_name(this_index)?;
        let super_index = reader.u2()?;
        let super_name = if super_index == 0 {
            None
        } else {
            Some(pool.class_name(super_index)?)
        };
        let mut interfaces = Vec::new();
        for _ in 0..reader.u2()? {
            interfaces.push(pool.class_name(reader.u2()?)?);
        }

        // the fields
        for _ in 0..reader.u2()? {
            reader.skip(6)?;
            for _ in 0..reader.u2()? {
                reader.skip_attribute()?;
            }
        }

        let mut has_test_method = false;
        let mut has_suite_method = false;
        for _ in 0..reader.u2()? {
            let method_flags = reader.u2()?;
            let method_name = pool.utf8(reader.u2()?)?;
            reader.skip(2)?;
            has_suite_method |= method_flags & ACC_STATIC != 0 && method_name == b"suite";
            let mut is_test = method_name.starts_with(b"test");
            for _ in 0..reader.u2()? {
                let attribute_name = pool.utf8(reader.u2()?)?;
                let length = reader.u4_len()?;
                let body = reader.bytes(length)?;
                if attribute_name == b"RuntimeVisibleAnnotations" && Reader::new(body).u2()? > 0 {
                    is_test = true;
                }
            }
            has_test_method |= is_test;
        }

        let mut has_enclosing_method = false;
        let mut nesting = None;
        let mut has_non_static_inner = false;
        let mut annotations = Vec::new();
        for _ in 0..reader.u2()? {
            let attribute_name = pool.utf8(reader.u2()?)?;
            let length = reader.u4_len()?;
            let body = reader.bytes(length)?;
            match attribute_name {
                b"EnclosingMethod" => has_enclosing_method = true,
                b"InnerClasses" => {
                    let entries = InnerEntries::read(&pool, body, &name)?;
                    nesting = entries.own;
                    has_non_static_inner = entries.has_non_static_member;
                }
                b"RuntimeVisibleAnnotations" => annotations = annotation_types(&pool, body)?,
                _ => {}
            }
        }

        Ok(Self {
            name,
            super_name,
            access_flags,
            has_enclosing_method,
            nesting,
            interfaces,
            has_test_method,
            has_suite_method,
            has_non_static_inner,
            annotations,
        })
    }

    /// Whether the class is a member class without `ACC_STATIC` in its own `InnerClasses` entry, as
    /// `ReflectionUtils.isInnerClass` of JUnit decides. A member class has an outer class in that entry.
    pub fn is_non_static_inner(&self) -> bool {
        self.nesting
            .as_ref()
            .is_some_and(|nesting| nesting.outer.is_some() && nesting.flags & ACC_STATIC == 0)
    }

    /// Whether the class has the shape of a test unit: none of a local or an anonymous class, an interface, an
    /// annotation, an abstract class, or a non-static inner class.
    pub fn has_unit_shape(&self) -> bool {
        !self.has_enclosing_method
            && self.access_flags & (ACC_INTERFACE | ACC_ABSTRACT | ACC_ANNOTATION) == 0
            && !self.is_non_static_inner()
    }
}

/// The facts of the attribute `InnerClasses` of a class.
struct InnerEntries {
    /// The entry of the class itself.
    own: Option<Nesting>,
    /// Whether an entry names a member class of the class without `ACC_STATIC`.
    has_non_static_member: bool,
}

impl InnerEntries {
    /// Reads the attribute `InnerClasses` with the bytes `body` of the class `name`.
    fn read(pool: &ConstantPool<'_>, body: &[u8], name: &str) -> Result<Self> {
        let mut reader = Reader::new(body);
        let mut own = None;
        let mut has_non_static_member = false;
        for _ in 0..reader.u2()? {
            let inner_index = reader.u2()?;
            let outer_index = reader.u2()?;
            // the simple name
            reader.skip(2)?;
            let flags = reader.u2()?;
            let outer = if outer_index == 0 {
                None
            } else {
                Some(pool.class_name(outer_index)?)
            };
            if pool.class_name(inner_index)? == name {
                own = Some(Nesting { outer, flags });
            } else if outer.as_deref() == Some(name) && flags & ACC_STATIC == 0 {
                has_non_static_member = true;
            }
        }
        Ok(Self {
            own,
            has_non_static_member,
        })
    }
}

/// The binary names of the annotation types of the attribute `RuntimeVisibleAnnotations` with the bytes `body`.
fn annotation_types(pool: &ConstantPool<'_>, body: &[u8]) -> Result<Vec<String>> {
    let mut reader = Reader::new(body);
    let mut types = Vec::new();
    for _ in 0..reader.u2()? {
        types.push(annotation(pool, &mut reader)?);
    }
    Ok(types)
}

/// Reads one `annotation` structure and returns the binary name of its type.
fn annotation(pool: &ConstantPool<'_>, reader: &mut Reader<'_>) -> Result<String> {
    let descriptor = decode_modified_utf8(pool.utf8(reader.u2()?)?)?;
    let Some(name) = descriptor.strip_prefix('L').and_then(|it| it.strip_suffix(';')) else {
        bail!("the annotation type `{descriptor}` is not a class type");
    };
    for _ in 0..reader.u2()? {
        // the element name
        reader.skip(2)?;
        skip_element_value(pool, reader)?;
    }
    Ok(name.replace('/', "."))
}

/// Skips one `element_value` structure of an annotation.
fn skip_element_value(pool: &ConstantPool<'_>, reader: &mut Reader<'_>) -> Result<()> {
    let tag = reader.u1()?;
    match tag {
        b'B' | b'C' | b'D' | b'F' | b'I' | b'J' | b'S' | b'Z' | b's' | b'c' => reader.skip(2),
        b'e' => reader.skip(4),
        b'@' => annotation(pool, reader).map(|_| ()),
        b'[' => {
            for _ in 0..reader.u2()? {
                skip_element_value(pool, reader)?;
            }
            Ok(())
        }
        _ => bail!("an annotation has an element value with the unknown tag {tag}"),
    }
}

/// A cursor over the bytes of a class file.
struct Reader<'a> {
    bytes: &'a [u8],
    offset: usize,
}

impl<'a> Reader<'a> {
    const fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, offset: 0 }
    }

    fn bytes(&mut self, length: usize) -> Result<&'a [u8]> {
        let Some(slice) = self.offset.checked_add(length).and_then(|end| self.bytes.get(self.offset..end)) else {
            bail!(
                "the class file ends at byte {}, but {length} more bytes are expected",
                self.bytes.len()
            );
        };
        self.offset += length;
        Ok(slice)
    }

    fn skip(&mut self, length: usize) -> Result<()> {
        self.bytes(length).map(|_| ())
    }

    fn u1(&mut self) -> Result<u8> {
        Ok(self.bytes(1)?[0])
    }

    fn u2(&mut self) -> Result<u16> {
        let bytes = self.bytes(2)?;
        Ok(u16::from_be_bytes([bytes[0], bytes[1]]))
    }

    fn u4(&mut self) -> Result<u32> {
        let bytes = self.bytes(4)?;
        Ok(u32::from_be_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]))
    }

    /// A length of four bytes, such as the length of an attribute.
    fn u4_len(&mut self) -> Result<usize> {
        Ok(usize::try_from(self.u4()?)?)
    }

    fn skip_attribute(&mut self) -> Result<()> {
        self.skip(2)?;
        let length = self.u4_len()?;
        self.skip(length)
    }
}

/// An entry of the constant pool that the reader keeps.
#[derive(Clone, Copy)]
enum Constant<'a> {
    Utf8(&'a [u8]),
    Class(u16),
    Other,
}

/// The constant pool of a class file. Index 0 and the second index of a long or a double hold [`Constant::Other`].
struct ConstantPool<'a> {
    entries: Vec<Constant<'a>>,
}

impl<'a> ConstantPool<'a> {
    fn read(reader: &mut Reader<'a>) -> Result<Self> {
        let count = usize::from(reader.u2()?);
        let mut entries = Vec::with_capacity(count);
        entries.push(Constant::Other);
        while entries.len() < count {
            let tag = reader.u1()?;
            match tag {
                1 => {
                    let length = usize::from(reader.u2()?);
                    entries.push(Constant::Utf8(reader.bytes(length)?));
                }
                7 => entries.push(Constant::Class(reader.u2()?)),
                8 | 16 | 19 | 20 => {
                    reader.skip(2)?;
                    entries.push(Constant::Other);
                }
                15 => {
                    reader.skip(3)?;
                    entries.push(Constant::Other);
                }
                3 | 4 | 9 | 10 | 11 | 12 | 17 | 18 => {
                    reader.skip(4)?;
                    entries.push(Constant::Other);
                }
                // a long and a double take two entries
                5 | 6 => {
                    reader.skip(8)?;
                    entries.push(Constant::Other);
                    entries.push(Constant::Other);
                }
                _ => bail!("the constant pool entry {} has the unknown tag {tag}", entries.len()),
            }
        }
        if entries.len() > count {
            bail!("the constant pool ends inside a long or a double, entry {}", count - 1);
        }
        Ok(Self { entries })
    }

    fn entry(&self, index: u16) -> Result<Constant<'a>> {
        match self.entries.get(usize::from(index)) {
            Some(entry) => Ok(*entry),
            None => bail!("the constant pool has no entry {index}"),
        }
    }

    fn utf8(&self, index: u16) -> Result<&'a [u8]> {
        match self.entry(index)? {
            Constant::Utf8(bytes) => Ok(bytes),
            _ => bail!("the constant pool entry {index} is not a Utf8 entry"),
        }
    }

    /// The binary name of the class entry `index`, with `.` in place of `/`.
    fn class_name(&self, index: u16) -> Result<String> {
        let Constant::Class(name_index) = self.entry(index)? else {
            bail!("the constant pool entry {index} is not a Class entry");
        };
        let name = decode_modified_utf8(self.utf8(name_index)?)?.replace('/', ".");
        if name.contains(['\t', '\n', '\r']) {
            bail!("the class name {name:?} has a tab or a line end, which the plan text cannot hold");
        }
        Ok(name)
    }
}

/// Decodes the modified UTF-8 of a class file. It encodes each UTF-16 unit on its own in one to three bytes, so a
/// supplementary character is two encoded surrogates.
fn decode_modified_utf8(bytes: &[u8]) -> Result<String> {
    let mut units = Vec::with_capacity(bytes.len());
    let mut index = 0;
    while index < bytes.len() {
        let first = u16::from(bytes[index]);
        let (unit, length) = match bytes[index] {
            0x00 => bail!("the name has the byte 0x00 at {index}, which modified UTF-8 writes as two bytes"),
            0x01..=0x7F => (first, 1),
            0xC0..=0xDF => (((first & 0x1F) << 6) | continuation(bytes, index + 1)?, 2),
            0xE0..=0xEF => (
                ((first & 0x0F) << 12) | (continuation(bytes, index + 1)? << 6) | continuation(bytes, index + 2)?,
                3,
            ),
            _ => bail!("the name has the byte {first:#04x} at {index}, which modified UTF-8 does not start a character with"),
        };
        units.push(unit);
        index += length;
    }
    match String::from_utf16(&units) {
        Ok(text) => Ok(text),
        Err(_) => bail!("the name has an unpaired surrogate"),
    }
}

/// The six bits of the continuation byte at `index`.
fn continuation(bytes: &[u8], index: usize) -> Result<u16> {
    match bytes.get(index) {
        Some(&byte) if byte & 0xC0 == 0x80 => Ok(u16::from(byte & 0x3F)),
        _ => bail!("the name has no continuation byte at {index}"),
    }
}

#[cfg(test)]
mod tests;
