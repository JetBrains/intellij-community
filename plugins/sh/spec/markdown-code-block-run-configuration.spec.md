---
name: Markdown Code Block Run Configuration
description: How a run of a shell code block in a Markdown file finds or creates a Shell Script run configuration.
style: plain-1
targets:
  - ../core/src/com/intellij/sh/run/ShCommandShell.kt
  - ../core/src/com/intellij/sh/run/ShRunConfigurationStarter.kt
  - ../core/tests/com/intellij/sh/run/ShCommandShellTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationStarterImpl.kt
  - ../markdown/src/com/intellij/sh/markdown/ShMarkdownRunConfigurations.kt
  - ../markdown/src/com/intellij/sh/markdown/ShMarkdownRunner.kt
  - ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt
---

# Markdown Code Block Run Configuration

Status: Active
Date: 2026-12-16

## Summary

A shell code block in a Markdown file has a run icon in the gutter and in the preview.
**Run** sends the block to a terminal tab. The IDE also finds or creates a temporary Shell Script run configuration for the run.
The gutter menu of the block names **Run** after the fence language, as the UX-3913 design does in step 12.
A `bash` block gets **Run Bash Snippet**, a `zsh` block gets **Run Zsh Snippet**, and a PowerShell block gets **Run PowerShell Snippet**.

[@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`terminal fence markers use the frontend runner`)

The user can then run the same command again from the run configuration list.
**Modify Run Configuration** opens the configuration of the block in the editor dialog.

## Scope

