// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Linux `.tar.gz` installer archives with parallel gzip compression.

mod gzip;
pub mod linux_archive;

#[cfg(test)]
mod test_support;

pub use linux_archive::{DirectoryTarGz, LinuxArchive, check_linux_archive, write_directory_tar_gz, write_linux_archive};
