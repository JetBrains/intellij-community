// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The code signature of a native file: the kind of the file, whether it carries a signature, and the fingerprint of the
//! certificate that signed it.
//!
//! A macOS file is a Mach-O binary, thin or universal. Its signature is the CMS blob of the code signature superblob that
//! `LC_CODE_SIGNATURE` names. A Windows file is a PE file. Its signature is the PKCS #7 `SignedData` of the certificate
//! table, the security directory of the optional header. Both are CMS `SignedData`. The signer certificate is the one
//! whose issuer and serial number the first signer info names. Its fingerprint is the SHA-256 digest of its DER bytes.
//!
//! The native files tool signs and checks its outputs with this crate. The installer checks find the unsigned native
//! entries of the jars of a home with it.

use std::borrow::Cow;

use anyhow::{Context as _, bail};
use sha2::{Digest as _, Sha256};

/// The file kinds that a signing client signs.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Kind {
    /// A Mach-O executable, dynamic library or bundle. Only these types carry a code signature.
    Mac,
    /// A `.exe` or `.dll` file.
    Windows,
    /// A PowerShell script (`.ps1`) under `bin/`.
    PowerShell,
}

/// The signature state of a file that [`kind`], [`home_kind`] or [`candidate_kind`] accepts.
#[derive(Debug, Eq, PartialEq)]
pub enum State<'a> {
    /// The file carries no CMS signature. An ad hoc signature of a Mach-O binary has none, and a Mach-O executable
    /// without the hardened runtime flag (`CS_RUNTIME`) is unsigned too.
    Unsigned,
    /// The CMS `SignedData` of each architecture of a Mach-O binary, of a PE file, or of a PowerShell script.
    Signed(Vec<Cow<'a, [u8]>>),
}

/// The kind of the file `name` with the bytes `data`, or `None` for a file that no signing client signs.
///
/// The content decides a macOS file, as the build scripts decide it: a Mach-O object file is not one. The name decides a
/// Windows file, as the build scripts select the files of a Windows distribution by their extension.
pub fn kind(name: &str, data: &[u8]) -> anyhow::Result<Option<Kind>> {
    if let Some(slices) = mach_o_slices(data)? {
        let signable = slices.iter().any(|slice| slice.signable);
        return Ok(signable.then_some(Kind::Mac));
    }
    Ok((name.ends_with(".exe") || name.ends_with(".dll")).then_some(Kind::Windows))
}

/// The kind of a loose file at `relative_path` below an IDE home, with the bytes `data`.
///
/// In addition to [`kind`], `.ps1` scripts under `bin/` are [`Kind::PowerShell`], matching
/// `WindowsDistributionBuilder.signWindowsBinaries`. A file of a framework is [`Kind::Mac`] or has no kind, see
/// [`is_in_framework`].
pub fn home_kind(relative_path: &str, data: &[u8]) -> anyhow::Result<Option<Kind>> {
    if is_in_framework(relative_path) {
        return kind("", data);
    }
    if is_bin_powershell(relative_path) {
        return Ok(Some(Kind::PowerShell));
    }
    let name = relative_path.rsplit('/').next().unwrap_or(relative_path);
    kind(name, data)
}

/// The kind of a signing candidate `name` with the bytes `data`, including `.ps1` candidates selected from `bin/`.
pub fn candidate_kind(name: &str, data: &[u8]) -> anyhow::Result<Option<Kind>> {
    if name.ends_with(".ps1") {
        return Ok(Some(Kind::PowerShell));
    }
    kind(name, data)
}

/// The length of the head that [`may_have_kind`] reads.
pub const HEAD_LENGTH: usize = 4;

/// Whether [`kind`] can accept the file `name` whose first bytes are `head`. A caller that reads the head of each file
/// first reads the whole file only when this returns true.
///
/// A head shorter than [`HEAD_LENGTH`] is the whole file.
pub fn may_have_kind(name: &str, head: &[u8]) -> bool {
    if name.ends_with(".exe") || name.ends_with(".dll") {
        return true;
    }
    matches!(be32(head, 0), Some(FAT_MAGIC | FAT_MAGIC_64)) || matches!(le32(head, 0), Some(MH_MAGIC | MH_MAGIC_64))
}

