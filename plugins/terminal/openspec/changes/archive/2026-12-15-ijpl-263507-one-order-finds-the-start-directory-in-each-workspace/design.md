# One order finds the start directory of a new tab in each workspace

## Context

A JetBrains Focus workspace shows several member projects in one frame. Its host project owns the Terminal tool
window, and it has no folder of the user. A tab of the host took the start options of the active member, and the host
and the hidden guest had checks of their own. The issue is https://youtrack.jetbrains.com/issue/IJPL-263507.
The [startup spec](../../../specs/startup/spec.md) states the behavior. The
[settings decisions](../2026-12-15-ijpl-263507-the-workspace-keeps-the-start-options/design.md) of the same issue
give the start options that a tab reads.

## Decisions

### D1. One order finds the start directory of a tab with no requested directory, in every workspace.

The contextual directory comes first, then the Start directory, as in a usual project before. So one rule holds in
every product, and the contextual directory works in a JetBrains Focus workspace too. The order is a function next to
`LocalOptionsConfigurer`, not a member of the service of the start options, because it uses the editors too. See
[the default order](../../../specs/startup/spec.md#requirement-the-default-start-directory-the-first-existing-directory-of-the-order-wins).

### D2. The contextual directory comes from the project of the selected editor, then from the primary project.

Python gives the module of the file that is selected in the editor of a project. A tab follows the file that the user
works on, also when it belongs to the second member. See
[the contextual directory](../../../specs/startup/spec.md#requirement-the-contextual-directory-the-project-of-the-selected-editor-gives-the-contextual-directory).

### D3. The context project of a process comes from `Workspace.projects`.

`Workspace.projects` is the API of the platform for the members. See
[the context project](../../../specs/startup/spec.md#requirement-the-context-project-the-project-of-the-workspace-that-holds-the-working-directory-configures-the-process).

## Alternatives rejected

- **D1:**
  - **The Start directory of the workspace before the contextual directory.** The order of a workspace then differs
    from the order of a usual project.
  - **No contextual directory in a workspace.** A Python project then starts outside its module in a workspace only.
  - **The order as a member of the service of the start options.** The service then depends on the editors, and it
    serves more than the settings.
- **D2:**
  - **The contextual directory of the primary project only.** It follows the file of the primary project while the
    user edits another member.
  - **The active project of the frame, from 2026-12-02.** The focus of a tool window changes it, so the user cannot
    predict it.
- **D3:**
  - **`IdeFrameGuests`.** It is a detail of the frame, and each caller must leave out its hidden guest.

## Consequences

- `TerminalToolWindowTabsManager` and `TerminalToolWindowManager` still give the manager of the frame owner. Their move
  to workspace services is a later change.
- A tab of the files project of a JetBrains Focus workspace follows the order of the workspace, not the user home.
