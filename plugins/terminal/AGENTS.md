# Terminal

This directory is the Terminal plugin of the IntelliJ IDEs, `org.jetbrains.plugins.terminal`. The issues are in the
YouTrack project IJPL, subsystem `Tools. Terminal`.

## Implementations

The setting `TerminalEngine` selects one of three implementations.

| Implementation | State | Core classes and packages |
| --- | --- | --- |
| Reworked, `REWORKED` | The main implementation. New work goes here. | The `frontend/` module, `com.intellij.terminal.frontend`: `TerminalViewImpl` in `view/impl/`, `TerminalToolWindowTabsManager` in `toolwindow/`. The shared models in `src/`: `TerminalOutputModel` in `org.jetbrains.plugins.terminal.view`, `TerminalSession` in `session.impl`, `TerminalSessionModel` in `block.reworked`. The `backend/` module, `com.intellij.terminal.backend`. |
| Classic, `CLASSIC` | The oldest implementation. Obsolete. | `ShellTerminalWidget`, `LocalTerminalDirectRunner` and the package `classic` in `src/`. `JBTerminalWidget` in `community/platform/terminal/`. |
| New Terminal, `NEW_TERMINAL` | The experimental block terminal. Deprecated. | The package `org.jetbrains.plugins.terminal.block` in `src/`: `BlockTerminalView`, `TerminalWidgetImpl`. The package `exp` is a deprecated alias. The subpackage `block.reworked` belongs to the Reworked terminal. |

The Reworked terminal runs one of two emulators. `TerminalEmulatorType` selects it.

- Ghostty, the main emulator and the default. The registry key `terminal.use.ghostty.emulator` turns it on. The
  `emulator/` module holds the `TerminalEmulator` API and its libghostty-vt implementation in `impl/ghostty/`. The
  session is `GhosttyTerminalSession` in `frontend/.../session/ghostty/`.
- JediTerm. The session is `JediTerminalSession` in `frontend/.../session/jediterm/`. Based on the JediTerm library.

## Modules

The modules of this directory:

| Module | Directory | Purpose |
| --- | --- | --- |
| `intellij.terminal` | `src/`, `resources/` | The main module: the settings, the tool window, the shared models and the RPC API of the Reworked terminal, the Classic and the New Terminal, and the shell integration scripts in `resources/shell-integrations/`. |
| `intellij.terminal.frontend` | `frontend/` | The UI and the sessions of the Reworked terminal. In Remote Development, it runs in the JetBrains Client. |
| `intellij.terminal.backend` | `backend/` | The backend part of the Reworked terminal: the RPC implementations, the hyperlink filters and the persistent sessions. |
| `intellij.terminal.emulator` | `emulator/` | The `TerminalEmulator` API and its Ghostty implementation over libghostty-vt. `downloads.bzl` gets the native library, and `libGhosttyVtVersion` pins it. |
| `intellij.terminal.completion` | `completion/` | The shell command completion: the command specs, the command parser and the suggestions. |
| `intellij.terminal.completion.ml` | `completion-ml/` | The ML ranking of the shell command completion. |
| `intellij.terminal.libraries.completionDbWithExtensions` | `libraries/` | The Maven library `completion-db-with-extensions`: the database of the command specs. |
| `intellij.terminal.execution` | `execution/` | Run a typed command as an IDE feature: the Run Anything bridge and the command that opens a file. Classic Terminal only.|
| `intellij.terminal.sh` | `sh/` | The integration with the Shell Script plugin.|
| `intellij.terminal.cloud` | `cloud/` | The terminal of a remote server connection, `CloudTerminalProviderImpl`. |
| `intellij.terminal.tests` | `tests/` | The tests of the plugin, also of the frontend and the backend. |

The Terminal team also owns this module outside this directory:

| Module | Directory | Purpose |
| --- | --- | --- |
| `intellij.platform.terminal` | `community/platform/terminal/` | The JediTerm widget of the platform, `JBTerminalWidget`, and `TerminalExecutionConsole`, the console of a run configuration with a PTY. Other plugins use it without the Terminal plugin. Its API is public. |

In an Ultimate checkout, [`plugins/terminal/AGENTS.md`](../../../plugins/terminal/AGENTS.md) lists the Ultimate-only modules of the Terminal.

Many other plugins integrate with the Terminal in their own `terminal` modules, for example Java, Python, Git, Air and
the MCP server. Other teams own them. List them with `./community/tools/fd.cmd -t f -i 'terminal.*\.iml$'`.

## Read before you act

| Before you | Read |
| --- | --- |
| plan a change or diagnose a bug | The spec of the area and the decisions that its References section links. [`openspec/README.md`](openspec/README.md) lists the specs. An area without a spec can have a design doc of the old format in [`docs/design/`](docs/design/). Keep that doc current when your change touches its area. |
| start a task, write a spec or a decision | The `openspec` skill, the [`config.yaml`](openspec/config.yaml) of the root, and "The work of a task" in [`openspec/README.md`](openspec/README.md). An Ultimate-only area has the root `plugins/terminal/openspec/` of the Ultimate repository. |
| finish a task | "The docs gate" and "After a task" in [`openspec/README.md`](openspec/README.md). |

## Rules

- The code takes precedence over a document. When a spec, a decision or a design doc disagrees with the code, say so
  in your report. Fix the document in the same change when the change touches the area, else in its own commit.
- A code comment names no ticket by default. When it must, it names the ticket by its ID, such as `IJPL-247248`. Only a
  Markdown file links a ticket by its URL.
- A code comment cites an archived decision as `decision <YYYY-MM-DD>-<id>, D<N>`.
- A commit subject follows the `commits` skill, with the subsystem `terminal`. A change with a ticket has the subject
  `[terminal] <ticket ID> <subject>`. A change that does not change the product, such as a test, docs or setup
  change, has the subject `<label> terminal: <subject>`, with a label of the skill.
- When a change breaks a requirement or a decision, stop and ask.
- Write a fact about the Terminal into a spec, a decision or a KDoc, not into your private memory.
- The report of each task ends with the line "Docs:". It names the specs, the decisions and the design docs that
  changed, or it says why none needed a change.

## Tests

`./community/tools/bt.cmd --module intellij.terminal.tests --filter <FQN>`. The emulator tests are in
`intellij.terminal.emulator.tests`, the completion tests in `intellij.terminal.completion.tests`.
