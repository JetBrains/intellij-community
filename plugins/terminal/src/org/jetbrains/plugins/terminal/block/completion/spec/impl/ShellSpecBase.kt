// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.block.completion.spec.impl

import com.intellij.terminal.completion.spec.ShellCompletionSuggestion
import org.jetbrains.annotations.Nls
import java.util.function.Supplier
import javax.swing.Icon

/**
 * The common part of the command specs and the option specs.
 * The spec is visible, and the spec is escaped when it has no [insertValue].
 */
internal abstract class ShellSpecBase : ShellCompletionSuggestion {
  // the icon of command or option will be specified in the completion logic
  override val icon: Icon? = null

  override val prefixReplacementIndex: Int = 0

  override val isHidden: Boolean = false

  override val shouldEscape: Boolean
    get() = insertValue == null
}

/**
 * The common part of [ShellCommandSpecImpl] and [ShellOptionSpecImpl].
 * [descriptionSupplier] gives the description on each access.
 * The constructor checks that [priority] is in the range 0..100.
 */
internal abstract class ShellSuppliedDescriptionSpecBase(
  private val descriptionSupplier: Supplier<@Nls String>?,
  priority: Int,
) : ShellSpecBase() {
  override val description: String?
    get() = descriptionSupplier?.get()

  init {
    if (priority !in 0..100) {
      error("Priority must be between 0 and 100")
    }
  }
}
