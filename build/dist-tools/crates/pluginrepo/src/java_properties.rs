// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

/// Parses the text of a Java properties file: comments with `#` or `!`, a line that ends with `\` goes on, a key ends
/// at the first unescaped `=`, `:` or whitespace, and `\` escapes the next character, with `\t`, `\n`, `\r` and `\uXXXX`.
pub fn parse_properties(text: &str) -> Vec<(String, String)> {
    let mut entries = Vec::new();
    let mut logical = String::new();
    for line in text.lines() {
        let line = line.trim_start();
        if logical.is_empty() && (line.is_empty() || line.starts_with('#') || line.starts_with('!')) {
            continue;
        }
        let trailing = line.chars().rev().take_while(|char| *char == '\\').count();
        if trailing % 2 == 1 {
            logical.push_str(&line[..line.len() - 1]);
            continue;
        }
        logical.push_str(line);
        entries.push(split_entry(&std::mem::take(&mut logical)));
    }
    if !logical.is_empty() {
        entries.push(split_entry(&logical));
    }
    entries
}

fn split_entry(line: &str) -> (String, String) {
    let mut key = String::new();
    let mut chars = line.chars().peekable();
    while let Some(char) = chars.next() {
        match char {
            '\\' => push_escaped(&mut key, &mut chars),
            '=' | ':' => break,
            _ if char.is_whitespace() => {
                while chars.next_if(|next| next.is_whitespace()).is_some() {}
                if chars.peek().is_some_and(|next| *next == '=' || *next == ':') {
                    chars.next();
                }
                break;
            }
            _ => key.push(char),
        }
    }
    while chars.next_if(|next| next.is_whitespace()).is_some() {}
    let mut value = String::new();
    while let Some(char) = chars.next() {
        if char == '\\' {
            push_escaped(&mut value, &mut chars);
        } else {
            value.push(char);
        }
    }
    (key, value)
}

fn push_escaped(out: &mut String, chars: &mut std::iter::Peekable<std::str::Chars<'_>>) {
    match chars.next() {
        Some('t') => out.push('\t'),
        Some('n') => out.push('\n'),
        Some('r') => out.push('\r'),
        Some('f') => out.push('\u{c}'),
        Some('u') => {
            let digits: String = chars.by_ref().take(4).collect();
            if let Some(char) = u32::from_str_radix(&digits, 16).ok().and_then(char::from_u32) {
                out.push(char);
            }
        }
        Some(other) => out.push(other),
        None => {}
    }
}
