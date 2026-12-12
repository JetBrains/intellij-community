// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The clones of an answer of `accio duplicates --match exact --format json`.

use serde::Deserialize;
use std::fmt;

/// The answer of accio. An answer without an index has the fields `available` and `note` only.
#[derive(Debug, Deserialize)]
pub(crate) struct Answer {
    #[serde(default)]
    clones: Vec<Class>,
    #[serde(default)]
    pub(crate) complete: bool,
    pub(crate) available: Option<bool>,
    pub(crate) note: Option<String>,
}

#[derive(Debug, Deserialize)]
struct Class {
    instances: Vec<Instance>,
}

#[derive(Debug, Deserialize)]
struct Instance {
    path: String,
    start_line: u32,
    end_line: u32,
}

/// One clone: the places of one copy, two or more.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Clone {
    pub(crate) places: Vec<Place>,
}

impl fmt::Display for Clone {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        for (index, place) in self.places.iter().enumerate() {
            if index > 0 {
                f.write_str(" ~ ")?;
            }
            write!(f, "{place}")?;
        }
        Ok(())
    }
}

/// The lines of one copy, `<path>:<start>-<end>`. The path is relative to the checkout root, in slash form.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Place {
    pub(crate) path: String,
    pub(crate) start: u32,
    pub(crate) end: u32,
}

impl fmt::Display for Place {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}:{}-{}", self.path, self.start, self.end)
    }
}

impl Answer {
    pub(crate) fn read(json: &str) -> serde_json::Result<Self> {
        serde_json::from_str(json)
    }

    /// The clones of the answer.
    pub(crate) fn clones(&self) -> Vec<Clone> {
        self.clones
            .iter()
            .map(|class| Clone {
                places: class
                    .instances
                    .iter()
                    .map(|instance| Place {
                        path: instance.path.replace('\\', "/"),
                        start: instance.start_line,
                        end: instance.end_line,
                    })
                    .collect(),
            })
            .collect()
    }

    /// Why the answer cannot decide the check, or `None` when accio gave a complete answer.
    pub(crate) fn failure(&self) -> Option<String> {
        let note = self.note.as_deref().unwrap_or_default();
        if self.available == Some(false) {
            return Some(format!("accio duplicates has no answer: {note}"));
        }
        (!self.complete).then(|| format!("The answer of accio duplicates is not complete: {note}"))
    }
}

#[cfg(test)]
mod tests;
