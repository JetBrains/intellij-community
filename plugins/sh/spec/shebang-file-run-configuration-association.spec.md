---
name: Shebang File Run Configuration Association
description: How the IDE finds, creates, and runs configurations for files of other languages with a shebang, such as .py files.
style: plain-1
targets:
  - ../core/src/com/intellij/sh/parser/ShShebangParserUtil.java
  - ../core/src/com/intellij/sh/run/ShModifyRunConfigurationAction.kt
  - ../core/src/com/intellij/sh/run/ShRunFileAction.kt
  - ../core/src/com/intellij/sh/run/ShRunLineMarkerContributor.java
  - ../core/tests/com/intellij/sh/run/ShRunConfigurationRenameTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt
  - ../execution/src/com/intellij/sh/run/ShRunConfiguration.java
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationProducer.java
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationStarterImpl.kt
---

# Shebang File Run Configuration Association

Status: Active
Date: 2026-12-16

## Summary

A file of another language with a shebang gets the same gutter actions as a `.sh` file: **Run** and **Modify Run Configuration**.
Both actions use a Shell Script run configuration that runs the file with the interpreter of its shebang.
The design of UX-3913 specifies this. See Handoff, Gutter actions: "A file with a shebang uses the same gutter actions."

## Scope

This specification covers files that are not Shell Script files and have a shebang on the first line, such as `hello.py` or `tool.rb`.
For `.sh` files, see [Shell File Run Configuration Association](shell-file-run-configuration-association.spec.md).
The rules apply when no language plugin claims the file. For example, with the Python plugin, a `.py` file gets the run configurations of Python. The UX-3913 design shows the flow for `hello.py` without a language plugin.

## Eligibility

- The first line of the file must start with `#!`. A file of another language without a shebang gets no configuration and no gutter icon.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a file of another language without a shebang gets no configuration`; `a file of another language without a shebang opens no editor dialog`)
- The shebang must name an interpreter. For a file with an empty shebang (`#!`), **Run** runs the file directly, and **Modify Run Configuration** is hidden.
  [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`Modify Run Configuration is hidden when the file has no applicable configuration`)
- The file must exist on disk. For a file in memory, the IDE hides the gutter icon, **Run**, and **Modify Run Configuration**. It also creates no configuration.
  [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`a file in memory gets no gutter icon, no gutter actions, and no configuration`)
- The file must have a parent directory.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a file of another language without a parent directory gets no configuration`)
- The file must be trusted. For an untrusted file, the IDE hides the gutter actions.
  [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`the gutter actions are hidden for an untrusted file of another language`)
- No language plugin may claim the file. A plugin claims its files through `ShRunnerAdditionalCondition`. The Python plugin claims each `.py` file. The JavaScript plugin claims each JavaScript file, but not a TypeScript file. For a claimed file, the IDE hides the gutter icon, **Run**, and **Modify Run Configuration**.
  [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`the gutter actions are hidden for a file of another language that a language plugin claims`)

## Interpreter

The IDE takes the first word of the shebang as the interpreter and the other words as the interpreter options.
So the file does not have to be executable.
**The Terminal shows the command `<interpreter> <options> <script path>`, for example `/usr/bin/env python3 /project/hello.py`.
The UX-3913 prototype shows `./hello.py` in the Terminal, but its execution is simulated. The IDE keeps the run through the interpreter.**
See [Differences from the Design](#differences-from-the-design).

| Shebang | Interpreter | Options | Tests |
| --- | --- | --- | --- |
| `#!/usr/bin/env python3` | `/usr/bin/env` | `python3` | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a file of another language with a shebang gets a configuration with the interpreter of the shebang`) |
| `#!/usr/bin/env -S uv run --script` | `/usr/bin/env` | `-S uv run --script` | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a file of another language takes the first word of a long shebang as the interpreter`) |

## Association Rules

A Shell Script configuration matches the file when all four conditions hold:

- The configuration runs a script file.
- The script path matches the file path.
- The working directory matches the file's parent directory.
- The interpreter and the interpreter options are the values that the shebang gives now. See [Interpreter](#interpreter).

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (
  `a saved configuration with the script path, parent directory, and interpreter of a file of another language matches the file`;
  `command mode breaks the association with a file of another language`;
  `another script path breaks the association with a file of another language`;
  `another working directory breaks the association with a file of another language`;
  `another interpreter breaks the association with a file of another language`
)

So a new interpreter gives a new configuration, as for a `.sh` file. See [Shell File Run Configuration Association](shell-file-run-configuration-association.spec.md#association-rules).

## Run Configuration Lifecycle

| Step | Configuration match | Result | Tests |
| --- | --- | --- | --- |
| Run the file for the first time. | No match. | The IDE creates and runs a temporary configuration with the file name as its name. It fills in the script path, working directory, interpreter, and options. By default, the script output appears in the **Terminal** tool window. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a file of another language with a shebang gets a configuration with the interpreter of the shebang`; `the first gutter run of a file of another language with a shebang uses the terminal`) |
| Run the same file again. | A configuration matches. | The IDE runs the matching configuration and creates no other configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a file of another language with a shebang gets a configuration with the interpreter of the shebang`) |
| Run the file when the configuration service cannot configure it. | The service supplies no configuration. | The IDE runs the file directly in the terminal with no interpreter. The system reads the shebang, so the file must be executable. | [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`the terminal runs a file of another language with a shebang directly when the starter supplies no configuration`) |
| **Open the context menu of the file.** | **Not applicable.** | **The context menu offers no Shell Script configuration. `ShRunConfigurationProducer` accepts only Shell Script files. The design of UX-3913 does not specify this behavior. With a language plugin, such as Python, the context menu offers the run configuration of that plugin.** | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the file context menu offers no Shell Script configuration for a file of another language with a shebang`) |

