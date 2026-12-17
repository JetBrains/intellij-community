// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The block map and the hash of a published plugin zip, which the IDE reads for an incremental download.
//!
//! The chunks are a port of `FastCDCImpl` of `com.jetbrains.plugin.blockmap.core` 1.0.10: a content-defined chunking
//! with a gear hash, a normal size of 2 KiB, and two masks. Each hash is the Base64 SHA-256 of its bytes. The JSON is the
//! text that jackson-jr writes for `BlockMap` and `FileHash`: the property names in name order, and no whitespace. So
//! `blockmap.json` and `<zip>.hash.json` have the bytes of the Kotlin build.
//!
//! The deflated bytes of `<zip>.blockmap.zip` differ from the Kotlin build, which writes the entry with the Java
//! deflater and a zero DOS date. The entry `blockmap.json` has the same bytes.

use std::fs::{self, File};
use std::io::{self, BufReader, Bytes, Read as _, Write as _};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result};
use sha2::{Digest as _, Sha256};
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

/// The name of the only entry of `<zip>.blockmap.zip`.
const BLOCK_MAP_ENTRY: &str = "blockmap.json";
/// The digest of the chunks and of the file, as the Kotlin build names it.
const ALGORITHM: &str = "SHA-256";
const NORMAL_SIZE: usize = 2 * 1024;
const MIN_SIZE: usize = NORMAL_SIZE / 4;
const MAX_SIZE: usize = NORMAL_SIZE * 8;
/// The mask of the chunks below the normal size: `log2(NORMAL_SIZE) + 1` bits.
const MASK_SMALL: i32 = (1 << 12) - 1;
/// The mask of the chunks above the normal size: `log2(NORMAL_SIZE) - 1` bits.
const MASK_LARGE: i32 = (1 << 10) - 1;

/// The gear table of `FastCDCImpl`: 256 random 32-bit numbers.
#[rustfmt::skip]
#[expect(clippy::unreadable_literal, reason = "the numbers are those of FastCDCImpl, digit for digit")]
const TABLE: [i32; 256] = [
    1553318008, 574654857, 759734804, 310648967, 1393527547, 1195718329, 694400241, 1154184075, 1319583805, 1298164590,
    122602963, 989043992, 1918895050, 933636724, 1369634190, 1963341198, 1565176104, 1296753019, 1105746212, 1191982839,
    1195494369, 29065008, 1635524067, 722221599, 1355059059, 564669751, 1620421856, 1100048288, 1018120624, 1087284781,
    1723604070, 1415454125, 737834957, 1854265892, 1605418437, 1697446953, 973791659, 674750707, 1669838606, 320299026,
    1130545851, 1725494449, 939321396, 748475270, 554975894, 1651665064, 1695413559, 671470969, 992078781, 1935142196,
    1062778243, 1901125066, 1935811166, 1644847216, 744420649, 2068980838, 1988851904, 1263854878, 1979320293, 111370182,
    817303588, 478553825, 694867320, 685227566, 345022554, 2095989693, 1770739427, 165413158, 1322704750, 46251975,
    710520147, 700507188, 2104251000, 1350123687, 1593227923, 1756802846, 1179873910, 1629210470, 358373501, 807118919,
    751426983, 172199468, 174707988, 1951167187, 1328704411, 2129871494, 1242495143, 1793093310, 1721521010, 306195915,
    1609230749, 1992815783, 1790818204, 234528824, 551692332, 1930351755, 110996527, 378457918, 638641695, 743517326,
    368806918, 1583529078, 1767199029, 182158924, 1114175764, 882553770, 552467890, 1366456705, 934589400, 1574008098,
    1798094820, 1548210079, 821697741, 601807702, 332526858, 1693310695, 136360183, 1189114632, 506273277, 397438002,
    620771032, 676183860, 1747529440, 909035644, 142389739, 1991534368, 272707803, 1905681287, 1210958911, 596176677,
    1380009185, 1153270606, 1150188963, 1067903737, 1020928348, 978324723, 962376754, 1368724127, 1133797255, 1367747748,
    1458212849, 537933020, 1295159285, 2104731913, 1647629177, 1691336604, 922114202, 170715530, 1608833393, 62657989,
    1140989235, 381784875, 928003604, 449509021, 1057208185, 1239816707, 525522922, 476962140, 102897870, 132620570,
    419788154, 2095057491, 1240747817, 1271689397, 973007445, 1380110056, 1021668229, 12064370, 1186917580, 1017163094,
    597085928, 2018803520, 1795688603, 1722115921, 2015264326, 506263638, 1002517905, 1229603330, 1376031959, 763839898,
    1970623926, 1109937345, 524780807, 1976131071, 905940439, 1313298413, 772929676, 1578848328, 1108240025, 577439381,
    1293318580, 1512203375, 371003697, 308046041, 320070446, 1252546340, 568098497, 1341794814, 1922466690, 480833267,
    1060838440, 969079660, 1836468543, 2049091118, 2023431210, 383830867, 2112679659, 231203270, 1551220541, 1377927987,
    275637462, 2110145570, 1700335604, 738389040, 1688841319, 1506456297, 1243730675, 258043479, 599084776, 41093802,
    792486733, 1897397356, 28077829, 1520357900, 361516586, 1119263216, 209458355, 45979201, 363681532, 477245280,
    2107748241, 601938891, 244572459, 1689418013, 1141711990, 1485744349, 1181066840, 1950794776, 410494836, 1445347454,
    2137242950, 852679640, 1014566730, 1999335993, 1871390758, 1736439305, 231222289, 603972436, 783045542, 370384393,
    184356284, 709706295, 1453549767, 591603172, 768512391, 854125182,
];

