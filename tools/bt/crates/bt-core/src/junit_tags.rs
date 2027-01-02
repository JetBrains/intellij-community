//! The JUnit tags that pick the test target of a class: the tags that the `JB_TEST_JUNIT5_FILTERS` value of a target
//! includes or excludes, and the tags that a class declares.

use crate::regex;

/// The variable of a test target that narrows the classes of its test library, as `BazelTestRun` reads it.
pub const JUNIT5_FILTERS: &str = "JB_TEST_JUNIT5_FILTERS";

/// The value of [`JUNIT5_FILTERS`]: `option=value` entries joined by `;`. `JUnit5FilterOption` of
/// `community/platform/testFramework/bootstrap` names the options.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Junit5Filters {
    entries: Vec<(String, String)>,
}

impl Junit5Filters {
    /// Reads a value. An entry without `=` is kept as an option without a value, so it counts as a narrowing option.
    pub fn parse(value: &str) -> Self {
        let entries = value
            .split(';')
            .filter(|entry| !entry.is_empty())
            .map(|entry| match entry.split_once('=') {
                Some((option, value)) => (option.to_owned(), value.to_owned()),
                None => (entry.to_owned(), String::new()),
            })
            .collect();
        Self { entries }
    }

    /// The filters that include only the classes of a [`crate::lanes::CLASS_LIST_ENV`] value.
    pub fn of_class_list(value: &str) -> Self {
        let class = |token: &str| token.split([':', '#']).next().map_or_else(String::new, regex::escape);
        let entries = value
            .split(';')
            .filter(|token| !token.is_empty())
            .map(|token| ("include-classname".to_owned(), class(token)))
            .collect();
        Self { entries }
    }

    /// Whether an option other than an `exclude-` option narrows the run to a named subset of the test library. A
    /// target with only `exclude-` options runs the whole library less the excluded classes, so it stays the main
    /// target of its library.
    pub fn narrows(&self) -> bool {
        self.entries.iter().any(|(option, _)| !option.starts_with("exclude-"))
    }

    /// The tags of the `include-tag` options.
    pub fn included_tags(&self) -> impl Iterator<Item = &str> {
        self.values_of("include-tag")
    }

    /// The tags of the `exclude-tag` options.
    pub fn excluded_tags(&self) -> impl Iterator<Item = &str> {
        self.values_of("exclude-tag")
    }

    /// Whether an `include-classname` pattern matches the FQN of a class.
    pub fn includes_class(&self, fqn: &str) -> bool {
        self.values_of("include-classname").any(|pattern| class_name_matches(pattern, fqn))
    }

    /// The first `exclude-classname` pattern that matches the FQN of a class.
    pub fn excluding_class_pattern(&self, fqn: &str) -> Option<&str> {
        self.values_of("exclude-classname").find(|pattern| class_name_matches(pattern, fqn))
    }

    fn values_of<'s>(&'s self, option: &'s str) -> impl Iterator<Item = &'s str> {
        self.entries
            .iter()
            .filter(move |(name, _)| name == option)
            .map(|(_, value)| value.as_str())
    }
}

/// Whether a class name pattern of [`JUNIT5_FILTERS`] matches the whole FQN, as `ClassNameFilter` of JUnit matches it.
/// A pattern that is no valid regular expression matches nothing.
fn class_name_matches(pattern: &str, fqn: &str) -> bool {
    regex::Regex::new(&format!("^(?:{pattern})$")).is_ok_and(|compiled| compiled.is_match(fqn))
}

/// The tags of the JUnit `@Tag` annotations of the class declared at the 1-based `line` of a Kotlin or a Java source.
/// A Java `@Tags` holds them too.
///
/// The annotations are the lines directly above the declaration, up to a blank line, a comment, a statement, or a
/// line that ends with `{` or `}`, and the text of the declaration line. Only a literal tag counts. The annotation is
/// `org.junit.jupiter.api.Tag`, by its FQN, or by its simple name with an import of it or of its package. Another
/// `Tag`, such as the one of `com.intellij.util.xmlb.annotations`, is not a JUnit tag. A tag that the class inherits
/// from a superclass or an outer class is not read.
pub fn declared_tags(source: &str, line: u32) -> Vec<String> {
    let lines: Vec<&str> = source.lines().collect();
    let Some(declaration) = usize::try_from(line).ok().and_then(|line| line.checked_sub(1)) else {
        return Vec::new();
    };
    let Some(declaration_line) = lines.get(declaration) else {
        return Vec::new();
    };
    let first = lines[..declaration]
        .iter()
        .rposition(|line| ends_the_annotations(line))
        .map_or(0, |index| index + 1);
    let annotations = lines[first..declaration]
        .iter()
        .chain(std::iter::once(declaration_line))
        .copied()
        .collect::<Vec<_>>()
        .join("\n");
    let imported = regex!(r"(?m)^\s*import\s+org\.junit\.jupiter\.api\.(?:Tag|\*)\s*;?\s*$").is_match(source);
    regex!(r#"@(org\.junit\.jupiter\.api\.)?Tag\s*\(\s*(?:value\s*=\s*)?"([^"]+)"\s*\)"#)
        .captures_iter(&annotations)
        .filter(|found| imported || found.get(1).is_some())
        .filter_map(|found| found.get(2))
        .map(|tag| tag.as_str().to_owned())
        .collect()
}

/// Whether a line above a declaration ends its annotations: a blank line, a comment, an import, a package line, a
/// statement, or the open or the close of a block.
fn ends_the_annotations(line: &str) -> bool {
    let line = line.trim();
    line.is_empty()
        || line.starts_with("//")
        || line.starts_with("/*")
        || line.starts_with('*')
        || line.ends_with("*/")
        || line.starts_with("import ")
        || line.starts_with("package ")
        || line.ends_with(['{', '}', ';'])
}

#[cfg(test)]
mod tests;
