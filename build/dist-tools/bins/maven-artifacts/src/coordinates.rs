// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The Maven coordinates of a jar, and the coordinates that a module name gives.

use anyhow::{Result, bail};

#[derive(Clone, Debug, Eq, Hash, PartialEq)]
pub(crate) struct Coordinates {
    pub(crate) group: String,
    pub(crate) artifact: String,
    pub(crate) version: String,
    pub(crate) classifier: Option<String>,
}

/// The second words of a module name that name a group of modules. The artifact id leaves them out, as the group id holds them.
const COMMON_GROUPS: [&str; 5] = ["platform", "vcs", "tools", "clouds", "standaloneAnalysis"];

const SQUASHED_SUFFIX: &str = "-squashed";

impl Coordinates {
    /// Reads `group:artifact:version[:classifier]`.
    pub(crate) fn parse(text: &str) -> Result<Self> {
        let parts: Vec<&str> = text.split(':').collect();
        let (group, artifact, version, classifier) = match *parts {
            [group, artifact, version] => (group, artifact, version, None),
            [group, artifact, version, classifier] => (group, artifact, version, Some(classifier.to_owned())),
            _ => bail!("'{text}' is not 'group:artifact:version[:classifier]'"),
        };
        Ok(Self {
            group: group.to_owned(),
            artifact: artifact.to_owned(),
            version: version.to_owned(),
            classifier,
        })
    }

    /// The coordinates of the artifact of a module, such as `com.jetbrains.intellij.platform:util-base` for `intellij.platform.util.base`.
    pub(crate) fn of_module(name: &str, version: &str) -> Result<Self> {
        let words: Vec<&str> = name.split('.').collect();
        let (group, artifact) = match *words {
            ["fleet", ref rest @ ..] if !rest.is_empty() => ("com.jetbrains.intellij.fleet".to_owned(), rest),
            [first, second, ref rest @ ..] => {
                let artifact = if !rest.is_empty() && COMMON_GROUPS.contains(&second) {
                    rest
                } else {
                    &words[1..]
                };
                (format!("com.jetbrains.{first}.{second}"), artifact)
            }
            _ => bail!("the module name {name} has one word, so it gives no Maven coordinates"),
        };
        let artifact: Vec<String> = artifact.iter().flat_map(|word| humps(word)).collect();
        Ok(Self {
            group,
            artifact: artifact.join("-"),
            version: version.to_owned(),
            classifier: None,
        })
    }

    pub(crate) fn squashed(mut self) -> Self {
        self.artifact.push_str(SQUASHED_SUFFIX);
        self
    }

    /// The directory of the artifact in a Maven repository.
    pub(crate) fn directory(&self) -> String {
        format!("{}/{}/{}", self.group.replace('.', "/"), self.artifact, self.version)
    }

    /// The name of a file of the artifact. `suffix` is its classifier and its extension, such as `-sources.jar`.
    pub(crate) fn file_name(&self, suffix: &str) -> String {
        format!("{}-{}{suffix}", self.artifact, self.version)
    }
}

/// The words of a camel case name in lower case: `testFramework` is `test` and `framework`. A number belongs to the word
/// before it, and the last letter of an abbreviation to the word after it: `JVMTest5` is `jvm` and `test5`.
fn humps(text: &str) -> Vec<String> {
    let chars: Vec<char> = text.chars().collect();
    let mut words: Vec<String> = Vec::new();
    for (index, &c) in chars.iter().enumerate() {
        if c == '_' {
            continue;
        }
        let previous = index.checked_sub(1).map_or('_', |index| chars[index]);
        let starts_word = if c.is_ascii_digit() {
            false
        } else if c.is_ascii_uppercase() {
            !previous.is_ascii_uppercase() || chars.get(index + 1).is_some_and(char::is_ascii_lowercase)
        } else {
            !c.is_ascii_lowercase() || !previous.is_ascii_alphabetic()
        };
        match words.last_mut() {
            Some(word) if !starts_word => word.push(c.to_ascii_lowercase()),
            _ => words.push(c.to_ascii_lowercase().to_string()),
        }
    }
    words
}
