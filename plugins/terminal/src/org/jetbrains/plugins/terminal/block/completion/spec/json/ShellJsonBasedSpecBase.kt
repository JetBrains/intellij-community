// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.block.completion.spec.json

import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellSpecBase
import org.jetbrains.terminal.completion.BaseSuggestion

/**
 * The common part of [ShellJsonBasedCommandSpec] and [ShellJsonBasedOptionSpec]: the suggestion properties come from [data].
 */
internal abstract class ShellJsonBasedSpecBase : ShellSpecBase() {
  protected abstract val data: BaseSuggestion

  override val displayName: String?
    get() = data.displayName

  override val description: String?
    get() = data.description

  override val insertValue: String?
    get() = data.insertValue

  override val priority: Int
    get() = data.priority
}
