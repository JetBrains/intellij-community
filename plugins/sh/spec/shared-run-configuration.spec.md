---
name: Shared Shell Script Run Configuration Rules
description: Rules and known bugs that Shell Script files, files with a shebang, Windows batch files, Markdown blocks, and Air chat blocks share.
style: plain-1
targets:
  - ../core/tests/com/intellij/sh/run/ShModifyRunConfigurationDuplicateNameTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationProfileState.java
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationStarterImpl.kt
  - ../../../platform/execution-impl/src/com/intellij/execution/impl/EditConfigurationsDialog.java
  - ../../../platform/execution-impl/src/com/intellij/execution/impl/RunConfigurable.kt
  - ../../../platform/execution-impl/src/com/intellij/execution/impl/SingleConfigurationConfigurable.java
  - ../../../platform/lang-impl/testSources/com/intellij/execution/impl/FrameRunConfigurableTest.kt
---

# Shared Shell Script Run Configuration Rules

Status: Active
Date: 2026-12-21

## Scope

These rules apply to Shell Script configurations from these sources:

- [Shell Script files](shell-file-run-configuration-association.spec.md)
- [Files of other languages with a shebang](shebang-file-run-configuration-association.spec.md)
- [Markdown code blocks](markdown-code-block-run-configuration.spec.md)
- [Air chat code blocks](air-chat-code-block-run-configuration.spec.md)
- [Windows batch files](windows-batch-file-run-configuration.spec.md)

## Edit Configurations

The user can edit the configuration in **Edit Configurations**. The buttons work as follows in the configuration editor.

| Button | Result |
| --- | --- |
| **OK** | The IDE applies the edits and closes the dialog. |
| **Apply** | The IDE applies the edits and keeps the dialog open. If the user added a configuration in the dialog, it appears in the run configuration list. |
| **Cancel** | The IDE closes the dialog and discards unapplied changes. Changes saved with **Apply** stay in effect. |

The design specifies **Apply** and **Cancel** behavior in UX-3913 under Handoff, Saved configurations. “Apply saves without closing. Cancel discards unapplied changes.”

These tests exercise the shared editor from a `.sh` gutter action.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (
  `Cancel in the editor dialog adds no configuration`;
  `Apply adds the new file configuration and keeps the editor dialog open`;
  `Cancel after Apply keeps the new file configuration that Apply added`
)

The user can remove a configuration and give its name to a new or existing configuration in the same dialog. **Apply** saves the name as entered.

[@test] ../../../platform/lang-impl/testSources/com/intellij/execution/impl/FrameRunConfigurableTest.kt (
  `Apply keeps the name of a removed configuration when another takes it`;
  `Apply keeps the name of a removed configuration when a new configuration takes it`
)

The user can swap the names of two configurations in the same dialog. **Apply** saves both names.

[@test] ../../../platform/lang-impl/testSources/com/intellij/execution/impl/FrameRunConfigurableTest.kt (`Apply saves both configurations when they swap names`)

If two configurations of the same type still have the same name, **Apply** shows an error and keeps both configurations.

[@test] ../../../platform/lang-impl/testSources/com/intellij/execution/impl/FrameRunConfigurableTest.kt (`Apply rejects a duplicate name and keeps both configurations`)

## Modify Run Configuration

The default **Modify Run Configuration** dialog has no **Run** button. Step 9 of the design shows a separate **Run** button. [UX-3913](https://ide-design.labs.jb.gg/platform/UX-3913/overview)

The IDE keeps the dialog without **Run**. The **Modify Run Configuration** dialog of other run configurations, such as Java, also has no **Run** button. All these dialogs must look and work the same, so a Shell Script configuration does not get its own **Run** button.

The user can rename the configuration in the dialog to the name of another configuration of the same type.
**OK** then keeps both configurations. The edited configuration gets a unique name with a number, such as `README.md: bash (1)`.
The dialog has no name check, so the IDE does not reject the name. Without the unique name, the edited configuration would replace the other configuration.

[@test] ../core/tests/com/intellij/sh/run/ShModifyRunConfigurationDuplicateNameTest.kt (`OK in Modify after a rename to the name of another configuration keeps both configurations`)

## Known Bugs

These bugs come from the shared run code in `ShRunConfigurationProfileState`. So they apply to each source of a configuration.

### The Setting of the Parent Environment Is Ignored

A configuration stores whether the process gets the parent environment. Only the terminal run of a Windows batch file reads this setting.
The table shows the result when the setting is off.

| Run | Result | Tests |
| --- | --- | --- |
| A script file in the Run tool window or as a before-run task. This covers a `.sh` file, a file with a shebang, and a batch file. | The process gets the parent environment and the variables of the configuration. | Untested |
| A script text in the Run tool window or as a before-run task | The process gets the parent environment. See [A Script Text Run Without the Terminal Gets No Variables](#a-script-text-run-without-the-terminal-gets-no-variables). | Untested |
| A `.sh` file, a file with a shebang, or a script text in the Terminal | The command runs in a shell tab with the environment of the Terminal. The IDE shows no error. | Untested |
| A Windows batch file in the Terminal | The run stops with an error, and no process starts. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a batch file configuration without the parent environment does not run`) |

The process must not get the parent environment. If the run cannot remove it, the IDE must show an error, as for a batch file in the Terminal.

Verified by inspecting `ShRunConfigurationProfileState`. Only the batch file run in the Terminal has a test.

### A Script Text Run Without the Terminal Gets No Variables

A configuration can run a script text instead of a script file. A configuration of a Markdown block does this, and the user can select it in the editor.

In the Run tool window or as a before-run task, the script text does not get the environment variables of the configuration. `createCommandLineForScript` does not add them.
In the Terminal, the script text gets them, because the IDE adds `export NAME=value;` before the text.

The script text must get the variables of the configuration in each run.

Verified by inspecting `ShRunConfigurationProfileState`. Untested.

## Known Differences Between Run Paths

### IDE Macros in the Run Tool Window

In the Run tool window and in a before-run task, the IDE expands a `${NAME}` macro before it starts the process.
`ParametersList` of the platform does this for each parameter that the run code adds as text.
The value comes from a path variable of the IDE or from the environment of the IDE process. The environment variables of the configuration are not a source.
A macro with an unknown name stays text.

In the Terminal, the IDE expands no macro. The shell gets the text, and it reads `${NAME}` with its own rules.

| Field | Run tool window or before-run task | Terminal |
| --- | --- | --- |
| The script options, the script path, and the interpreter options of a script file | The IDE expands the macro. The value becomes a part of one argument. | The shell gets the text. |
| The script text | The IDE expands the macro before the shell reads the text. | The shell gets the text. |
| The interpreter path, the working directory, and the environment variables | The IDE expands no macro. | The IDE expands no macro. |
| A Windows batch file that runs with cmd | The IDE expands the macro, as for another interpreter. See [IDE Macros](windows-batch-file-run-configuration.spec.md#ide-macros). | The IDE expands no macro, and cmd gets the text. |

So the same configuration can give different arguments in the two run paths.
This specification records the difference. It does not decide which result is correct.

Verified by inspecting `ShRunConfigurationProfileState` and `ParametersList`.
Two tests cover a script file in the Run tool window, one with cmd and one with another interpreter:
[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`without the terminal, cmd gets the value of a macro and expands a variable in a script option`; `without the terminal, another interpreter still gets the value of a macro and two percent signs`)

A `.sh` file, a script text, and a shell tab of the Terminal are untested.
