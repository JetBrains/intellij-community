// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application

import com.intellij.diagnostic.PluginException
import com.intellij.ide.CliResult
import com.intellij.ide.IdeBundle
import com.intellij.ide.ProtocolHandler
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.util.NlsContexts.DialogMessage
import io.netty.handler.codec.http.QueryStringDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.asDeferred
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future

class JBProtocolCommandResult(
  val dialogMessage: @DialogMessage String?,
  val focusIdeWindow: Boolean = true
)

abstract class JBProtocolCommand(private val command: String) {
  @ApiStatus.Internal
  companion object {
    const val SCHEME: String = "jetbrains"
    const val FRAGMENT_PARAM_NAME: String = "__fragment"

    private val EP_NAME = ExtensionPointName<JBProtocolCommand>("com.intellij.jbProtocolCommand")

    /**
     * Whether this IDE runs [query], a `jetbrains://` URI without its scheme.
     * Routers select the target by tool or command. A link that names no IDE needs a registered command.
     */
    @ApiStatus.Internal
    fun runsInThisIde(query: String): Boolean {
      val request = parse(query) ?: return false
      for (router in JBProtocolCommandRouter.EP_NAME.lazySequence()) {
        when (router.getTarget(request.toolName, request.commandName)) {
          JBProtocolCommandRouter.Target.THIS_IDE -> return true
          JBProtocolCommandRouter.Target.EXTERNAL -> return false
          null -> Unit
        }
      }
      return when (request.toolName) {
        "open", "tool" -> EP_NAME.lazySequence().any { it.command == request.commandName }
        else -> false
      }
    }

    @ApiStatus.Internal
    suspend fun execute(query: String): CliResult {
      val request = requireNotNull(parse(query)) { query }  // expected: at least a platform prefix and a command name
      val command = EP_NAME.lazySequence().find { it.command == request.commandName }
                    ?: return CliResult(0, IdeBundle.message("jb.protocol.unknown.command", request.commandName))
      return command.executeAndGetResult(request.target, request.parameters, request.fragment)?.let {
        CliResult(if (!it.focusIdeWindow) ProtocolHandler.PLEASE_DO_NOT_FOCUS else 0, it.dialogMessage)
      } ?: CliResult(0, null)
    }

    /** Returns `null` when [query] has no command name. */
    private fun parse(query: String): Request? {
      val decoder = QueryStringDecoder(query)
      val parts = decoder.path().split('/').dropLastWhile { it.isEmpty() }
      if (parts.size < 2) return null
      val parameters = LinkedHashMap<String, String>()
      for ((key, list) in decoder.parameters()) {
        parameters[key] = if (list.isEmpty()) "" else list[list.size - 1]
      }
      val fragmentStart = query.lastIndexOf('#')
      return Request(
        toolName = parts[0],
        commandName = parts[1],
        target = parts.getOrNull(2),
        parameters = parameters,
        fragment = if (fragmentStart > 0) query.substring(fragmentStart + 1) else null,
      )
    }
  }

  private class Request(val toolName: String, val commandName: String, val target: String?, val parameters: Map<String, String>, val fragment: String?)

  @Suppress("unused")
  @Deprecated("please implement `perform(String, Map, String)`} instead", ReplaceWith("perform(String, Map, String)"))
  open fun perform(target: String?, parameters: Map<String, String?>): Unit =
    throw PluginException.createByClass(UnsupportedOperationException(), javaClass)

  /**
   * The method should return a future with the command execution result - `null` when successful,
   * sentence-capitalized localized string in case of an error (see `"ide.protocol.*"` strings in `IdeBundle`).
   *
   * @see .parameter
   */
  open fun perform(target: String?, parameters: Map<String, String>, fragment: String?): Future<@DialogMessage String?> {
    PluginException.reportDeprecatedDefault(javaClass, "perform(String, Map)", "Implement perform(String, Map, String) instead.")
    @Suppress("DEPRECATION")
    perform(target, mapOf(FRAGMENT_PARAM_NAME to fragment))
    return CompletableFuture.completedFuture(null)
  }

  protected open suspend fun execute(target: String?, parameters: Map<String, String>, fragment: String?): @DialogMessage String? =
    when (val result = withContext(Dispatchers.EDT) { perform(target, parameters, fragment) }) {
      is CompletableFuture -> result.asDeferred().await()
      else -> withContext(Dispatchers.IO) { result.get() }
    }

  protected open suspend fun executeAndGetResult(target: String?, parameters: Map<String, String>, fragment: String?): JBProtocolCommandResult? =
    JBProtocolCommandResult(execute(target, parameters, fragment))

  protected fun parameter(parameters: Map<String, String>, name: String): String {
    val value = parameters[name]
    require(!value.isNullOrBlank()) { IdeBundle.message("jb.protocol.parameter.missing", name) }
    return value
  }
}
