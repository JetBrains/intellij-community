---
name: Shell File Run Configuration Association
description: How the IDE finds, creates, and runs configurations for standalone .sh files.
style: plain-1
targets:
  - ../core/src/com/intellij/sh/run/ShModifyRunConfigurationAction.kt
  - ../core/src/com/intellij/sh/run/ShRunFileAction.kt
  - ../core/src/com/intellij/sh/run/ShRunLineMarkerContributor.java
  - ../core/tests/com/intellij/sh/run/ShRunConfigurationRenameTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt
  - ../execution/src/com/intellij/sh/run/ShRunConfiguration.java
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationProducer.java
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationProfileState.java
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationStarterImpl.kt
---

# Shell File Run Configuration Association

Status: Active
Date: 2026-12-16

## Summary

**Run** and **Modify Run Configuration** in the gutter use the same rules to find a Shell Script run configuration for a `.sh` file.
The context menu also uses these rules for a `.sh` file with a shebang.

## Scope

This specification covers standalone `.sh` files with or without a shebang.

## Eligibility

- The IDE must recognize the file as a standalone Shell Script file.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a standalone trusted shell file on disk gets a configuration`; `a shell root in a file with multiple languages gets no configuration`)
- The file must be valid.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a deleted shell file gets no configuration`)
- The file must be trusted.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`an untrusted shell file gets no configuration`)
- The file must have a parent directory.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a shell file without a parent directory gets no configuration`)
- The file must exist on disk. For a file in memory, the IDE hides the gutter icon, **Run**, and **Modify Run Configuration**. It also creates no configuration.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`an in-memory shell file gets no configuration`)
  [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`a file in memory gets no gutter icon, no gutter actions, and no configuration`)
- A shebang is optional.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a standalone trusted shell file on disk gets a configuration`; `a shell file without a shebang gets the default shell`)

## Interpreter

If the shebang contains multiple space-separated words, the IDE treats the last word as an option when it has no path separator.
The IDE uses the preceding text as the interpreter. For example, `#!/usr/bin/env bash` gives `/usr/bin/env` and `bash`.
Without a separate option, the IDE uses the full shebang text after `#!` as the interpreter.
Without a shebang, the IDE uses the default shell and leaves the interpreter options empty.

| Shebang | Interpreter | Options | Tests |
| --- | --- | --- | --- |
| `#!/bin/bash` | `/bin/bash` | Empty | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the editor dialog fills in the script path, parent directory, and interpreter for a new configuration`) |
| `#!/bin/zsh -e` | `/bin/zsh` | `-e` | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a change of the shebang of a shell file gives a new configuration`) |
| `#!/usr/bin/env bash` | `/usr/bin/env` | `bash` | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a shell file takes the last word of its shebang as the option when the word has no path separator`) |
| `#!/usr/bin/env -S uv run --script` | `/usr/bin/env -S uv run` | `--script` | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a shell file takes the last word of its shebang as the option when the word has no path separator`) |
| No shebang | The default shell | Empty | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a shell file without a shebang gets the default shell`) |

A file of another language splits its shebang at the first word. So the same shebang `#!/usr/bin/env -S uv run --script` in a `.py` file gives `/usr/bin/env` and `-S uv run --script`. See [Shebang File Run Configuration Association](shebang-file-run-configuration-association.spec.md#interpreter).

## Association Rules

The gutter finds a Shell Script configuration for the file when all four conditions hold:

- The configuration runs a script file.
- The script path matches the file path.
- The working directory matches the file's parent directory.
- The interpreter and the interpreter options are the values that the file gives now. See [Interpreter](#interpreter).

For a file without a shebang, the context menu uses the first three conditions to find an existing configuration.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the context menu finds a shell file without a shebang without resolving the default shell`)

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (
  `a script file gets one temporary configuration, and a second run reuses it`;
  `a saved configuration with a last slash in its paths is found`;
  `a change of the interpreter or its options makes Run and Modify create a configuration`
)

So a new interpreter gives a new configuration.
For example, the user changes the interpreter of the configuration of a `#!/bin/zsh` file to `/bin/bash`.
The next **Run** in the gutter creates a temporary configuration with `/bin/zsh`.
The configuration with `/bin/bash` stays in the list, and the run configuration list runs it with `/bin/bash`.

The configuration name, environment, before-run tasks, and output destination can change while the file remains linked.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`changes to run settings preserve the association with the shell file`)

