//! The code owners of the test classes, from `test-class-owners.ndjson` of the Compile Inc. build. The Kotlin reader of
//! the same file is `TestOwnerResolver` in `community/.ownership/monorepo-resolver`.

use std::collections::HashMap;
use std::io;
use std::path::Path;

/// One line of the file: the name of a top-level test class and the group that owns it.
#[derive(serde::Deserialize)]
struct Row {
    fqn: String,
    owner: String,
}

/// The owner group of each top-level test class. A class name is unique in the monorepo, so it alone names the owner.
pub(crate) struct Owners(HashMap<String, String>);

impl Owners {
    pub(crate) fn read(path: &Path) -> io::Result<Self> {
        Ok(Self::parse(&std::fs::read_to_string(path)?))
    }

    /// A line that is no row is reported on the standard error and does not drop the other rows.
    fn parse(text: &str) -> Self {
        let mut owners = HashMap::new();
        for line in text.lines().filter(|line| !line.trim().is_empty()) {
            match serde_json::from_str::<Row>(line) {
                Ok(row) => {
                    owners.insert(row.fqn, row.owner);
                }
                Err(error) => eprintln!("test-metadata: a line of the test class owners is no row: {line}: {error}"),
            }
        }
        Self(owners)
    }

    /// The owner of `class`. A nested class, `Outer$Inner`, has the owner of its top-level class.
    pub(crate) fn of_class(&self, class: &str) -> Option<&str> {
        self.0
            .get(class)
            .or_else(|| self.0.get(class.split_once('$')?.0))
            .map(String::as_str)
    }

    /// The owner of a test case without a class. Its class is the longest start of the suite name that is a known class:
    /// `pkg.Test` for the suite `pkg.Test$Inner[MONOLITH].SPLIT`.
    pub(crate) fn of_suite(&self, suite: &str) -> Option<&str> {
        let mut candidate = suite.rsplit_once(": ").map_or(suite, |(_, class)| class);
        loop {
            if let Some(owner) = self.of_class(candidate) {
                return Some(owner);
            }
            candidate = candidate.rsplit_once('.')?.0;
        }
    }
}

#[cfg(test)]
mod tests;
