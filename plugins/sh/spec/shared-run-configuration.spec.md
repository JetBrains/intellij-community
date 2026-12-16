---
name: Shared Shell Script Run Configuration Rules
description: Rules that Shell Script files, files with a shebang, Markdown blocks, and Air chat blocks share.
style: plain-1
targets:
  - ../core/tests/com/intellij/sh/run/ShModifyRunConfigurationDuplicateNameTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationStarterImpl.kt
  - ../../../platform/execution-impl/src/com/intellij/execution/impl/EditConfigurationsDialog.java
  - ../../../platform/execution-impl/src/com/intellij/execution/impl/RunConfigurable.kt
  - ../../../platform/execution-impl/src/com/intellij/execution/impl/SingleConfigurationConfigurable.java
  - ../../../platform/lang-impl/testSources/com/intellij/execution/impl/FrameRunConfigurableTest.kt
---

# Shared Shell Script Run Configuration Rules

Status: Active
Date: 2026-12-16

## Scope

These rules apply to Shell Script configurations from these sources:

- [Shell Script files](shell-file-run-configuration-association.spec.md)
- [Files of other languages with a shebang](shebang-file-run-configuration-association.spec.md)
- [Markdown code blocks](run-configuration-association.spec.md#markdown-configuration-lifecycle)
- [Air chat code blocks](run-configuration-association.spec.md#air-chat-code-blocks)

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