For `/project/scripts/build.sh`, the working directory must be `/project/scripts` to match the file.
The user can save a configuration with `/project` as its working directory and run it from the run configuration list.
**Run** and **Modify Run Configuration** in the gutter still look for a configuration with `/project/scripts` as its working directory.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the run configuration list uses the saved directory and the gutter uses the shell file directory`)

## Run Configuration Lifecycle

| Step | Configuration match | Result | Tests |
| --- | --- | --- | --- |
| Run the file for the first time. | No match. | The IDE creates and runs a temporary configuration. It fills in the script path, working directory, and interpreter. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a script file gets one temporary configuration, and a second run reuses it`) |
| Run the same file again. | A configuration matches. | The IDE runs the matching configuration. The run uses its environment, before-run tasks, and output destination. | Configuration reuse — [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a script file gets one temporary configuration, and a second run reuses it`) |
| Run a file without a shebang. | No match. | The new configuration uses the default shell and leaves the interpreter options empty. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a shell file without a shebang gets the default shell`) |
| Run when the configuration service cannot configure the file. | The service supplies no configuration. | The IDE can run the file directly in the terminal. | [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`a file without a run configuration runs directly`) |
| Run the file from its context menu. | See [Association Rules](#association-rules). | The context menu runs the matching configuration. Without a match, it creates a temporary configuration with the interpreter of the file. The gutter finds this configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the context menu finds the configuration of a shell file only with the interpreter of the file`; `the gutter reuses a configuration from the context menu until a change of the shebang`; `the gutter reuses a configuration from the context menu of a shell file without a shebang`) |

When the user runs the configuration from the run configuration list, the IDE uses the settings stored in that configuration.

## Modify Run Configuration Dialog

**Modify Run Configuration** opens a matching configuration with its current settings.
If no configuration matches, the dialog opens a new one with the script path, the parent directory, and the interpreter.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (
  `the editor dialog opens the existing configuration of a file`;
  `the editor dialog fills in the script path, parent directory, and interpreter for a new configuration`
)

| Button | When | Result | Tests |
| --- | --- | --- | --- |
| **OK** | The dialog contains a new configuration. | The IDE adds and selects a saved configuration (`isTemporary == false`). | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`OK in the editor dialog adds a new configuration of a file as a saved configuration`) |
| **OK** | The dialog contains an existing temporary configuration. | The IDE saves the same configuration (`isTemporary == false`). | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`OK in the editor dialog saves the existing temporary configuration of a file`) |

See the [shared configuration editor rules](shared-run-configuration.spec.md#edit-configurations) for the buttons.

## Changes to Files and Configurations

| What changed | Association | Result on the next gutter action | Tests |
| --- | --- | --- | --- |
| Rename the configuration. | The configuration still matches. | Run and Modify find the same configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`changes to run settings preserve the association with the shell file`) |
| Change the environment, before-run tasks, or output destination. | The configuration still matches. | Run uses the edited settings. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`changes to run settings preserve the association with the shell file`) |
| Change the interpreter or its options. | The configuration stops matching the file in the gutter. It also stops matching in the context menu if the file has a shebang. | Run creates a temporary configuration with the interpreter of the file. Modify opens a new configuration with that interpreter. The edited configuration stays in the list. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a change of the interpreter or its options makes Run and Modify create a configuration`; `the context menu finds the configuration of a shell file only with the interpreter of the file`) |
| Set another working directory. | The configuration stops matching the file. | Run and Modify look for a configuration with the file's parent directory. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the run configuration list uses the saved directory and the gutter uses the shell file directory`) |
| Switch the configuration to command mode or change its script path. | The configuration stops matching the file. | Run and Modify find or create a configuration that matches the file. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`switching to command mode breaks the association with the shell file`; `changing the script path breaks the association with the original shell file`) |
| Remove the matching configuration from the list. | The association ends. | If no other configuration matches, Run creates a temporary configuration. Modify opens the dialog to create one. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the gutter creates a configuration after the matching configuration is removed`) |
| Edit the script body. | The configuration still matches. | Run uses the current file contents. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the gutter runs the edited script body with the same configuration`) |
| Change the shebang. | The configuration stops matching the file if the shebang gives another interpreter or other options. | Run creates a temporary configuration with the new interpreter. Modify opens a new configuration with it. The previous configuration keeps its interpreter and stays in the list. A configuration from the context menu follows the same rule. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a change of the shebang of a shell file gives a new configuration`; `a saved configuration of a shell file keeps its interpreter after a change of the shebang`; `the gutter reuses a configuration from the context menu until a change of the shebang`; `Modify after a change of the shebang opens a new configuration, and Cancel keeps the old one`) |
| Remove the shebang. | The file stays eligible. The configuration stops matching the file unless it uses the default shell without options. | Run creates a temporary configuration with the default shell. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a removal of the shebang of a shell file gives a new configuration with the default shell`) |
| Change the default shell for a file without a shebang. | The configuration stops matching the file. | Run creates a temporary configuration with the new default shell. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a shell file without a shebang gets a new configuration after a change of the default shell`) |
| Rename or move the file through IDE refactoring. | The script path follows the file. The working directory follows if it matched the previous parent directory. | Run and Modify reuse the configuration if its working directory matches the current parent. Otherwise, they find or create another configuration. | Path and directory updates — [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationRenameTest.kt (`a script path with a trailing slash follows the rename of the file`; `a working directory follows the file through move and undo`; `another working directory stays after the move of the file`) |