/// One chunk of a file: the Base64 SHA-256 of its bytes, its start in the file, and its length.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Chunk {
    pub hash: String,
    pub offset: usize,
    pub length: usize,
}

/// Writes `<zip>.blockmap.zip` with the block map of `zip`, and `<zip>.hash.json` with the hash of `zip`, beside `zip`.
pub fn write_block_map(zip: &Path) -> Result<()> {
    let file = File::open(zip).with_context(|| format!("cannot read {}", zip.display()))?;
    let chunks = chunks(file).with_context(|| format!("cannot read {}", zip.display()))?;
    let block_map = sibling(zip, ".blockmap.zip");
    let output = File::create(&block_map).with_context(|| format!("cannot create {}", block_map.display()))?;
    let mut writer = ZipWriter::new(io::BufWriter::new(output));
    let options = SimpleFileOptions::default()
        .compression_method(zip::CompressionMethod::Deflated)
        .last_modified_time(zip::DateTime::default());
    writer
        .start_file(BLOCK_MAP_ENTRY, options)
        .and_then(|()| writer.write_all(block_map_json(&chunks).as_bytes()).map_err(Into::into))
        .and_then(|()| writer.finish())
        .and_then(|mut output| output.flush().map_err(Into::into))
        .with_context(|| format!("cannot write {}", block_map.display()))?;

    let digest = file_digest(zip)?;
    let hash = sibling(zip, ".hash.json");
    fs::write(&hash, hash_json(&digest)).with_context(|| format!("cannot write {}", hash.display()))
}

/// The path of `file` with `suffix` after its whole name.
fn sibling(file: &Path, suffix: &str) -> PathBuf {
    let mut name = file.as_os_str().to_owned();
    name.push(suffix);
    PathBuf::from(name)
}

fn file_digest(file: &Path) -> Result<String> {
    let mut input = File::open(file).with_context(|| format!("cannot read {}", file.display()))?;
    let mut digest = Sha256::new();
    let mut buffer = vec![0u8; 1 << 16];
    loop {
        let count = input.read(&mut buffer).with_context(|| format!("cannot read {}", file.display()))?;
        if count == 0 {
            return Ok(base64(&digest.finalize()));
        }
        digest.update(&buffer[..count]);
    }
}