This specification covers code blocks in Markdown files.
For code blocks in an Air chat, see [Air Chat Code Block Run Configuration](air-chat-code-block-run-configuration.spec.md).
For the buttons of the configuration editor, see [Shared Shell Script Run Configuration Rules](shared-run-configuration.spec.md#edit-configurations).
The UX-3913 design shows a Markdown code block in the Gutter actions prototype, steps 11–15, and on the Handoff page Gutter actions.
In the design, a `bash` block in `README.md` runs as the temporary configuration `README.md: bash`. **Modify Run Configuration…** then saves it.

## Eligibility

- The fence language must be a Shell Script language, such as `bash`, `sh`, `zsh`, or `shell`, or PowerShell.
  [@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`block run marker is shown for shell code fence`; `PowerShell block reaches the frontend intact without the language plugin`; `unsupported fences have no block marker without a runner`)
- The project must be trusted. In an untrusted project, the IDE asks the user before the run. When the user does not trust the project, the block does not run, and the project stays untrusted.
  [@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`a shell block in an untrusted project asks for trust before the run, and a refusal keeps the project untrusted`)
- **Modify Run Configuration** follows the same trust rule. In an untrusted project, the IDE asks the user before it opens the dialog. When the user does not trust the project, the IDE opens no dialog and adds no configuration.
  [@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`Modify Run Configuration of a shell block in an untrusted project asks for trust, and a refusal sends no request`)
- The run must have a working directory. See [Working Directory](#working-directory).
- An existing terminal tab must report the directory where the shell starts the command. Without it, the block runs, and the IDE creates no configuration.
  [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunnerTest.kt (`a reused terminal reports no directory for a command block without a directory`)
- The call to the backend must succeed. On a failure, the IDE writes a warning to the log, and the block still runs.
  Untested

## Working Directory

A new terminal tab starts in the project directory or in the directory of the Markdown file.
The project directory is the base directory of the project that holds the file. Without it, the IDE uses the directory of the file.

| Condition | Working directory | Tests |
| --- | --- | --- |
| The project directory and the file directory are the same. | That directory. The IDE does not ask. | [@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandWorkingDirectoryTest.kt (`the common project and file directory is the working directory without a menu`) |
| The directories differ, and the Markdown settings have a saved choice. | The saved choice. | [@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`block run marker invokes runner with base directory as working directory`; `block run marker invokes runner with file directory as working directory when setting is enabled`) |
| The directories differ, and the Markdown settings have no saved choice. | The IDE shows a menu with **Run from Project Root Directory** and **Run from Parent Directory of Current File**. The run waits for the choice. The choice of the user goes into the Markdown settings. | [@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandWorkingDirectoryTest.kt (`different directories without a saved choice show a menu that saves the choice`) |

A run in an existing terminal tab uses the directory where the shell of that tab starts the command.
So a `cd build` before the run gives the directory `build`.

[@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunnerTest.kt (`a reused terminal reports the directory where the shell starts the command`)

## Terminal Tab

| Condition | Terminal tab | Tests |
| --- | --- | --- |
| The selected tab of the Terminal tool window started from Markdown in another directory. | The IDE opens a new tab. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunnerTest.kt (`Markdown does not reuse a terminal opened for another directory`) |
| Another selected tab. | The IDE sends the block to that tab. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunnerTest.kt (`workspace Markdown reuses a terminal without a known directory`) |
| The user runs the block from the gutter popup, or a tab started from the same file. | The IDE shows **Choose Terminal** with **New Terminal** and the Markdown tabs. | The gutter popup — [@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`gutter popup action requests the target chooser`). A tab of the same file: Untested. |

A run from the block sends the command text to the terminal. It does not apply the settings of the configuration, such as the environment or the before-run tasks.
A run from the run configuration list applies them. See [Differences from the Design](#differences-from-the-design) and [Open Questions](#open-questions).
Untested

## Shell

The configuration runs the block text as a command, not as a script file.
The IDE takes the shell from the fence language.

| Fence language | Shell of the configuration | Tests |
| --- | --- | --- |
| `bash`, `sh`, or `zsh` | The same shell | [@test] ../core/tests/com/intellij/sh/run/ShCommandShellTest.kt (`bash, sh and zsh give the same shell`) |
| Another language, such as `shell` or `powershell` | Empty. The run uses the default shell. | [@test] ../core/tests/com/intellij/sh/run/ShCommandShellTest.kt (`another shell gives the default shell`) |

## Association Rules

A Shell Script configuration matches the run when all these conditions hold:

- The IDE created the configuration for a code block. A configuration that the user created by hand does not match.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command does not reuse a matching configuration that it did not create`)
- The name is the name of the block, or the name with a number, such as `README.md: bash (1)`.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command gets one temporary configuration with the name, and a second run reuses it`; `the same command in another Markdown file gets its own configuration`; `another command of the same file gets a unique name`)
- The command is the exact block text.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command gets one temporary configuration with the name, and a second run reuses it`; `another command of the same file gets a unique name`)
- The shell is the shell of the fence language.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the same command in another shell gets its own configuration`)
- The working directory is the working directory of the run.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the same command in another working directory gets its own configuration`)
- The configuration runs in the terminal, has the default environment, and has no enabled before-run task.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command configuration runs in the terminal without the environment and the before-run tasks of the template`; `a command does not reuse its configuration with a changed run in the terminal, environment or before-run task`)

Parallel runs of the same block share one configuration.
[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`parallel runs of one command get one configuration`)

The configuration does not keep the path of the Markdown file. The file is part of the match only through the name.
So two files with the same name and the same project directory share one configuration.

## Name

The name is the file name of the Markdown file, a colon, and the fence language, for example `README.md: bash`.
[@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`a Markdown configuration name includes the file name and fence language`)

The fence language is the first word of the info string, as the file writes it. So `bash title=build` gives `README.md: bash`.
[@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`a Markdown configuration name uses the first word of the info string as written`)

A block without a fence language gets the file name, for example `README.md`.
[@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`a Markdown configuration name uses only the file name without a fence language`)

The directories above the file are not part of the name.
[@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`a Markdown configuration name omits parent directories`)

When two configurations get the same name, the second one gets a number, for example `README.md: bash (1)`.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`another command of the same file gets a unique name`)

## Run Configuration Lifecycle

The example uses a `bash` block with the command `pwd` in `/project/README.md`. The working directory is `/project`.

| Step | Configuration match | Result | Tests |
| --- | --- | --- | --- |
| Run the block for the first time. | No match. | The IDE creates a temporary configuration `README.md: bash` with the command `pwd`, the shell `bash`, and the directory `/project`. The Run widget selects it with the icon of a temporary configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command gets one temporary configuration with the name, and a second run reuses it`) |
| Run the same block again. | A configuration matches. | The IDE uses the matching configuration and creates no other configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command gets one temporary configuration with the name, and a second run reuses it`) |
| Run the block often while other runs add temporary configurations. | A configuration matches. | Each run marks the configuration as used, so the limit of temporary configurations does not remove it. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a repeated Markdown command stays when the temporary configuration limit is exceeded`) |
| **Edit the block to `pwd -P`, then run it.** | **No match. The command changed.** | **The IDE creates a temporary configuration `README.md: bash (1)` with the command `pwd -P`. The configuration with `pwd` stays in the list. The design does not show this step. The designer agreed to it.** | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`another command of the same file gets a unique name`) |
| **Run the block with `pwd` in an existing tab at `/project/build`.** | **No match. The directory changed.** | **The IDE creates a temporary configuration with the directory `/project/build`. The configuration with `/project` keeps its directory. The design does not show this step. The designer agreed to it.** | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the same command in another working directory gets its own configuration`) |

The UX-3913 design shows the first run, the second run, and **Modify Run Configuration…** in steps 11–15 of the Gutter actions prototype.
The design does not show a change of the block or a run in another directory.
The designer agreed to the bold rows on 2026-12-15:

- A change of the block text gives a new temporary configuration. A code block has no stable link to a configuration, such as the script path of a file. The text of a block changes, and the user moves and removes blocks.
- A run in another directory gives a new temporary configuration. The IDE does not change the directory of the existing configuration. The same command in two directories can use different files or run different tests. If a run changed the directory, the same entry of the Run widget would then do a different thing.

The Run widget selects the configuration after each run, as the design shows in step 13. The registry key `select.run.configuration.from.context` turns the selection off.
Untested for a code block.

When the user runs the configuration from the run configuration list, the IDE uses the command, the shell, the directory, and the other settings stored in that configuration.

## Modify Run Configuration Dialog

**Modify Run Configuration** is in the gutter menus of the block.
In an untrusted project, it asks for trust first. See [Eligibility](#eligibility).
It finds the working directory first, as [Working Directory](#working-directory) states. Then it looks for a matching configuration.
The dialog opens a matching configuration with its current settings.
If no configuration matches, the dialog opens a new one with the command, the name, the shell, and the working directory.

[@test] ../../markdown/test/src/org/intellij/plugins/markdown/extensions/MarkdownCommandRunnerLineMarkersTest.kt (`both gutter menus let the user modify the run configuration`)
[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (
  `the editor dialog opens the configuration of an earlier run of a command`;
  `OK in the editor dialog adds a new command configuration as a saved configuration`;
  `OK in the editor dialog saves the existing temporary configuration of a command`
)

**OK** adds and selects a new configuration as a saved configuration. For a temporary configuration, **OK** saves it.
See the [shared configuration editor rules](shared-run-configuration.spec.md#edit-configurations) for the other buttons.

## Changes to Files and Configurations

| What changed | Association | Result on the next Run | Tests |
| --- | --- | --- | --- |
| **Edit the command of the block.** | **The command changed.** | **The IDE uses or creates a configuration for the new command. The old configuration stays in the list. The design does not show this. The designer agreed to it.** | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`another command of the same file gets a unique name`) |
| Change the fence language, for example from `bash` to `zsh`. | The name and the shell changed. | The IDE uses or creates a configuration `README.md: zsh` with the shell `zsh`. The old configuration stays in the list. The limit on temporary configurations still applies. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the same command in another shell gets its own configuration`) |
| Rename the Markdown file. | The name changed. | The IDE uses or creates a configuration with the new name. The old configuration stays in the list. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the same command in another Markdown file gets its own configuration`) |
| Move the Markdown file to another directory. | The name stays. The working directory changes only when the run uses the file directory. | With the project directory, the IDE uses the same configuration. With the file directory, it uses or creates a configuration for the new directory. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`moving a Markdown file keeps its configuration when the run uses the project directory`; `moving a Markdown file gives it a new configuration when the run uses the file directory`) |
| Change the text before or after the block. | The configuration still matches. The position of the block is not part of the match. | The IDE uses the same configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`editing text around a Markdown block keeps its configuration`) |
| Rename the configuration. | The configuration stops matching. A numbered name such as `README.md: bash (1)` still matches. | The IDE creates a configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a Markdown command does not reuse its renamed configuration`) |
| Change the environment, enable a before-run task, or turn off the run in the terminal. | The configuration stops matching. | The IDE creates a configuration. The edited configuration stays in the list. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command does not reuse its configuration with a changed run in the terminal, environment or before-run task`) |
| Change the working directory or the shell of the configuration. | The configuration matches runs with the new values and stops matching runs with the old values. A shell other than `bash`, `sh`, or `zsh` matches no run. | A run with the new values uses the edited configuration. A run with the old values creates a configuration. A run from the list uses the edited values. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command from the old directory does not reuse its configuration with an edited directory`; `a command from the new directory reuses its configuration with an edited directory, and a run uses the new directory`; `a command configuration with a shell that no terminal tab gives matches no run`) |
| Change the command of the configuration, or switch it to script file mode. | The configuration stops matching. | The IDE uses or creates a configuration with the current block text. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a Markdown block gets a new configuration when the saved command changes`; `a Markdown block gets a new configuration when its saved configuration switches to script file mode`) |
| Remove the configuration. | The association ends. | The IDE creates a temporary configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command gets a new temporary configuration after a removal of its saved configuration`) |

## Differences from the Design

The UX-3913 prototype shows the Markdown flow in Gutter actions, steps 11–15. The IDE differs from it in this point.

| Topic | Design | IDE | Why the IDE keeps its behavior |
| --- | --- | --- | --- |
| The settings of the configuration in a run from the block | Step 12 says: "Both commands run as one temporary configuration." The Handoff page gives a Markdown block the same route as a shell file, and a gutter run of a shell file runs its configuration. So the design expects that a run from the block applies the environment and the before-run tasks of the configuration. The design does not show a block run after a change of these settings. | A run from the block sends the command text to a terminal tab. The configuration only records the run. A run from the run configuration list applies the settings. | The IDE keeps its behavior until the open question is decided. See [Open Questions](#open-questions). |

## Open Questions

### The settings of the configuration in a run from the block

This behavior needs a review. Until then, a run from the block does not apply the settings of the configuration.

A shell file and a file with a shebang always run their configuration:

1. The IDE finds or creates the configuration. The working directory is in the configuration before the run.
2. The IDE runs the enabled before-run tasks.
3. The IDE adds the environment variables of the configuration to the command.
4. With **Run in terminal**, the IDE uses an open terminal tab only when the tab waits at its prompt with the same shell and the same directory. Otherwise it opens a new tab. Without **Run in terminal**, the output goes to the Run tool window.

A file has no **Choose Terminal**, and its run never goes to a tab that the user selected.

A Markdown code block works the other way:

- The block goes to the selected terminal tab when the tab fits. The configuration only records the run.
- In an open tab, the IDE knows the working directory only after the shell starts the command. So the IDE cannot find the configuration before the run.
- A change of the environment, the before-run tasks, or **Run in terminal** makes the configuration stop matching. So the next run from the block creates a configuration with the default settings, and there is nothing to apply.

**Choose Terminal** shows **New Terminal** and the open Markdown tabs. The user picks a tab, and the block goes to it.
An open tab has its own shell, environment, and directory. It cannot run a before-run task, and it cannot send the output to the Run tool window. It can add the environment variables only to one command.
So a run in a tab that the user picked cannot apply all the settings of the configuration.

These are the options:

| Option | Result | Cost |
| --- | --- | --- |
| Run the block as a file runs. | The block always runs its configuration. The settings apply, as the design expects. The IDE takes an open tab only when it waits at its prompt with the same shell and directory. | The block no longer goes to the tab that the user selected, for example a tab after `cd build`. **Choose Terminal** loses its purpose, or it stays only to send the text without the settings. The environment, the before-run tasks, and **Run in terminal** must leave the match. |
| Apply the settings only in a new tab. | **New Terminal** and a run without a fit tab run the configuration. A run in an open tab sends the text, as now. | One action has two behaviors. The user cannot see which one applies. |
