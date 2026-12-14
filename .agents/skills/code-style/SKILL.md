---
name: code-style
description: Apply IntelliJ code style for Kotlin, Java and Rust when writing or reviewing.
---

# Code Style

## All languages

- Read every applicable `.editorconfig` before you review or change formatting. Use the effective value of each setting.
- Match the value of a sealed type or an enum exhaustively, with no `else` branch or `_` arm. A new variant then fails the build at each match.

## Choose the language

- **Kotlin or Java:** read [Kotlin and Java](references/kotlin-java.md).
- **Rust:** read [Rust](references/rust/rust.md).
