// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Parallel `.zip` installer archives and ZIP entry comparison helpers.

pub mod zip_archive;

pub use zip_archive::{
    DirectoryZipOptions, SpecZipOptions, ZipArchiveOptions, ZipEntryLocation, check_zip_archive, list_zip_entries, mac_zip_root,
    write_directory_zip, write_spec_zip, write_zip_archive, zip_entry_matches_reader,
};
