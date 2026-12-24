//! The TeamCity service messages of the step.

use std::io::{self, Write};

/// Prints one service message: `##teamcity[<name> key='value' ...]`.
fn print(out: &mut dyn Write, name: &str, attributes: &[(&str, &str)]) -> io::Result<()> {
    write!(out, "##teamcity[{name}")?;
    for (key, value) in attributes {
        write!(out, " {key}='{}'", escape(value))?;
    }
    writeln!(out, "]")
}

/// Shows `text` as a warning in the build log.
pub(crate) fn warning(out: &mut dyn Write, text: &str) -> io::Result<()> {
    print(out, "message", &[("text", text), ("status", "WARNING")])
}

/// How TeamCity shows the value of a metadata entry.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum ValueKind {
    Text,
    /// The path of an artifact of the build, which TeamCity shows as a link.
    Artifact,
}

/// Adds the entry `name` with `value` to the test `test_name`.
pub(crate) fn test_metadata(out: &mut dyn Write, test_name: &str, kind: ValueKind, name: &str, value: &str) -> io::Result<()> {
    let kind = match kind {
        ValueKind::Text => "text",
        ValueKind::Artifact => "artifact",
    };
    print(
        out,
        "testMetadata",
        &[("testName", test_name), ("type", kind), ("name", name), ("value", value)],
    )
}

/// Escapes a value as TeamCity reads it: `|` before each of `|`, `'`, `[` and `]`, `|n` and `|r` for the line ends, and
/// `|x`, `|l` and `|p` for the next line, the line separator and the paragraph separator of Unicode. Each other UTF-16 unit
/// outside ASCII is `|0xNNNN`, so the encoding of the build log cannot change a test name.
fn escape(value: &str) -> String {
    let mut escaped = String::with_capacity(value.len());
    for character in value.chars() {
        match character {
            '|' | '\'' | '[' | ']' => {
                escaped.push('|');
                escaped.push(character);
            }
            '\n' => escaped.push_str("|n"),
            '\r' => escaped.push_str("|r"),
            '\u{0085}' => escaped.push_str("|x"),
            '\u{2028}' => escaped.push_str("|l"),
            '\u{2029}' => escaped.push_str("|p"),
            _ if character.is_ascii() => escaped.push(character),
            _ => {
                for unit in character.encode_utf16(&mut [0; 2]) {
                    escaped.push_str(&format!("|0x{unit:04x}"));
                }
            }
        }
    }
    escaped
}

#[cfg(test)]
mod tests;
