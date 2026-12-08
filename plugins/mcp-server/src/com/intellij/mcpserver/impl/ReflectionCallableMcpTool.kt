// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.mcpserver.impl

import com.intellij.mcpserver.McpTool
import com.intellij.mcpserver.McpToolCallResult
import com.intellij.mcpserver.McpToolCallResultContent
import com.intellij.mcpserver.McpToolDescriptor
import com.intellij.mcpserver.annotations.McpToolApiVersion
import com.intellij.mcpserver.impl.util.CallableBridge
import com.intellij.mcpserver.impl.util.McpCliSpec
import com.intellij.mcpserver.impl.util.resolveToolApiVersion
import kotlinx.serialization.json.JsonObject

class ReflectionCallableMcpTool(
  override val descriptor: McpToolDescriptor,
  private val callableBridge: CallableBridge,
  override val isUserConfigurable: Boolean,
  override val isEnabledByDefault: Boolean,
) : McpTool {
  constructor(descriptor: McpToolDescriptor, callableBridge: CallableBridge) : this(descriptor, callableBridge, true)

  constructor(descriptor: McpToolDescriptor, callableBridge: CallableBridge, isUserConfigurable: Boolean)
    : this(descriptor, callableBridge, isUserConfigurable, true)

  override val apiVersion: McpToolApiVersion by lazy { resolveToolApiVersion(callableBridge.callable, callableBridge.thisRef) }

  internal val cliSpec: McpCliSpec by lazy { McpCliSpec.of(callableBridge.callable) }

  /** The toolset instance that declares the tool function, or `null` for a function without one. */
  internal val toolset: Any? get() = callableBridge.thisRef

  override suspend fun call(args: JsonObject): McpToolCallResult {
    val result = callableBridge.call(args)
    return when (result.result) {
      null -> McpToolCallResult.text("[null]")
      is Unit -> McpToolCallResult.text("[success]")
      is Char -> McpToolCallResult.text("'${result.result}'") // special case for Char to show quotes
      is String -> McpToolCallResult.text(result.result) // special case for String to avoid extra quotes added by Any?.toString()
      is Boolean, is Byte, is Short, is Int, is Long, is Float, is Double -> McpToolCallResult.text(result.result.toString())
      is McpToolCallResult -> result.result
      is McpToolCallResultContent -> McpToolCallResult(arrayOf(result.result), isError = false)
      else -> McpToolCallResult.text(result.encodeToString(), structuredContent = result.encodeToJson())
    }
  }
}
