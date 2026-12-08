// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.mcpserver

import com.intellij.mcpserver.annotations.McpToolApiVersion
import org.jetbrains.annotations.ApiStatus

/**
 * A toolset class implements this to give its [McpToolApiVersion.V2] tools a text form for an `execute_tool` client.
 * A direct tool call does not use it, and `--format json` turns it off.
 */
@ApiStatus.Experimental
interface McpRouterResultRenderer {
  /**
   * Returns the text for the JSON result of [tool], or `null` to keep the JSON.
   */
  fun renderRouterResult(tool: McpToolDescriptor, jsonResult: String): String?
}