/// Whether [`home_kind`] can accept the loose home file at `relative_path` whose first bytes are `head`.
pub fn may_have_home_kind(relative_path: &str, head: &[u8]) -> bool {
    if is_in_framework(relative_path) {
        return may_have_kind("", head);
    }
    if is_bin_powershell(relative_path) {
        return true;
    }
    let name = relative_path.rsplit('/').next().unwrap_or(relative_path);
    may_have_kind(name, head)
}

/// Whether a directory of the slash path `relative_path` is a macOS framework, `*.framework`.
///
/// The signature of a framework seals each file of it. A Windows signature changes the file and makes the signature of
/// the framework invalid, so a loose `.exe`, `.dll` or `.ps1` file of a framework must stay as it is. A Mach-O binary of
/// a framework still needs its own signature.
pub fn is_in_framework(relative_path: &str) -> bool {
    relative_path.rsplit('/').skip(1).any(|directory| directory.ends_with(".framework"))
}

fn is_bin_powershell(relative_path: &str) -> bool {
    relative_path.starts_with("bin/") && relative_path.ends_with(".ps1")
}

/// The signature state of a file of the kind `kind`.
///
/// A Mach-O binary is signed only when each architecture carries a CMS signature, and an executable must also set the
/// hardened runtime flag (`CS_RUNTIME`). A Windows file must be a PE file. A PowerShell script is signed when it ends
/// with an Authenticode `# SIG # Begin signature block` holding Base64 CMS `SignedData`.
pub fn state(kind: Kind, data: &[u8]) -> anyhow::Result<State<'_>> {
    let signatures = match kind {
        Kind::Mac => {
            let slices = mach_o_slices(data)?.context("the file is not a Mach-O binary")?;
            let mut signatures = Vec::with_capacity(slices.len());
            for slice in slices {
                if slice.executable && !slice.hardened_runtime {
                    return Ok(State::Unsigned);
                }
                match slice.signature {
                    Some(signature) => signatures.push(Cow::Borrowed(signature)),
                    None => return Ok(State::Unsigned),
                }
            }
            signatures
        }
        Kind::Windows => match pe_signature(data)? {
            Some(signature) => vec![Cow::Borrowed(signature)],
            None => return Ok(State::Unsigned),
        },
        Kind::PowerShell => match powershell_signature(data)? {
            Some(signature) => vec![Cow::Owned(signature)],
            None => return Ok(State::Unsigned),
        },
    };
    Ok(State::Signed(signatures))
}

/// The lowercase hex SHA-256 fingerprint of the certificate that signed the CMS `SignedData` `cms`.
pub fn signer_fingerprint(cms: &[u8]) -> anyhow::Result<String> {
    let certificate = signer_certificate(cms).context("cannot read the CMS signature")?;
    Ok(hex(&Sha256::digest(certificate)))
}

fn hex(bytes: &[u8]) -> String {
    use std::fmt::Write as _;
    bytes.iter().fold(String::with_capacity(bytes.len() * 2), |mut text, byte| {
        let _ = write!(text, "{byte:02x}");
        text
    })
}

/// One architecture of a Mach-O binary.
struct Slice<'a> {
    /// Whether the file type is an executable, a dynamic library or a bundle.
    signable: bool,
    /// Whether the file type is an executable (`MH_EXECUTE`), which requires the hardened runtime flag (`CS_RUNTIME`).
    executable: bool,
    /// Whether the code directory carries the hardened runtime flag (`CS_RUNTIME`).
    hardened_runtime: bool,
    /// The CMS blob of the code signature, absent without a signature and for an ad hoc one.
    signature: Option<&'a [u8]>,
}

const FAT_MAGIC: u32 = 0xcafe_babe;
const FAT_MAGIC_64: u32 = 0xcafe_babf;
const MH_MAGIC: u32 = 0xfeed_face;
const MH_MAGIC_64: u32 = 0xfeed_facf;
const MH_EXECUTE: u32 = 2;
const MH_DYLIB: u32 = 6;
const MH_BUNDLE: u32 = 8;
const LC_CODE_SIGNATURE: u32 = 0x1d;
const CSMAGIC_EMBEDDED_SIGNATURE: u32 = 0xfade_0cc0;
const CSMAGIC_CODEDIRECTORY: u32 = 0xfade_0c02;
const CSMAGIC_BLOBWRAPPER: u32 = 0xfade_0b01;
const CSSLOT_CODEDIRECTORY: u32 = 0;
const CSSLOT_SIGNATURESLOT: u32 = 0x10000;
const CS_RUNTIME: u32 = 0x10000;

