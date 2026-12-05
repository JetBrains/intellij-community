//! The rule calls of a `BUILD.bazel` text, for the attributes that `accio modules` does not answer: the `tags` of a
//! target, and the value of an `env` key.
//!
//! The scan reads a rule call only at the start of a line, which is where buildifier puts it and where a `#` comment
//! cannot be. So prose in a comment is never read as a call. A call whose parentheses close on its first line ends on
//! that line. Every other call ends before the first `)` alone at the start of a line, where buildifier closes a
//! multi-line call. A call without that line is no call.
//!
//! An attribute is read only as a literal: a list of strings, or a string of a dict. bt does not read a value that a
//! macro, a constant or a `select` gives.

use crate::regex;
use std::collections::HashMap;
use std::sync::{LazyLock, PoisonError, RwLock};

/// One rule call of a `BUILD.bazel` text.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RuleCall<'t> {
    /// The rule or the macro of the call, such as `jps_test` or `rust_test_junit`.
    pub rule: &'t str,
    /// The text of the call from the rule name to the line before its closing `)`, or the whole first line of a call
    /// that closes on it.
    pub block: &'t str,
}

/// Every rule call of a `BUILD.bazel` text, in file order.
pub fn rule_calls(text: &str) -> impl Iterator<Item = RuleCall<'_>> {
    regex!(r"(?m)^([a-z_][a-z_0-9]*)\(").captures_iter(text).filter_map(move |call| {
        let start = call.get(0)?.start();
        let line_end = text[start..].find('\n').map_or(text.len(), |offset| start + offset);
        let end = if closes_on_its_line(&text[start..line_end]) {
            line_end
        } else {
            start + text[start..].find("\n)")?
        };
        Some(RuleCall {
            rule: call.get(1)?.as_str(),
            block: &text[start..end],
        })
    })
}

impl<'t> RuleCall<'t> {
    /// The literal `name` of the call, or `None` for a call without one.
    pub fn name(&self) -> Option<&'t str> {
        regex!(r#"(?:^|[(,\n])\s*name\s*=\s*"([^"]+)""#)
            .captures(self.block)
            .and_then(|found| found.get(1))
            .map(|name| name.as_str())
    }

    /// The strings of a list attribute of the call, such as `tags` or `runtime_deps`, in declaration order. Empty when
    /// the call states no literal list of that name.
    pub fn strings(&self, attribute: &str) -> Vec<String> {
        list_strings(self.block, attribute)
    }

    /// The Bazel tags that the call states. A macro adds its own, such as `external`, which the call does not show.
    ///
    /// The pattern is compiled once, because a scan of every `BUILD.bazel` of an area asks each call for its tags.
    pub fn tags(&self) -> Vec<String> {
        quoted_strings(regex!(r"(?:^|[(,\n])\s*tags\s*=\s*\[([^\]]*)\]"), self.block)
    }

    /// The value of a key of the `env` dict, with the escapes of Starlark read, or `None` when the call states no
    /// literal string for the key.
    pub fn env_value(&self, key: &str) -> Option<String> {
        let entry = regex::Regex::new(&format!(r#""{}"\s*:\s*"((?:[^"\\]|\\.)*)""#, regex::escape(key))).ok()?;
        let raw = entry.captures(self.block)?.get(1)?.as_str();
        Some(unescape(raw))
    }
}

/// The strings of the list attribute `attribute` in the text of a rule call, in declaration order. Empty when the
/// text states no literal list of that name.
pub fn list_strings(block: &str, attribute: &str) -> Vec<String> {
    quoted_strings(&list_pattern(attribute), block)
}

/// The pattern of the list attribute `attribute`, compiled once for each attribute. A scan asks each call of every
/// `BUILD.bazel` of an area for a list, and a compile costs more than the match.
fn list_pattern(attribute: &str) -> regex::Regex {
    static PATTERNS: LazyLock<RwLock<HashMap<String, regex::Regex>>> = LazyLock::new(RwLock::default);
    if let Some(pattern) = PATTERNS.read().unwrap_or_else(PoisonError::into_inner).get(attribute) {
        return pattern.clone();
    }
    let pattern = regex::Regex::new(&format!(r"(?:^|[(,\n])\s*{}\s*=\s*\[([^\]]*)\]", regex::escape(attribute)))
        .expect("the pattern of an escaped attribute compiles");
    let mut patterns = PATTERNS.write().unwrap_or_else(PoisonError::into_inner);
    patterns.entry(attribute.to_owned()).or_insert(pattern).clone()
}

/// The strings of the list that the first group of `list` captures in `block`.
fn quoted_strings(list: &regex::Regex, block: &str) -> Vec<String> {
    list.captures(block).and_then(|found| found.get(1)).map_or_else(Vec::new, |items| {
        regex!(r#""([^"]+)""#)
            .captures_iter(items.as_str())
            .filter_map(|string| string.get(1))
            .map(|string| string.as_str().to_owned())
            .collect()
    })
}

/// Whether the parentheses of the first line of a call close on it. A `(` or a `)` inside a string or after a `#`
/// comment does not count.
fn closes_on_its_line(line: &str) -> bool {
    let mut depth = 0_i32;
    let mut in_string = false;
    let mut escaped = false;
    for character in line.chars() {
        if in_string {
            match character {
                _ if escaped => escaped = false,
                '\\' => escaped = true,
                '"' => in_string = false,
                _ => {}
            }
            continue;
        }
        match character {
            '"' => in_string = true,
            '#' => break,
            '(' | '[' | '{' => depth += 1,
            ')' | ']' | '}' => {
                depth -= 1;
                if depth == 0 {
                    return true;
                }
            }
            _ => {}
        }
    }
    false
}

/// The text of a Starlark string literal without its escapes: `\\` is `\`, and `\"` is `"`.
fn unescape(raw: &str) -> String {
    let mut text = String::with_capacity(raw.len());
    let mut characters = raw.chars();
    while let Some(character) = characters.next() {
        match character {
            '\\' => text.extend(characters.next()),
            _ => text.push(character),
        }
    }
    text
}

#[cfg(test)]
mod tests;
