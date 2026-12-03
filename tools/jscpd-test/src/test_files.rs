// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The check of the length of the Rust test files.
//!
//! The Rust code style limits a test file to [`MAX_LINES`] lines. A test file is a `tests.rs`, or a Rust file under a
//! directory `tests`, such as a topic file, a support file or the root of an integration test. A larger file splits
//! by topic into `<module>/tests/<topic>.rs`.

use std::path::Path;

/// The most lines that a test file has.
pub(crate) const MAX_LINES: usize = 1000;

/// Whether `path`, relative to the root of the repository, is a Rust test file.
pub(crate) fn is_test_file(path: &Path) -> bool {
    path.extension().is_some_and(|extension| extension == "rs")
        && (path.file_name().is_some_and(|name| name == "tests.rs")
            || path
                .parent()
                .is_some_and(|parent| parent.components().any(|component| component.as_os_str() == "tests")))
}

/// The number of lines of a test file when it has more than [`MAX_LINES`].
pub(crate) fn excess_lines(text: &str) -> Option<usize> {
    let lines = text.lines().count();
    (lines > MAX_LINES).then_some(lines)
}

#[cfg(test)]
mod tests;