/// The architectures of a Mach-O binary, or `None` when `data` is not one.
///
/// A universal binary starts with the big-endian magic of `fat_header`. A Java class file starts with the same magic
/// `0xCAFEBABE`, and its next word is the class file version, 45 or more. So a header with more than 20 architectures is
/// not a Mach-O binary, as `file(1)` decides it. Only a little-endian thin binary is
/// read, because every Mach-O target of a distribution is little-endian.
fn mach_o_slices(data: &[u8]) -> anyhow::Result<Option<Vec<Slice<'_>>>> {
    let Some(magic) = be32(data, 0) else { return Ok(None) };
    if magic == FAT_MAGIC || magic == FAT_MAGIC_64 {
        let count = be32(data, 4).context("a truncated universal header")? as usize;
        if count == 0 || count > 20 {
            return Ok(None);
        }
        // `fat_arch` has the offset and the size after the CPU type and subtype, in 32 bits, and `fat_arch_64` in 64 bits.
        let entry_size = if magic == FAT_MAGIC { 20 } else { 32 };
        let mut slices = Vec::with_capacity(count);
        for index in 0..count {
            let entry = 8 + index * entry_size;
            let (offset, size) = if magic == FAT_MAGIC {
                (be32(data, entry + 8).map(u64::from), be32(data, entry + 12).map(u64::from))
            } else {
                (be64(data, entry + 8), be64(data, entry + 16))
            };
            let (Some(offset), Some(size)) = (offset, size) else {
                bail!("a truncated universal header")
            };
            let slice = slice_of(data, offset, size).with_context(|| format!("the architecture {index} lies outside the file"))?;
            slices.push(thin_slice(slice).with_context(|| format!("the architecture {index}"))?);
        }
        return Ok(Some(slices));
    }
    if le32(data, 0) == Some(MH_MAGIC) || le32(data, 0) == Some(MH_MAGIC_64) {
        return Ok(Some(vec![thin_slice(data)?]));
    }
    Ok(None)
}

fn thin_slice(data: &[u8]) -> anyhow::Result<Slice<'_>> {
    let header_size = match le32(data, 0) {
        Some(MH_MAGIC) => 28,
        Some(MH_MAGIC_64) => 32,
        _ => bail!("not a little-endian Mach-O binary"),
    };
    let file_type = le32(data, 12).context("a truncated Mach-O header")?;
    let command_count = le32(data, 16).context("a truncated Mach-O header")?;
    let mut offset = header_size;
    let mut signature = None;
    let mut hardened_runtime = false;
    for _ in 0..command_count {
        let (Some(command), Some(size)) = (le32(data, offset), le32(data, offset + 4)) else {
            bail!("a truncated load command at {offset}")
        };
        if size < 8 {
            bail!("a load command of {size} bytes at {offset}");
        }
        if command == LC_CODE_SIGNATURE {
            let (Some(data_offset), Some(data_size)) = (le32(data, offset + 8), le32(data, offset + 12)) else {
                bail!("a truncated LC_CODE_SIGNATURE")
            };
            let blob = slice_of(data, u64::from(data_offset), u64::from(data_size)).context("the code signature lies outside the file")?;
            (signature, hardened_runtime) = parse_code_signature(blob)?;
        }
        offset += size as usize;
    }
    Ok(Slice {
        signable: matches!(file_type, MH_EXECUTE | MH_DYLIB | MH_BUNDLE),
        executable: file_type == MH_EXECUTE,
        hardened_runtime,
        signature,
    })
}

