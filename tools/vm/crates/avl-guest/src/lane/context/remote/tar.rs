//! A zip archive as one `tar` stream, which the `tar` of the remote container unpacks from its standard input.
//!
//! The stream has the `ustar` form: one header block of 512 bytes for each entry, the bytes of a file in blocks of 512
//! bytes after its header, and two empty blocks at the end. A header names an entry in 100 bytes, with up to 155 bytes
//! of its leading directories in the prefix field. The stream holds the directories and the regular files of the
//! archive with their permission bits. An entry of another kind and a name that the header cannot hold are refused,
//! because a project that lost an entry would fail a scenario far from its cause.

use std::fs::File;
use std::io::Read;
use std::path::Path;

#[cfg(test)]
mod tests;

/// The size of a block of the stream.
const BLOCK: usize = 512;

/// The longest name of a header, and the longest prefix of leading directories.
const NAME_LENGTH: usize = 100;
const PREFIX_LENGTH: usize = 155;

/// The permission bits of an entry of an archive that states none.
const FILE_MODE: u32 = 0o644;
const DIRECTORY_MODE: u32 = 0o755;

/// The type flags of a regular file and of a directory.
const REGULAR: u8 = b'0';
const DIRECTORY: u8 = b'5';

/// The entries of the zip archive `archive` as one `tar` stream, in the order of the archive.
pub(super) fn of_zip(archive: &Path) -> Result<Vec<u8>, String> {
    let mut zip = File::open(archive)
        .map_err(|error| error.to_string())
        .and_then(|file| zip::ZipArchive::new(file).map_err(|error| error.to_string()))?;
    let mut stream = Vec::new();
    for index in 0..zip.len() {
        let mut entry = zip.by_index(index).map_err(|error| format!("cannot read entry {index}: {error}"))?;
        let Some(relative) = entry.enclosed_name() else {
            return Err(format!("the entry {} leaves the archive", entry.name()));
        };
        let name = relative
            .to_str()
            .map(|name| name.trim_end_matches('/').to_owned())
            .ok_or_else(|| format!("the name of the entry {} is not UTF-8", entry.name()))?;
        if name.is_empty() {
            continue;
        }
        if entry.is_symlink() {
            return Err(format!("the entry {name} is a symbolic link, which the stream does not hold"));
        }
        if entry.is_dir() {
            let mode = entry.unix_mode().unwrap_or(DIRECTORY_MODE);
            stream.extend_from_slice(&header(&format!("{name}/"), mode, 0, DIRECTORY)?);
            continue;
        }
        let mut bytes = Vec::new();
        entry
            .read_to_end(&mut bytes)
            .map_err(|error| format!("cannot read the entry {name}: {error}"))?;
        let mode = entry.unix_mode().unwrap_or(FILE_MODE);
        stream.extend_from_slice(&header(&name, mode, bytes.len(), REGULAR)?);
        stream.extend_from_slice(&bytes);
        stream.resize(stream.len().next_multiple_of(BLOCK), 0);
    }
    stream.resize(stream.len() + 2 * BLOCK, 0);
    Ok(stream)
}

/// The header block of the entry `name` with the permission bits of `mode`, `size` bytes and the type flag `kind`.
fn header(name: &str, mode: u32, size: usize, kind: u8) -> Result<[u8; BLOCK], String> {
    let (prefix, name) = split(name).ok_or_else(|| format!("the name of the entry {name} is too long for a tar header"))?;
    let mut block = [0u8; BLOCK];
    block[..name.len()].copy_from_slice(name.as_bytes());
    octal(&mut block[100..108], u64::from(mode & 0o7777));
    octal(&mut block[108..116], 0);
    octal(&mut block[116..124], 0);
    octal(&mut block[124..136], size as u64);
    octal(&mut block[136..148], 0);
    block[156] = kind;
    block[257..263].copy_from_slice(b"ustar\0");
    block[263..265].copy_from_slice(b"00");
    block[345..345 + prefix.len()].copy_from_slice(prefix.as_bytes());
    // The checksum is the sum of the bytes of the block with the checksum field as eight spaces.
    block[148..156].fill(b' ');
    let sum: u32 = block.iter().map(|byte| u32::from(*byte)).sum();
    let digits = format!("{sum:06o}\0 ");
    block[148..156].copy_from_slice(digits.as_bytes());
    Ok(block)
}

/// `name` as the prefix and the name of a header: the whole name when it fits the name field, else a split at a `/`
/// that fits both fields. `None` when no split fits.
fn split(name: &str) -> Option<(&str, &str)> {
    if name.len() <= NAME_LENGTH {
        return Some(("", name));
    }
    name.match_indices('/')
        .map(|(index, _)| (&name[..index], &name[index + 1..]))
        .find(|(prefix, rest)| prefix.len() <= PREFIX_LENGTH && !rest.is_empty() && rest.len() <= NAME_LENGTH)
}

/// Writes `value` into `field` as octal digits with leading zeros, ended by a NUL byte.
fn octal(field: &mut [u8], value: u64) {
    let width = field.len() - 1;
    let digits = format!("{value:0width$o}");
    field[..width].copy_from_slice(&digits.as_bytes()[digits.len() - width..]);
    field[width] = 0;
}