When the user runs the configuration from the run configuration list, the IDE uses the settings stored in that configuration.

## Modify Run Configuration Dialog

The dialog opens a matching configuration with its current settings.
If no configuration matches, the dialog opens a new one with the script path, the parent directory, the interpreter, and the options.
The dialog shows the **Interpreter path** and **Interpreter options** rows when they have a value. See [Differences from the Design](#differences-from-the-design).

See the [shared configuration editor rules](shared-run-configuration.spec.md#edit-configurations) for the buttons.
For how **OK** saves a new or a temporary configuration from the gutter, see the [file dialog rules](shell-file-run-configuration-association.spec.md#modify-run-configuration-dialog).

## Changes to Files and Configurations

| What changed | Association | Result on the next gutter action | Tests |
| --- | --- | --- | --- |
| Change the shebang. | The configuration stops matching the file if the shebang gives another interpreter or other options. | Run creates a temporary configuration with the new interpreter and options. Modify opens a new configuration with them. The previous configuration keeps its values and stays in the list. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a change of the shebang of a file of another language gives a new configuration`; `a saved configuration of a file keeps its interpreter after a change of the shebang`) |
| Change the interpreter or its options in the configuration. | The configuration stops matching the file. | Run and Modify find or create a configuration with the interpreter and options of the shebang. The edited configuration stays in the list. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`another interpreter breaks the association with a file of another language`) |
| Remove the shebang. | The file is no longer eligible. | The gutter icon disappears. The configuration stays in the list. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a file of another language loses its gutter icon after a removal of the shebang and keeps its configuration`) |
| Rename the file. | The script path follows the file. | Run and Modify reuse the configuration. | Script path only — [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationRenameTest.kt (`a configuration of a file of another language follows the rename of the file`) |
| Move the file. | The script path follows the file. The working directory follows if it matched the previous parent directory. | Run and Modify reuse the configuration if its working directory matches the new parent directory. | Script path only — [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationRenameTest.kt (`a configuration of a file of another language follows the move of the file`) |
| Change the working directory, switch to command mode, or change the script path. | The configuration stops matching the file. | Run and Modify find or create a configuration that matches the file. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`command mode breaks the association with a file of another language`; `another script path breaks the association with a file of another language`; `another working directory breaks the association with a file of another language`) |


## Differences from the Design

The UX-3913 prototype shows the gutter flow for `hello.py` in Gutter actions, steps 6–10. The IDE differs from it in these points. The IDE behavior stays as this table states.

| Topic | Design | IDE | Why the IDE keeps its behavior |
| --- | --- | --- | --- |
| The command in the Terminal | The Terminal shows `./hello.py`. This command needs the executable bit. The prototype says that its execution is simulated. | The Terminal shows `<interpreter> <options> <script path>`, for example `/usr/bin/env python3 /project/hello.py`. The file does not have to be executable. | A file without the executable bit runs. A new file from the IDE, a file from an archive, or a file from a Windows checkout often has no executable bit. With `./hello.py`, the first run of such a file fails with `permission denied`. The run uses the interpreter that the dialog shows. The user can change it, for example to `python3.12`, and run the configuration from the run configuration list. With `./hello.py`, the interpreter fields have no effect. The run works the same on each OS. `./hello.py` cannot work on Windows. The design does not require `./hello.py`, because its execution is simulated. The design requires a run by the shebang, and the IDE does that. |
| The interpreter in the Modify dialog | The dialog shows Name, Store as project file, Run (Script), Script, Working directory, and Modify options. It shows no interpreter. | The dialog also shows **Interpreter path** (`/usr/bin/env`) and **Interpreter options** (`python3`), because the IDE fills them in from the shebang. | The run uses these values, so the dialog shows what runs. |
| The context menu of the file | The design does not specify the context menu. | The context menu offers no Shell Script configuration. With a language plugin, such as Python, it offers the run configuration of that plugin. | `ShRunConfigurationProducer` accepts only Shell Script files. The design does not ask for a change. |
