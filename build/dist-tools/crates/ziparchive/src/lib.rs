// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Parallel `.zip` installer archives and ZIP entry comparison helpers.

pub mod zip_archive;

pub use zip_archive::{
    DirectoryZipOptions, LINK_MODE, PlannedZipEntry, S_IFLNK, S_IFREG, SpecZipOptions, ZipEntryContent, ZipEntryLocation, list_zip_entries,
    qualify_name, read_central_directory, read_zip_entry, validate_root, write_directory_zip, write_planned_zip, write_spec_zip,
    zip_entry_matches_reader,
};
