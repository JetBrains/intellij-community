---
name: Shared Shell Script Run Configuration Rules
description: Rules for names in the Edit Configurations dialog.
style: plain-1
targets:
  - ../core/tests/com/intellij/sh/run/ShModifyRunConfigurationDuplicateNameTest.kt
  - ../../../platform/execution-impl/src/com/intellij/execution/impl/RunConfigurable.kt
  - ../../../platform/execution-impl/src/com/intellij/execution/impl/SingleConfigurationConfigurable.java
  - ../../../platform/lang-impl/testSources/com/intellij/execution/impl/FrameRunConfigurableTest.kt
---

# Shared Shell Script Run Configuration Rules

Status: Active
Date: 2026-12-15

## Scope

These rules apply to Shell Script configurations in **Edit Configurations**.

## Edit Configurations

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

The user can rename the configuration in the dialog to the name of another configuration of the same type.
**OK** then keeps both configurations. The edited configuration gets a unique name with a number, such as `README.md: bash (1)`.
The dialog has no name check, so the IDE does not reject the name. Without the unique name, the edited configuration would replace the other configuration.

[@test] ../core/tests/com/intellij/sh/run/ShModifyRunConfigurationDuplicateNameTest.kt (`OK in Modify after a rename to the name of another configuration keeps both configurations`)
