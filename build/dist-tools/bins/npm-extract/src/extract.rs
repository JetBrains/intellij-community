// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The extraction of one npm package tarball.

use std::fs::{self, File, OpenOptions};
use std::io::{self, BufReader};
use std::path::{Path, PathBuf};

use anyhow::{Context, bail};
use flate2::read::GzDecoder;
use tar::{Archive, EntryType};

use crate::pattern::Pattern;

/// Extracts the gzip tarball `tarball` into `destination`, as `bsdtar --extract --strip-components 1 --exclude <p>`.
///
/// A pattern applies to the entry name before the strip, as in bsdtar. The strip drops the first path element, and an
/// entry with one element only, such as the top directory `package/`, gives no file. The tool keeps the permission bits
/// of each file without the bits of the group and the others for writing.
///
/// It refuses a link entry, a device and every other entry that is not a file or a directory, a name that is not UTF-8,
/// and a name with `..` or `\`.
pub(crate) fn extract(tarball: &Path, destination: &Path, exclude: &[Pattern]) -> anyhow::Result<()> {
    let file = File::open(tarball).with_context(|| format!("cannot read {}", tarball.display()))?;
    let mut archive = Archive::new(GzDecoder::new(BufReader::new(file)));
    fs::create_dir_all(destination).with_context(|| format!("cannot create {}", destination.display()))?;
    let entries = archive.entries().with_context(|| format!("cannot read {}", tarball.display()))?;
    for entry in entries {
        let mut entry = entry.with_context(|| format!("cannot read {}", tarball.display()))?;
        let kind = entry.header().entry_type();
        if kind == EntryType::XGlobalHeader {
            continue;
        }
        let name = match std::str::from_utf8(&entry.path_bytes()) {
            Ok(name) => name.to_owned(),
            Err(_) => bail!("{}: an entry name is not valid UTF-8", tarball.display()),
        };
        if exclude.iter().any(|pattern| pattern.matches(&name)) {
            continue;
        }
        let Some(path) = stripped_path(destination, &name).with_context(|| format!("{}: entry {name}", tarball.display()))? else {
            continue;
        };
        match kind {
            EntryType::Directory => fs::create_dir_all(&path).with_context(|| format!("cannot create {}", path.display()))?,
            EntryType::Regular | EntryType::Continuous => {
                let mode = entry
                    .header()
                    .mode()
                    .with_context(|| format!("{}: entry {name}", tarball.display()))?;
                write_file(&mut entry, &path, mode)?;
            }
            other => bail!(
                "{}: the entry {name} is of the kind {other:?}, but a package holds only files and directories",
                tarball.display()
            ),
        }
    }
    Ok(())
}

/// Returns `destination` joined with `name` without its first path element, or `None` when nothing stays.
///
/// It drops the empty and the `.` elements, as the path editing of bsdtar does.
fn stripped_path(destination: &Path, name: &str) -> anyhow::Result<Option<PathBuf>> {
    if name.contains('\\') {
        bail!("the name contains `\\`");
    }
    let Some((_, rest)) = name.split_once('/') else {
        return Ok(None);
    };
    let mut path = destination.to_path_buf();
    let mut empty = true;
    for component in rest.split('/') {
        match component {
            "" | "." => {}
            ".." => bail!("the name contains `..`"),
            _ => {
                path.push(component);
                empty = false;
            }
        }
    }
    Ok(if empty { None } else { Some(path) })
}

fn write_file(reader: &mut impl io::Read, path: &Path, mode: u32) -> anyhow::Result<()> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    let mut options = OpenOptions::new();
    options.write(true).create(true).truncate(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt as _;
        options.mode(mode & 0o755);
    }
    #[cfg(not(unix))]
    let _ = mode;
    let mut file = options.open(path).with_context(|| format!("cannot create {}", path.display()))?;
    io::copy(reader, &mut file).with_context(|| format!("cannot write {}", path.display()))?;
    Ok(())
}

#[cfg(test)]
pub(crate) mod tests;
