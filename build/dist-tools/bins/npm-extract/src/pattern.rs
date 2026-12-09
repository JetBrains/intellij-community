// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The exclude patterns of `bsdtar --exclude`: the path match of libarchive with an unanchored start and end.

use anyhow::bail;

/// One exclude pattern.
///
/// It supports `*`, which also matches `/`, `?`, `/` and the literal characters. A pattern that starts with `*` or `/`
/// matches from the start of the name. Each other pattern matches from the start of each path element. The match can
/// end at the end of the name or before a `/`. So `docs` matches `package/docs/a.js`, and `*.md` matches
/// `package/README.md`. The pattern is written by hand, because the semantics are those of libarchive, and no crate
/// copies them.
pub(crate) struct Pattern(String);

impl Pattern {
    /// Reads `text`. It refuses an empty pattern, a character class `[`, an escape `\`, the anchors `^` and `$`.
    pub(crate) fn parse(text: &str) -> anyhow::Result<Self> {
        if text.is_empty() || text.contains(['[', '\\']) || text.starts_with('^') || text.ends_with('$') {
            bail!(
                "the exclude pattern \"{text}\" is not supported: it must be nonempty, without `[`, `\\`, a leading `^` or a trailing `$`"
            );
        }
        Ok(Self(text.to_owned()))
    }

    /// Returns whether the pattern matches the entry name `name`.
    pub(crate) fn matches(&self, name: &str) -> bool {
        path_match(self.0.as_bytes(), name.as_bytes())
    }
}

/// `__archive_pathmatch` of libarchive with `PATHMATCH_NO_ANCHOR_START | PATHMATCH_NO_ANCHOR_END`.
fn path_match(pattern: &[u8], name: &[u8]) -> bool {
    if pattern.is_empty() {
        return name.is_empty();
    }
    if pattern[0] == b'/' && name.first() != Some(&b'/') {
        return false;
    }
    if pattern[0] == b'*' || pattern[0] == b'/' {
        return element_match(trim_slashes(pattern), trim_slashes(name));
    }
    let mut rest = name.strip_prefix(b"/").unwrap_or(name);
    loop {
        if element_match(pattern, rest) {
            return true;
        }
        match rest.iter().position(|&byte| byte == b'/') {
            Some(index) => rest = &rest[index + 1..],
            None => return false,
        }
    }
}

/// `pm` of libarchive with `PATHMATCH_NO_ANCHOR_END`.
fn element_match(mut pattern: &[u8], mut name: &[u8]) -> bool {
    if name.starts_with(b"./") {
        name = slash_skip(&name[1..]);
    }
    if pattern.starts_with(b"./") {
        pattern = slash_skip(&pattern[1..]);
    }
    loop {
        match pattern.first() {
            None => return name.is_empty() || name[0] == b'/',
            Some(b'?') => {
                if name.is_empty() {
                    return false;
                }
            }
            Some(b'*') => {
                let rest = trim_stars(pattern);
                if rest.is_empty() {
                    return true;
                }
                let mut tail = name;
                while !tail.is_empty() {
                    if path_match(rest, tail) {
                        return true;
                    }
                    tail = &tail[1..];
                }
                return false;
            }
            Some(b'/') => {
                if !name.is_empty() && name[0] != b'/' {
                    return false;
                }
                pattern = slash_skip(pattern);
                name = slash_skip(name);
                if pattern.is_empty() {
                    return true;
                }
                continue;
            }
            Some(&byte) => {
                if name.first() != Some(&byte) {
                    return false;
                }
            }
        }
        pattern = &pattern[1..];
        name = &name[1..];
    }
}

/// `pm_slashskip` of libarchive: skips each `/`, each `./` and a final `.`.
fn slash_skip(mut text: &[u8]) -> &[u8] {
    while let Some(&first) = text.first() {
        let next = text.get(1);
        if first == b'/' || (first == b'.' && (next == Some(&b'/') || next.is_none())) {
            text = &text[1..];
        } else {
            break;
        }
    }
    text
}

fn trim_slashes(text: &[u8]) -> &[u8] {
    let start = text.iter().position(|&byte| byte != b'/').unwrap_or(text.len());
    &text[start..]
}

fn trim_stars(text: &[u8]) -> &[u8] {
    let start = text.iter().position(|&byte| byte != b'*').unwrap_or(text.len());
    &text[start..]
}

#[cfg(test)]
mod tests;
