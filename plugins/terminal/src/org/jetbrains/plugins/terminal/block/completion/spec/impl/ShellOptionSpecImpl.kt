// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.block.completion.spec.impl

import com.intellij.terminal.completion.spec.ShellArgumentSpec
import com.intellij.terminal.completion.spec.ShellOptionSpec
import org.jetbrains.annotations.Nls
import java.util.function.Supplier

internal class ShellOptionSpecImpl(
  override val name: String,
  override val displayName: String?,
  descriptionSupplier: Supplier<@Nls String>?,
  override val insertValue: String?,
  override val priority: Int,
  override val isRequired: Boolean,
  override val isPersistent: Boolean,
  override val separator: String?,
  override val repeatTimes: Int,
  override val exclusiveOn: List<String>,
  override val dependsOn: List<String>,
  override val arguments: List<ShellArgumentSpec>
) : ShellSuppliedDescriptionSpecBase(descriptionSupplier, priority), ShellOptionSpec {
  override fun toString(): String {
    return "ShellOptionSpecImpl(name=$name, displayName=$displayName, isRequired=$isRequired, isPersistent=$isPersistent, separator=$separator, repeatTimes=$repeatTimes, exclusiveOn=$exclusiveOn, dependsOn=$dependsOn, insertValue=$insertValue, priority=$priority)"
  }
}
