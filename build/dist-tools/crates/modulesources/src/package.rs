// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The package that a source file states.

use anyhow::{Result, bail};

/// The package of a Java, Kotlin or Groovy file, or an empty text for the default package.
///
/// Only comments and annotations can stand before the `package` statement, so the scan stops at any other text. That text
/// starts a declaration. A sign there means that the scan lost its place, and it fails.
pub(crate) fn of_source(text: &str) -> Result<String> {
    let mut rest = text.strip_prefix('\u{feff}').unwrap_or(text);
    if rest.starts_with("#!") {
        rest = after_line(rest);
    }
    loop {
        rest = rest.trim_start_matches(|c: char| c.is_whitespace() || c == ';');
        if rest.starts_with("//") {
            rest = after_line(rest);
        } else if rest.starts_with("/*") {
            rest = after_block_comment(rest);
        } else if let Some(annotation) = rest.strip_prefix('@') {
            rest = after_annotation(annotation);
        } else if let Some(name) = rest.strip_prefix("package").filter(|name| name.starts_with(char::is_whitespace)) {
            return Ok(package_name(name));
        } else if rest.is_empty() || rest.starts_with(|c: char| c.is_alphabetic() || matches!(c, '_' | '`')) {
            return Ok(String::new());
        } else {
            let line = rest.lines().next().unwrap_or_default();
            bail!("no package statement and no declaration starts at '{line}'");
        }
    }
}

/// The package of the class that a form of the GUI Designer binds to. The form names a nested class with a dot too, so the
/// first word with a capital letter ends the package.
pub(crate) fn of_form(text: &str) -> Option<String> {
    let (class, _) = text.split_once("bind-to-class=\"")?.1.split_once('"')?;
    let package: Vec<&str> = class.split('.').take_while(|word| !word.starts_with(char::is_uppercase)).collect();
    Some(package.join("."))
}

/// The dotted name at the start of `text`. Kotlin can quote a segment with backticks.
fn package_name(text: &str) -> String {
    text.trim_start()
        .chars()
        .take_while(|&c| c.is_alphanumeric() || matches!(c, '.' | '_' | '$' | '`' | '-'))
        .filter(|&c| c != '`')
        .collect()
}

fn after_line(text: &str) -> &str {
    text.split_once('\n').map_or("", |(_, rest)| rest)
}

/// Kotlin nests block comments and Java does not. A license text never holds `/*`, so the first `*/` ends the comment.
fn after_block_comment(text: &str) -> &str {
    text[2..].split_once("*/").map_or("", |(_, rest)| rest)
}

/// Skips the name of an annotation, such as `file:Suppress`, and its arguments or the list `file:[...]`. Kotlin allows
/// spaces around the colon.
fn after_annotation(text: &str) -> &str {
    let mut rest = after_name(text);
    if let Some(name) = rest.trim_start_matches([' ', '\t']).strip_prefix(':') {
        rest = after_name(name.trim_start_matches([' ', '\t']));
    }
    if rest.trim_start_matches([' ', '\t']).starts_with(['(', '[']) {
        after_brackets(rest)
    } else {
        rest
    }
}

fn after_name(text: &str) -> &str {
    text.trim_start_matches(|c: char| c.is_alphanumeric() || matches!(c, '.' | '_'))
}

/// Skips the text up to the bracket that closes the first one. A bracket in a string literal does not count.
fn after_brackets(text: &str) -> &str {
    let mut depth = 0_usize;
    let mut chars = text.char_indices();
    while let Some((index, c)) = chars.next() {
        match c {
            '(' | '[' | '{' => depth += 1,
            ')' | ']' | '}' => {
                depth = depth.saturating_sub(1);
                if depth == 0 {
                    return &text[index + c.len_utf8()..];
                }
            }
            '"' => {
                while let Some((_, c)) = chars.next() {
                    match c {
                        '\\' => drop(chars.next()),
                        '"' => break,
                        _ => {}
                    }
                }
            }
            _ => {}
        }
    }
    ""
}