/// The CMS blob and hardened runtime flag (`CS_RUNTIME`) of a code signature superblob.
///
/// The CMS blob is `None` for an ad hoc signature, whose blob is empty or absent.
fn parse_code_signature(superblob: &[u8]) -> anyhow::Result<(Option<&[u8]>, bool)> {
    if be32(superblob, 0) != Some(CSMAGIC_EMBEDDED_SIGNATURE) {
        bail!("the code signature is not an embedded signature superblob");
    }
    let count = be32(superblob, 8).context("a truncated code signature")?;
    let mut cms = None;
    let mut hardened_runtime = false;
    for index in 0..count as usize {
        let (Some(slot), Some(offset)) = (be32(superblob, 12 + index * 8), be32(superblob, 16 + index * 8)) else {
            bail!("a truncated code signature index")
        };
        let offset = offset as usize;
        if slot == CSSLOT_CODEDIRECTORY {
            if be32(superblob, offset) != Some(CSMAGIC_CODEDIRECTORY) {
                bail!("the code directory slot holds no code directory");
            }
            let length = be32(superblob, offset + 4).context("a truncated code directory")? as usize;
            let directory = superblob
                .get(offset..offset + length)
                .context("the code directory lies outside the code signature")?;
            if let Some(flags) = be32(directory, 12) {
                hardened_runtime = (flags & CS_RUNTIME) != 0;
            }
        } else if slot == CSSLOT_SIGNATURESLOT {
            if be32(superblob, offset) != Some(CSMAGIC_BLOBWRAPPER) {
                bail!("the signature slot holds no blob wrapper");
            }
            let length = be32(superblob, offset + 4).context("a truncated blob wrapper")? as usize;
            let blob = superblob
                .get(offset + 8..offset + length.max(8))
                .context("the blob wrapper lies outside the code signature")?;
            cms = (!blob.is_empty()).then_some(blob);
        }
    }
    Ok((cms, hardened_runtime))
}

const IMAGE_DIRECTORY_ENTRY_SECURITY: usize = 4;
const WIN_CERT_TYPE_PKCS_SIGNED_DATA: u16 = 2;

/// The PKCS #7 `SignedData` of the certificate table of a PE file, or `None` for a PE file without one.
fn pe_signature(data: &[u8]) -> anyhow::Result<Option<&[u8]>> {
    if data.get(..2) != Some(b"MZ") {
        bail!("the file is not a PE file");
    }
    let pe = le32(data, 0x3c).context("a truncated DOS header")? as usize;
    if data.get(pe..pe + 4) != Some(b"PE\0\0") {
        bail!("the file is not a PE file");
    }
    let optional = pe + 24;
    let directories = match le16(data, optional) {
        Some(0x10b) => optional + 96,
        Some(0x20b) => optional + 112,
        _ => bail!("an unknown optional header magic"),
    };
    let entry = directories + IMAGE_DIRECTORY_ENTRY_SECURITY * 8;
    let (Some(offset), Some(size)) = (le32(data, entry), le32(data, entry + 4)) else {
        bail!("a truncated optional header")
    };
    if offset == 0 || size == 0 {
        return Ok(None);
    }
    let table = slice_of(data, u64::from(offset), u64::from(size)).context("the certificate table lies outside the file")?;
    let length = le32(table, 0).context("a truncated certificate table")? as usize;
    if le16(table, 6) != Some(WIN_CERT_TYPE_PKCS_SIGNED_DATA) {
        bail!("the certificate table holds no PKCS #7 signature");
    }
    let signature = table.get(8..length).context("the certificate lies outside the certificate table")?;
    Ok(Some(signature))
}

const PS_BEGIN_SIGNATURE: &str = "# SIG # Begin signature block";
const PS_END_SIGNATURE: &str = "# SIG # End signature block";

/// The PKCS #7 `SignedData` of a PowerShell script's `# SIG # Begin signature block`, or `None` when unsigned.
fn powershell_signature(data: &[u8]) -> anyhow::Result<Option<Vec<u8>>> {
    let text = decode_script_text(data)?;
    let mut lines = text.lines().map(|line| line.strip_suffix('\r').unwrap_or(line));
    let mut in_block = false;
    let mut encoded = String::new();
    for line in &mut lines {
        if !in_block {
            if line == PS_BEGIN_SIGNATURE {
                in_block = true;
            }
            continue;
        }
        if line == PS_END_SIGNATURE {
            if encoded.is_empty() {
                bail!("the PowerShell signature block is empty");
            }
            let der = decode_base64(&encoded).context("the PowerShell signature block is not valid base64")?;
            return Ok(Some(der));
        }
        let payload = line
            .strip_prefix("# ")
            .with_context(|| format!("unexpected line in PowerShell signature block: {line:?}"))?;
        encoded.push_str(payload.trim());
    }
    if in_block {
        bail!("the PowerShell signature block has no end marker");
    }
    Ok(None)
}

