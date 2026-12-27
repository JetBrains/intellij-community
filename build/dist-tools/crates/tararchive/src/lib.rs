// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Deterministic `.tar.gz` archives with parallel gzip compression.

pub mod archive;
mod gzip;

pub use archive::{
    DirectoryTarGz, ExtractTarGzOptions, ROOT_MODE, ReadTarEntry, StripPath, TarEntry, TarEntryKind, extract_tar_gz, visit_tar_gz_entries,
    visit_tar_gz_files, write_directory_tar_gz, write_tar_gz,
};
