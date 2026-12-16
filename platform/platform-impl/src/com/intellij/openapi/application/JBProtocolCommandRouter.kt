// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application

import com.intellij.openapi.extensions.ExtensionPointName
import org.jetbrains.annotations.ApiStatus

/** Selects where a `jetbrains://` link runs when the user opens it in the IDE. */
@ApiStatus.Internal
interface JBProtocolCommandRouter {
  companion object {
    val EP_NAME: ExtensionPointName<JBProtocolCommandRouter> = ExtensionPointName("com.intellij.jbProtocolCommandRouter")
  }

  enum class Target { THIS_IDE, EXTERNAL }

  /**
   * Returns `null` to let the next router decide. The first non-null result selects the target.
   * Register routers for individual commands before routers for a whole tool.
   */
  fun getTarget(toolName: String, commandName: String): Target?
}

internal class ToolboxProtocolCommandRouter : JBProtocolCommandRouter {
  override fun getTarget(toolName: String, commandName: String): JBProtocolCommandRouter.Target? =
    JBProtocolCommandRouter.Target.EXTERNAL.takeIf { commandName == "download" }
}
