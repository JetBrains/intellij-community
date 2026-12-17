//! The checkout of the tests: the files of a [`FakeRuntime`], less the ones that the test ignores, and the upstream base
//! that the test names.

use std::collections::BTreeSet;
use std::io;
use std::path::{Path, PathBuf};

use bt_core::Runtime;
use bt_core::fake::{FakeRuntime, key};

use super::Checkout;

pub(crate) struct FakeCheckout<'a> {
    runtime: &'a FakeRuntime,
    upstream_base: Option<String>,
    ignored: BTreeSet<String>,
}

impl<'a> FakeCheckout<'a> {
    /// A checkout of the files of `runtime`, with no upstream and no ignored file.
    pub(crate) fn new(runtime: &'a FakeRuntime) -> Self {
        Self {
            runtime,
            upstream_base: None,
            ignored: BTreeSet::new(),
        }
    }

    /// Makes `revision` the upstream base.
    pub(crate) fn with_upstream_base(mut self, revision: &str) -> Self {
        self.upstream_base = Some(revision.to_owned());
        self
    }

    /// Makes a file of the tree one that the checkout ignores: a directory listing of the runtime still lists it, and
    /// [`Checkout::list_files`] does not.
    pub(crate) fn ignoring(mut self, relative: &str) -> Self {
        self.ignored.insert(format!("{}/{relative}", key(self.runtime.repo_root())));
        self
    }
}

impl Checkout for FakeCheckout<'_> {
    fn upstream_base(&self) -> io::Result<String> {
        self.upstream_base
            .clone()
            .ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, "the checkout has no upstream"))
    }

    fn list_files(&self, dir: &Path) -> io::Result<Vec<PathBuf>> {
        let prefix = format!("{}/", key(dir));
        Ok(self
            .runtime
            .state()
            .files
            .keys()
            .filter(|held| held.starts_with(&prefix) && !self.ignored.contains(*held))
            .map(PathBuf::from)
            .collect())
    }
}
