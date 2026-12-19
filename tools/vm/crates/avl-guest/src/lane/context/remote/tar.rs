//! A zip archive, or files of this machine, as one `tar` stream, which the `tar` of the remote container unpacks from
//! its standard input.
//!
//! The stream has the `ustar` form: one header block of 512 bytes for each entry, the bytes of a file in blocks of 512
//! bytes after its header, and two empty blocks at the end. A header names an entry in 100 bytes, with up to 155 bytes
//! of its leading directories in the prefix field. The stream holds the directories and the regular files of the
//! archive with their permission bits. An entry of another kind and a name that the header cannot hold are refused,
//! because a project that lost an entry would fail a scenario far from its cause.
//!
//! A stream of files of this machine holds what a symbolic link names, because the files of a build are links into
//! its output tree. One kind of link stays a link: a relative one that names a place below the directory that holds
//! it. A store of packages links each package to its dependencies in this way, and a copy of what such a link names
//! would lose the dependencies of the dependency. A directory behind a link that the stream follows is a tree of its
//! own for the links below it. The account of the remote container owns the copy, so each directory gets the mode 755,
//! and each file the mode 755 or 644 by its owner execute bit. A read-only tree could not be removed there.
//!
//! A stream of files also holds a name or a link that is too long for its field of the header. An extended header
//! before the entry states the whole text, in the `pax` form, which the `tar` of the remote container reads.

use std::fs::{self, File};
use std::io::Read;
use std::os::unix::fs::PermissionsExt;
use std::path::{Component, Path, PathBuf};

use crate::lane::context::real_path;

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

/// The permission bits of a file of this machine that its owner can execute.
const EXECUTABLE_MODE: u32 = 0o755;

/// The permission bits of a symbolic link, which no reader uses.
const LINK_MODE: u32 = 0o777;

/// The type flags of a regular file, of a symbolic link, of a directory, and of the extended header of the next entry.
const REGULAR: u8 = b'0';
const LINK: u8 = b'2';
const DIRECTORY: u8 = b'5';
const EXTENDED: u8 = b'x';

/// The name in the header of an extended header, and in the header of an entry whose name the extended header states.
const EXTENDED_NAME: &str = "PaxHeader";

