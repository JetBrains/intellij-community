---
name: Hyperlinks
description: What a click on a hyperlink of a Reworked terminal opens, and how a plugin opens the file of a file hyperlink itself.
style: openspec-1
targets:
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/view/hyperlinks/TerminalFileHyperlinkClickHandler.kt
  - community/plugins/terminal/frontend/src/com/intellij/terminal/frontend/view/hyperlinks/FrontendTerminalHyperlinksProcessing.kt
---

# Hyperlinks

Status: Active
Date: 2026-12-14

## Purpose

A click on a hyperlink of a Reworked terminal opens the target of the hyperlink. A plugin can show a terminal in the
window of another project, and it can then open the file of a file hyperlink itself. This spec states only that
handler of a click. The other rules of the hyperlinks have no spec yet.

## Non-goals

- A click on an OSC 8 hyperlink. The frontend follows it itself, and it asks no handler.
- The menu of a hyperlink.

## Concepts

- **A file hyperlink** is a hyperlink that a filter found in the output and that names a file. An OSC 8 hyperlink is
  not a file hyperlink, also when its URL names a file.
- **A handler** is an extension of the `TerminalFileHyperlinkClickHandler` extension point of the frontend.
- **The backend follows a hyperlink** when it opens the target of the hyperlink in the project of the terminal.

## Requirements

### Requirement: The click on a file hyperlink: A handler of a plugin opens the file in place of the terminal

The frontend SHALL ask the `TerminalFileHyperlinkClickHandler` extension point on a click on a file hyperlink that a
filter found. A click that a handler opens MUST NOT reach the backend.

#### Scenario: A handler opens the file
- **WHEN** the user clicks a file hyperlink, and a handler returns `true`
- **THEN** the backend does not follow the hyperlink
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/hyperlinks/TerminalFileHyperlinkClickHandlerTest.kt (`a handler opens a file hyperlink in place of the terminal`)

### Requirement: The click on a file hyperlink: The terminal opens the file when no handler opens it

The backend MUST follow the click on a file hyperlink when no handler returns `true`.

#### Scenario: A handler declines
- **WHEN** the user clicks a file hyperlink, and the handler returns `false`
- **THEN** the backend follows the hyperlink
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/hyperlinks/TerminalFileHyperlinkClickHandlerTest.kt (`a handler opens a file hyperlink in place of the terminal`)

### Requirement: The click on a file hyperlink: A hyperlink that names no file asks no handler

The frontend MUST NOT ask a handler on a click on a hyperlink that names no file.

#### Scenario: A hyperlink of another kind
- **WHEN** the user clicks a hyperlink that names no file
- **THEN** no handler gets the click, and the backend follows the hyperlink
  [@test] community/plugins/terminal/tests/src/com/intellij/terminal/tests/reworked/hyperlinks/TerminalFileHyperlinkClickHandlerTest.kt (`a hyperlink that names no file is not offered to a handler`)

## References

- [The decision](../../changes/archive/2026-12-14-the-frontend-asks-a-handler-before-it-follows-a-file-hyperlink/design.md),
  why the hook is on the frontend and what a handler returns.
