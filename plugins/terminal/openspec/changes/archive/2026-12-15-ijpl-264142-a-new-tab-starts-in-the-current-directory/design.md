# New Tab and the predefined-session dropdown start a tab in the current directory of the selected Reworked tab

## Context

New Tab and the predefined-session dropdown opened a new tab in the Start directory. In a JetBrains Light workspace
with many projects, no single Start directory fits. The issue is https://youtrack.jetbrains.com/issue/IJPL-264142.
The [start-directory spec](../../../specs/start-directory/spec.md) states the behavior.

## Decisions

### D1. A new tab of New Tab and of the dropdown requests the current directory of the selected tab.

The directory of the current tab fits each case, also a usual project. The user sees the selected tab, so the result
is predictable. See
[the new tab](../../../specs/start-directory/spec.md#requirement-the-new-tab-new-tab-and-the-predefined-session-dropdown-request-the-current-directory-of-the-selected-tab).
Revisit it when many users ask for the Start directory in each new tab.

### D2. An application option turns it off, and the option is on by default.

The behavior helps most users, so it is the default. A user who wants the Start directory turns the option off. The
option is not per project, because the behavior is a habit of the user.

### D3. Only the Reworked engine follows the option.

The current directory of a Classic tab comes from `TerminalWorkingDirectoryManager`. It waits up to 2 s on the EDT,
and on macOS it runs `lsof`. The Classic engine is obsolete. See
[no current directory](../../../specs/start-directory/spec.md#requirement-the-new-tab-with-no-current-directory-a-new-tab-requests-no-directory).

## Alternatives rejected

- **D1:**
  - **Only in a JetBrains Light workspace.** A usual IDE has the same need.
  - **New Tab only.** A shell of the dropdown is a new tab too.
- **D3:**
  - **The Classic engine too.** Each new Classic tab can freeze the UI for up to 2 s.
  - **A background read of the Classic directory in `requestOpenTerminalTab`.** It adds a code path for an obsolete
    engine.

## Consequences

- A Classic tab keeps the Start directory for a new tab. The Settings window hides the option for the Classic engine.
- New Session in the context menu of a Classic tab still requests no directory.