/// The entries of the zip archive `archive` as one `tar` stream, in the order of the archive.
pub(super) fn of_zip(archive: &Path) -> Result<Vec<u8>, String> {
    let mut zip = File::open(archive)
        .map_err(|error| error.to_string())
        .and_then(|file| zip::ZipArchive::new(file).map_err(|error| error.to_string()))?;
    let mut stream = Vec::new();
    for index in 0..zip.len() {
        let mut entry = zip.by_index(index).map_err(|error| format!("cannot read entry {index}: {error}"))?;
        let Some(relative) = entry.enclosed_name() else {
            let name = entry.name().map_err(|error| format!("cannot read entry {index}: {error}"))?;
            return Err(format!("the entry {name} leaves the archive"));
        };
        let name = if let Some(name) = relative.to_str() {
            name.trim_end_matches('/').to_owned()
        } else {
            let name = entry.name().map_err(|error| format!("cannot read entry {index}: {error}"))?;
            return Err(format!("the name of the entry {name} is not UTF-8"));
        };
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

/// A file or a directory of this machine, and the name of its entry at the top of a stream.
pub(super) struct Source<'a> {
    pub name: &'a str,
    pub path: &'a Path,
}

/// One entry of a stream of files: its header blocks, and for a regular file its path and its size.
struct Entry {
    headers: Vec<u8>,
    file: Option<(PathBuf, u64)>,
}

/// The files and the directories of `sources` as one `tar` stream. A directory gives its tree, in the order of the
/// file names. The module documentation states the links and the modes.
pub(super) fn of_files(sources: &[Source<'_>]) -> Result<Vec<u8>, String> {
    let mut entries = Vec::new();
    for source in sources {
        collect(source.path, source.path, source.name, &mut Vec::new(), &mut entries)?;
    }
    // The whole size first, so the stream of a large program is one allocation.
    let size: u64 = entries
        .iter()
        .map(|entry| entry.headers.len() as u64 + entry.file.as_ref().map_or(0, |(_, size)| size.next_multiple_of(BLOCK as u64)))
        .sum();
    let capacity = usize::try_from(size).map_err(|error| format!("the files are too large for one stream: {error}"))? + 2 * BLOCK;
    let mut stream = Vec::with_capacity(capacity);
    for entry in &entries {
        stream.extend_from_slice(&entry.headers);
        let Some((path, size)) = &entry.file else {
            continue;
        };
        // The file goes straight into the stream, so a large program has no second copy in memory.
        let copied = File::open(path)
            .and_then(|mut file| std::io::copy(&mut file, &mut stream))
            .map_err(|error| format!("cannot read {}: {error}", path.display()))?;
        if copied != *size {
            return Err(format!("{} changed its size during the read", path.display()));
        }
        stream.resize(stream.len().next_multiple_of(BLOCK), 0);
    }
    stream.resize(stream.len() + 2 * BLOCK, 0);
    Ok(stream)
}

/// Adds the entry `name` of `path` to `entries`, and for a directory the entries of its tree.
///
/// `top` is the directory whose tree holds `path`: the source, or the nearest directory behind a link that the stream
/// follows. `followed` holds the real path of each such directory above `path`, so a link to one of them is refused
/// and not followed without an end.
fn collect(top: &Path, path: &Path, name: &str, followed: &mut Vec<PathBuf>, entries: &mut Vec<Entry>) -> Result<(), String> {
    let cannot_read = |error: std::io::Error| format!("cannot read {}: {error}", path.display());
    let is_link = fs::symlink_metadata(path).map_err(cannot_read)?.is_symlink();
    if is_link && path != top {
        let target = fs::read_link(path).map_err(cannot_read)?;
        if stays_below(top, path, &target) {
            let target = target
                .to_str()
                .ok_or_else(|| format!("the target of the link {} is not UTF-8", path.display()))?;
            entries.push(Entry {
                headers: headers(name, LINK_MODE, 0, LINK, target),
                file: None,
            });
            return Ok(());
        }
    }
    let metadata = fs::metadata(path).map_err(cannot_read)?;
    if metadata.is_file() {
        let executable = metadata.permissions().mode() & 0o100 != 0;
        let mode = if executable { EXECUTABLE_MODE } else { FILE_MODE };
        let length = usize::try_from(metadata.len()).map_err(|error| format!("{} is too large for one stream: {error}", path.display()))?;
        entries.push(Entry {
            headers: headers(name, mode, length, REGULAR, ""),
            file: Some((path.to_path_buf(), metadata.len())),
        });
        return Ok(());
    }
    if !metadata.is_dir() {
        return Err(format!(
            "{} is no file and no directory, and the stream holds no other kind",
            path.display()
        ));
    }
    let own_tree = is_link || path == top;
    if own_tree {
        let real = real_path(path).map_err(|refusal| refusal.message)?;
        if followed.contains(&real) {
            return Err(format!("{} is a link to a directory that holds it", path.display()));
        }
        followed.push(real);
    }
    entries.push(Entry {
        headers: headers(&format!("{name}/"), DIRECTORY_MODE, 0, DIRECTORY, ""),
        file: None,
    });
    let mut children = fs::read_dir(path)
        .and_then(|children| {
            children
                .map(|child| child.map(|child| child.file_name()))
                .collect::<Result<Vec<_>, _>>()
        })
        .map_err(cannot_read)?;
    children.sort();
    for child in children {
        let child_path = path.join(&child);
        let child = child
            .to_str()
            .ok_or_else(|| format!("the name of {} is not UTF-8", child_path.display()))?;
        collect(
            if is_link { path } else { top },
            &child_path,
            &format!("{name}/{child}"),
            followed,
            entries,
        )?;
    }
    if own_tree {
        followed.pop();
    }
    Ok(())
}

/// Whether the target `target` of the link `link` is relative and names a place below `top`, by the names alone.
fn stays_below(top: &Path, link: &Path, target: &Path) -> bool {
    let Some(Ok(directory)) = link.parent().map(|parent| parent.strip_prefix(top)) else {
        return false;
    };
    let mut depth = directory.components().count();
    for component in target.components() {
        match component {
            Component::Normal(_) => depth += 1,
            Component::CurDir => {}
            Component::ParentDir if depth > 0 => depth -= 1,
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => return false,
        }
    }
    true
}

/// The header blocks of the entry `name` of a stream of files, which links to `link` when it is a symbolic link.
///
/// A name or a link that fits its field gives one header block. Else an extended header goes first: its own header
/// block, and the records `path` and `linkpath` with the whole text. A reader that knows the extended header takes the
/// text from it, so the header of the entry then states [`EXTENDED_NAME`] or no link.
fn headers(name: &str, mode: u32, size: usize, kind: u8, link: &str) -> Vec<u8> {
    let fields = split(name);
    let long_link = link.len() > NAME_LENGTH;
    let mut blocks = Vec::with_capacity(BLOCK);
    if fields.is_none() || long_link {
        let mut records = Vec::new();
        if fields.is_none() {
            records.extend_from_slice(&record("path", name));
        }
        if long_link {
            records.extend_from_slice(&record("linkpath", link));
        }
        blocks.extend_from_slice(&block(("", EXTENDED_NAME), FILE_MODE, records.len(), EXTENDED, ""));
        blocks.extend_from_slice(&records);
        blocks.resize(blocks.len().next_multiple_of(BLOCK), 0);
    }
    let link = if long_link { "" } else { link };
    blocks.extend_from_slice(&block(fields.unwrap_or(("", EXTENDED_NAME)), mode, size, kind, link));
    blocks
}

/// One record of an extended header: its own length in decimal digits, a space, `key=value`, and a line feed.
fn record(key: &str, value: &str) -> Vec<u8> {
    let body = format!(" {key}={value}\n");
    // The length counts its own digits, so it grows until the digits fit.
    let mut length = body.len() + 1;
    loop {
        let whole = body.len() + length.to_string().len();
        if whole == length {
            break;
        }
        length = whole;
    }
    format!("{length}{body}").into_bytes()
}

/// The header block of the entry `name` with the permission bits of `mode`, `size` bytes and the type flag `kind`.
fn header(name: &str, mode: u32, size: usize, kind: u8) -> Result<[u8; BLOCK], String> {
    let fields = split(name).ok_or_else(|| format!("the name of the entry {name} is too long for a tar header"))?;
    Ok(block(fields, mode, size, kind, ""))
}

/// The header block of an entry with the prefix and the name of `fields`, the permission bits of `mode`, `size` bytes,
/// the type flag `kind`, and the target `link` of a symbolic link. Each text fits its field.
fn block((prefix, name): (&str, &str), mode: u32, size: usize, kind: u8, link: &str) -> [u8; BLOCK] {
    let mut block = [0u8; BLOCK];
    block[..name.len()].copy_from_slice(name.as_bytes());
    octal(&mut block[100..108], u64::from(mode & 0o7777));
    octal(&mut block[108..116], 0);
    octal(&mut block[116..124], 0);
    octal(&mut block[124..136], size as u64);
    octal(&mut block[136..148], 0);
    block[156] = kind;
    block[157..157 + link.len()].copy_from_slice(link.as_bytes());
    block[257..263].copy_from_slice(b"ustar\0");
    block[263..265].copy_from_slice(b"00");
    block[345..345 + prefix.len()].copy_from_slice(prefix.as_bytes());
    // The checksum is the sum of the bytes of the block with the checksum field as eight spaces.
    block[148..156].fill(b' ');
    let sum: u32 = block.iter().map(|byte| u32::from(*byte)).sum();
    let digits = format!("{sum:06o}\0 ");
    block[148..156].copy_from_slice(digits.as_bytes());
    block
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
