// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The archive of the `ij_plugin` rule.

use std::fs::File;
use std::io::{BufWriter, Write as _};
use std::path::Path;

use anyhow::Context as _;
use jarpack::Jar;
use tar::{EntryType, Header};

use crate::PlannedFile;

/// Writes the planned files into an uncompressed ustar archive at `archive`.
///
/// The archive holds regular files only, without a directory entry, in the order of their paths. Each path is the path
/// below the root of the tree. Each header states the mode of the plan, the time 0, the user and the group 0, and empty
/// user and group names. So the bytes depend on the plan and the content alone. An empty plan gives an archive without
/// an entry.
pub(crate) fn write(jar: &Jar, library: &Path, files: &[PlannedFile<'_>], archive: &Path) -> anyhow::Result<()> {
    let at_archive = || archive.display().to_string();
    let mut sorted: Vec<&PlannedFile<'_>> = files.iter().collect();
    sorted.sort_by(|first, second| first.file.relative_path.cmp(&second.file.relative_path));
    let mut builder = tar::Builder::new(BufWriter::new(File::create(archive).with_context(at_archive)?));
    for planned in sorted {
        let data = crate::data(jar, library, planned)?;
        let mut header = Header::new_ustar();
        header.set_entry_type(EntryType::Regular);
        header
            .set_path(&planned.file.relative_path)
            .with_context(|| format!("{}: {}", archive.display(), planned.file.relative_path))?;
        header.set_size(data.len() as u64);
        header.set_mode(planned.file.mode);
        header.set_mtime(0);
        header.set_uid(0);
        header.set_gid(0);
        header.set_username("").with_context(at_archive)?;
        header.set_groupname("").with_context(at_archive)?;
        header.set_cksum();
        builder.append(&header, &*data).with_context(at_archive)?;
    }
    let mut writer = builder.into_inner().with_context(at_archive)?;
    writer.flush().with_context(at_archive)?;
    Ok(())
}