fn decode_script_text(data: &[u8]) -> anyhow::Result<Cow<'_, str>> {
    if let Some(rest) = data.strip_prefix(&[0xff, 0xfe]) {
        return decode_utf16(rest, u16::from_le_bytes).map(Cow::Owned);
    }
    if let Some(rest) = data.strip_prefix(&[0xfe, 0xff]) {
        return decode_utf16(rest, u16::from_be_bytes).map(Cow::Owned);
    }
    let rest = data.strip_prefix(&[0xef, 0xbb, 0xbf]).unwrap_or(data);
    std::str::from_utf8(rest)
        .map(Cow::Borrowed)
        .context("the PowerShell script is not valid UTF-8")
}

fn decode_utf16(bytes: &[u8], decode: fn([u8; 2]) -> u16) -> anyhow::Result<String> {
    let (pairs, remainder) = bytes.as_chunks::<2>();
    if !remainder.is_empty() {
        bail!("the UTF-16 PowerShell script has an odd byte length");
    }
    let units: Vec<u16> = pairs.iter().map(|pair| decode(*pair)).collect();
    String::from_utf16(&units).context("the PowerShell script is not valid UTF-16")
}

/// Decodes standard Base64 text. It is written by hand, because no locked crate decodes Base64 and a crate dependency
/// would re-key every action tool that links `nativesig`.
fn decode_base64(text: &str) -> anyhow::Result<Vec<u8>> {
    let bytes = text.as_bytes();
    let (chunks, remainder) = bytes.as_chunks::<4>();
    if !remainder.is_empty() {
        bail!("base64 length {} is not a multiple of 4", bytes.len());
    }
    let mut out = Vec::with_capacity(chunks.len() * 3);
    for (index, chunk) in chunks.iter().enumerate() {
        let mut values = [0_u8; 4];
        let mut padding = 0_usize;
        for (position, &byte) in chunk.iter().enumerate() {
            if byte == b'=' {
                if position < 2 || (index + 1) * 4 != bytes.len() {
                    bail!("unexpected base64 padding");
                }
                padding += 1;
                values[position] = 0;
            } else {
                if padding > 0 {
                    bail!("unexpected base64 padding");
                }
                values[position] = match byte {
                    b'A'..=b'Z' => byte - b'A',
                    b'a'..=b'z' => byte - b'a' + 26,
                    b'0'..=b'9' => byte - b'0' + 52,
                    b'+' => 62,
                    b'/' => 63,
                    _ => bail!("invalid base64 byte {byte:#04x}"),
                };
            }
        }
        let group = (u32::from(values[0]) << 18) | (u32::from(values[1]) << 12) | (u32::from(values[2]) << 6) | u32::from(values[3]);
        out.push(((group >> 16) & 0xff) as u8);
        if padding < 2 {
            out.push(((group >> 8) & 0xff) as u8);
        }
        if padding == 0 {
            out.push((group & 0xff) as u8);
        }
    }
    Ok(out)
}

fn slice_of(data: &[u8], offset: u64, size: u64) -> Option<&[u8]> {
    let start = usize::try_from(offset).ok()?;
    let end = start.checked_add(usize::try_from(size).ok()?)?;
    data.get(start..end)
}

fn be32(data: &[u8], at: usize) -> Option<u32> {
    Some(u32::from_be_bytes(data.get(at..at + 4)?.try_into().ok()?))
}

fn be64(data: &[u8], at: usize) -> Option<u64> {
    Some(u64::from_be_bytes(data.get(at..at + 8)?.try_into().ok()?))
}

fn le32(data: &[u8], at: usize) -> Option<u32> {
    Some(u32::from_le_bytes(data.get(at..at + 4)?.try_into().ok()?))
}

fn le16(data: &[u8], at: usize) -> Option<u16> {
    Some(u16::from_le_bytes(data.get(at..at + 2)?.try_into().ok()?))
}