/// The text of `blockmap.json`: `{"algorithm":…,"chunks":[{"hash":…,"length":…,"offset":…},…],"maxSize":…,…}`.
pub(crate) fn block_map_json(chunks: &[Chunk]) -> String {
    let chunks: Vec<String> = chunks
        .iter()
        .map(|chunk| {
            format!(
                "{{\"hash\":\"{}\",\"length\":{},\"offset\":{}}}",
                chunk.hash, chunk.length, chunk.offset
            )
        })
        .collect();
    format!(
        "{{\"algorithm\":\"{ALGORITHM}\",\"chunks\":[{}],\"maxSize\":{MAX_SIZE},\"minSize\":{MIN_SIZE},\"normalSize\":{NORMAL_SIZE}}}",
        chunks.join(",")
    )
}

/// The text of `<zip>.hash.json` of the Base64 SHA-256 `digest` of the zip.
pub(crate) fn hash_json(digest: &str) -> String {
    format!("{{\"algorithm\":\"{ALGORITHM}\",\"hash\":\"{digest}\"}}")
}

/// The bytes of a file, one at a time, with the byte after the last one read, as `FastCDCImpl` reads its stream.
struct Source<R: io::Read> {
    bytes: Bytes<BufReader<R>>,
    current: Option<u8>,
}

impl<R: io::Read> Source<R> {
    fn advance(&mut self) -> io::Result<()> {
        self.current = self.bytes.next().transpose()?;
        Ok(())
    }

    /// Moves bytes into `buffer` until it holds `length` bytes or the file ends. It stops after a byte whose gear hash
    /// has no bit of `mask`, and returns whether the chunk ends: at such a byte, or at the end of the file.
    fn find_cut(&mut self, buffer: &mut Vec<u8>, mask: i32, length: usize) -> io::Result<bool> {
        let mut hash: i32 = 0;
        while buffer.len() < length {
            let Some(byte) = self.current else { break };
            buffer.push(byte);
            hash = (hash >> 1).wrapping_add(TABLE[usize::from(byte)]);
            self.advance()?;
            if hash & mask == 0 {
                return Ok(true);
            }
        }
        Ok(self.current.is_none())
    }
}

/// The chunks of `input` in file order. An empty input has no chunk.
pub(crate) fn chunks(input: impl io::Read) -> io::Result<Vec<Chunk>> {
    let mut source = Source {
        bytes: BufReader::new(input).bytes(),
        current: None,
    };
    source.advance()?;
    let mut result = Vec::new();
    let mut offset = 0;
    let mut buffer = Vec::with_capacity(MAX_SIZE);
    while source.current.is_some() {
        buffer.clear();
        while buffer.len() < MIN_SIZE {
            let Some(byte) = source.current else { break };
            buffer.push(byte);
            source.advance()?;
        }
        // A chunk below the minimum ends the file. Else the small mask looks for a cut below the normal size, and then the
        // large mask below the maximum size. Without a cut the chunk has the maximum size.
        if buffer.len() == MIN_SIZE && !source.find_cut(&mut buffer, MASK_SMALL, NORMAL_SIZE)? {
            source.find_cut(&mut buffer, MASK_LARGE, MAX_SIZE)?;
        }
        result.push(Chunk {
            hash: base64(&Sha256::digest(&buffer)),
            offset,
            length: buffer.len(),
        });
        offset += buffer.len();
    }
    Ok(result)
}

/// The standard Base64 of `bytes` with padding, as `java.util.Base64.getEncoder` writes it.
///
/// It is written by hand, because a crate dependency changes the lock of the workspace for 20 lines.
pub(crate) fn base64(bytes: &[u8]) -> String {
    const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for group in bytes.chunks(3) {
        let value = group
            .iter()
            .enumerate()
            .fold(0u32, |value, (index, byte)| value | u32::from(*byte) << (16 - 8 * index));
        for index in 0..4 {
            if index <= group.len() {
                out.push(char::from(ALPHABET[(value >> (18 - 6 * index)) as usize & 63]));
            } else {
                out.push('=');
            }
        }
    }
    out
}

#[cfg(test)]
mod tests;
