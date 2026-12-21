// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Signing, candidate selection, overlay writing, and certificate pin checks for native binaries.

mod candidates;
pub mod check;
pub mod home;
pub mod options;
pub mod overlay;
pub mod pool;
pub mod signing;

#[cfg(test)]
mod test_support;

use std::borrow::Cow;

use jarpack::NativeFile;

/// One file of a native-file plan with its bytes: the bytes of the jar entry, or the signed bytes.
pub struct PlannedFile<'a> {
    pub file: NativeFile,
    pub data: Cow<'a, [u8]>,
}
