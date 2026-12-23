---
name: Markdown Code Block Line Run Configuration
description: How Run Anything providers handle commands from individual lines in a Markdown code block.
style: plain-1
targets:
  - ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt
---

# Markdown Code Block Line Run Configuration

Status: Active
Date: 2026-12-17

## Summary

Markdown sends a command from a code block line to its **Run Anything** provider.
The provider runs the command and decides whether to add a run configuration.

## Scope

For a whole shell block, see [Markdown Code Block Run Configuration](markdown-code-block-run-configuration.spec.md).

## Current Behavior

`gradle test` adds a temporary configuration or selects an existing one. `npm install` runs without adding a configuration to the list.
Untested

A command with continuation lines has a run marker on its first line.
[@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`line run marker includes continued lines`; `preview line icon of a fence runs after the second render`)