/// The DER bytes of the certificate of the first signer info of the CMS `SignedData` `cms`.
///
/// The signer info must name its certificate by the issuer and the serial number, as Apple codesign and Authenticode
/// do. A signer named by a subject key identifier is refused.
fn signer_certificate(cms: &[u8]) -> anyhow::Result<&[u8]> {
    let content_info = Reader::new(cms).expect(SEQUENCE)?;
    let mut fields = Reader::new(content_info.content);
    fields.expect(OBJECT_IDENTIFIER)?;
    let explicit = fields.expect(CONTEXT_0)?;
    let signed_data = Reader::new(explicit.content).expect(SEQUENCE)?;
    let mut fields = Reader::new(signed_data.content);
    fields.expect(INTEGER)?;
    fields.expect(SET)?;
    fields.expect(SEQUENCE)?;
    let mut certificates = Vec::new();
    let mut next = fields.read()?;
    if next.tag == CONTEXT_0 {
        let mut reader = Reader::new(next.content);
        while !reader.is_empty() {
            certificates.push(reader.expect(SEQUENCE)?);
        }
        next = fields.read()?;
    }
    if next.tag == CONTEXT_1 {
        next = fields.read()?;
    }
    if next.tag != SET {
        bail!("the signed data holds no signer infos");
    }
    let signer = Reader::new(next.content)
        .expect(SEQUENCE)
        .context("the signed data holds no signer info")?;
    let mut fields = Reader::new(signer.content);
    fields.expect(INTEGER)?;
    let sid = fields.read()?;
    if sid.tag != SEQUENCE {
        bail!("the signer info names its certificate by a subject key identifier");
    }
    let mut sid_fields = Reader::new(sid.content);
    let issuer = sid_fields.expect(SEQUENCE)?.raw;
    let serial = sid_fields.expect(INTEGER)?.raw;
    for certificate in certificates {
        let tbs = Reader::new(certificate.content).expect(SEQUENCE)?;
        let mut fields = Reader::new(tbs.content);
        let mut field = fields.read()?;
        if field.tag == CONTEXT_0 {
            field = fields.read()?;
        }
        if field.tag != INTEGER || field.raw != serial {
            continue;
        }
        fields.expect(SEQUENCE)?;
        if fields.expect(SEQUENCE)?.raw == issuer {
            return Ok(certificate.raw);
        }
    }
    bail!("the signed data holds no certificate of its signer")
}

const INTEGER: u8 = 0x02;
const OBJECT_IDENTIFIER: u8 = 0x06;
const SEQUENCE: u8 = 0x30;
const SET: u8 = 0x31;
const CONTEXT_0: u8 = 0xa0;
const CONTEXT_1: u8 = 0xa1;

/// One element of a BER encoding.
struct Element<'a> {
    tag: u8,
    /// The content octets. An element of indefinite length holds its children without the end-of-contents octets.
    content: &'a [u8],
    /// The whole element: the identifier, the length and the content octets.
    raw: &'a [u8],
}

/// A reader of the BER subset of a CMS signature: tags of one octet, definite lengths of up to four octets, and the
/// indefinite length of a constructed element, which Apple codesign writes. It is written by hand, because no locked
/// crate reads BER and the tool reads four structures of it.
struct Reader<'a> {
    data: &'a [u8],
}

impl<'a> Reader<'a> {
    const fn new(data: &'a [u8]) -> Self {
        Self { data }
    }

    const fn is_empty(&self) -> bool {
        self.data.is_empty()
    }

    fn expect(&mut self, tag: u8) -> anyhow::Result<Element<'a>> {
        let element = self.read()?;
        if element.tag != tag {
            bail!("expected the tag {tag:#04x}, but got {:#04x}", element.tag);
        }
        Ok(element)
    }

    fn read(&mut self) -> anyhow::Result<Element<'a>> {
        let data = self.data;
        let (&tag, rest) = data.split_first().context("a truncated element")?;
        if tag & 0x1f == 0x1f {
            bail!("a tag of more than one octet");
        }
        let (&first, rest) = rest.split_first().context("a truncated length")?;
        let header = data.len() - rest.len();
        let (content, header, trailer) = if first == 0x80 {
            if tag & 0x20 == 0 {
                bail!("a primitive element of indefinite length");
            }
            let mut children = Reader::new(rest);
            loop {
                if children.data.starts_with(&[0, 0]) {
                    break;
                }
                children.read()?;
            }
            (&rest[..rest.len() - children.data.len()], header, 2)
        } else if first & 0x80 == 0 {
            (rest.get(..usize::from(first)).context("a truncated content")?, header, 0)
        } else {
            let count = usize::from(first & 0x7f);
            if count > 4 {
                bail!("a length of {count} octets");
            }
            let octets = rest.get(..count).context("a truncated length")?;
            let length = octets.iter().fold(0_usize, |length, octet| (length << 8) | usize::from(*octet));
            let content = rest.get(count..count + length).context("a truncated content")?;
            (content, header + count, 0)
        };
        let total = header + content.len() + trailer;
        self.data = &data[total..];
        Ok(Element {
            tag,
            content,
            raw: &data[..total],
        })
    }
}

#[cfg(test)]
mod tests;
