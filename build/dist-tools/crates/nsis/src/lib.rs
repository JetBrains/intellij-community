// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Windows NSIS installer builder, streaming archive reader, and parallel LZMA repacker.

pub mod nsis;
pub mod nsis_reader;
pub mod nsis_repack;

#[cfg(test)]
mod test_support;

pub use nsis::{
    NsisAppInfo, NsisBuildNumber, NsisInput, NsisOptions, NsisSigning, NsisSigningMode, WindowsArch, build_nsis_installer, check_nsis_zip,
};
