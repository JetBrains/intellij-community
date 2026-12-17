---
name: Markdown Code Block Line Run Configuration
description: How Run Anything providers handle commands from individual lines in a Markdown code block.
style: plain-1
targets:
  - ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt
---

# Markdown Code Block Line Run Configuration

Status: Draft
Date: 2026-12-17

## Summary

Markdown sends a command from a code block line to its **Run Anything** provider.

## Scope

For a whole shell block, see [Markdown Code Block Run Configuration](markdown-code-block-run-configuration.spec.md).

## Current Behavior

`gradle test` adds a temporary configuration or selects an existing one. `npm install` runs without adding a configuration to the list.

A command with continuation lines has a run marker on its first line.
[@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`line run marker includes continued lines`; `preview line icon of a fence runs after the second render`)

## Proposed Behavior

Markdown passes the command and its working directory to the Run Anything provider. The provider decides whether to create or reuse a run configuration and whether to add it to the list.

Keep this behavior for individual lines. A platform configuration for every command could duplicate Gradle configurations or lose settings specific to the tool. The current `execute()` method returns no configuration settings for the platform to register.

A separate platform change could let providers supply configuration settings through an optional API. The provider would define the configuration type and how to find a match. The platform would handle registration, selection, and the lifetime of temporary configurations.

## Association Rules

Each provider defines how it matches existing configurations.

## Run Configuration Lifecycle

The plugin that provides the command determines how it runs.
If the command needs a temporary run configuration, that plugin must implement its creation.

## Open Questions

Which other commands need a temporary run configuration?
