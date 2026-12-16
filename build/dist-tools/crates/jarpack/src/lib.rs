// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The packer core behind `PackContentModuleJar`. It merges source jars and single files into one STORED jar with a
//! generated `__index__`. It also plans the native files of one library for a platform, and the native files tool writes
//! them.
//!
//! The output bytes are frozen. The golden digests in the tests hold them. Every function that can fail returns
//! `anyhow::Result`. `API.md` beside this crate lists what the crate refuses.

mod filters;
mod flagfile;
mod index;
mod merge;
pub mod nativelib;
mod natives;
mod pack;
pub mod reader;
pub mod writer;

#[cfg(test)]
mod tests;

pub use filters::{EntryFilter, MANIFEST_ENTRY_NAME, library_name_filter, module_output_name_filter};
pub use flagfile::{FlagFile, MainJarMerge, MergeCandidate, parse_flag_file, resolve_path};
pub use merge::{EntryRule, LibraryOverlay, ManifestMode, MergeReport, MergeSpec, Source};
pub use natives::{NativeFile, NativeSpec, Target, native_entries, plan};
pub use pack::duplicate_line;
pub use reader::{Entry, Jar};
pub use writer::Writer;
