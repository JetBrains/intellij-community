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
- The file must exist on disk.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`an in-memory shell file gets no configuration`)
- A shebang is optional.
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a standalone trusted shell file on disk gets a configuration`; `a shell file without a shebang gets the default shell`)

## Association Rules

A Shell Script configuration matches the file when all three conditions hold:

- The configuration runs a script file.
- The script path matches the file path.
- The working directory matches the file's parent directory.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (
  `a script file gets one temporary configuration, and a second run reuses it`;
  `a saved configuration with a last slash in its paths is found`
)

The configuration name, interpreter, environment, before-run tasks, and output destination can change while the file remains linked.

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
| Run a file without a shebang. | No match. | The new configuration uses the default shell and leaves the interpreter options empty. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a shell file without a shebang gets the default shell`; `a shell file without a shebang ignores terminal startup arguments`) |
| Run when the configuration service cannot configure the file. | The service supplies no configuration. | The IDE can run the file directly in the terminal. | [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`a file without a run configuration runs directly`) |

For a new configuration, the IDE reads the interpreter and its options from the shebang when the file has one.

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
| **Cancel** | The user has made no changes with **Apply**. | The configuration list stays as it was. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`Cancel in the editor dialog adds no configuration`) |
| **Apply** | The dialog contains a new configuration. | The IDE adds the configuration to the list and keeps the dialog open. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`Apply adds the new file configuration and keeps the editor dialog open`) |
| **Cancel** | The user has clicked **Apply** on a new configuration. | The configuration that **Apply** added stays in the list. **Cancel** discards only the changes that the user has not applied. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`Cancel after Apply keeps the new file configuration that Apply added`) |

The design specifies the **Cancel** behavior after **Apply**. See UX-3913, Handoff, Saved configurations: "Apply saves without closing. Cancel discards unapplied changes."

## Changes to Files and Configurations

| What changed | Association | Result on the next gutter action | Tests |
| --- | --- | --- | --- |
| Rename the configuration. | The configuration still matches. | Run and Modify find the same configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`changes to run settings preserve the association with the shell file`) |
| Change the interpreter, environment, before-run tasks, or output destination. | The configuration still matches. | Run uses the edited settings. A manual change to the interpreter or its options stops automatic interpreter updates. | Association and interpreter updates — [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`changes to run settings preserve the association with the shell file`; `a temporary configuration keeps the interpreter that the user set`) |
| Set another working directory. | The configuration stops matching the file. | Run and Modify look for a configuration with the file's parent directory. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the run configuration list uses the saved directory and the gutter uses the shell file directory`) |
| Switch the configuration to command mode or change its script path. | The configuration stops matching the file. | Run and Modify find or create a configuration that matches the file. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`switching to command mode breaks the association with the shell file`; `changing the script path breaks the association with the original shell file`) |
| Remove the matching configuration from the list. | The association ends. | If no other configuration matches, Run creates a temporary configuration. Modify opens the dialog to create one. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the gutter creates a configuration after the matching configuration is removed`) |
| Edit the script body. | The configuration still matches. | Run uses the current file contents. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the gutter runs the edited script body with the same configuration`) |
| Change the shebang. | The configuration still matches. | Run refreshes the interpreter and options in a temporary configuration if the user has kept the values from the file. Saved configurations and manual interpreter settings keep their values. Modify opens the configuration with its current interpreter settings. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a temporary configuration of a shell file gets the interpreter of a changed shebang`; `a saved configuration of a shell file keeps its interpreter after a change of the shebang`; `a temporary configuration keeps the interpreter that the user set`; `Cancel preserves the interpreter of an existing temporary configuration`) |
| Remove the shebang. | The file stays eligible and the configuration still matches. | A temporary configuration that uses the file's interpreter switches to the default shell on the next Run. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a temporary configuration of a shell file gets the default shell after a removal of the shebang`) |
| Rename or move the file through IDE refactoring. | The script path follows the file. The working directory follows if it matched the previous parent directory. | Run and Modify reuse the configuration if its working directory matches the current parent. Otherwise, they find or create another configuration. | Path and directory updates — [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationRenameTest.kt (`a script path with a trailing slash follows the rename of the file`; `a working directory follows the file through move and undo`; `another working directory stays after the move of the file`) |
