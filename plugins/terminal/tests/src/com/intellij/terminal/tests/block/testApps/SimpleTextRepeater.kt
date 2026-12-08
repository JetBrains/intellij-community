// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block.testApps

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil
import org.jetbrains.plugins.terminal.util.ShellIntegration
import org.jetbrains.plugins.terminal.util.ShellType
import java.nio.charset.StandardCharsets
import java.util.Base64

internal object SimpleTextRepeater {

  @JvmStatic
  fun main(arg: Array<String>) {
    check(arg.size % 4 == 0) { "Even argument list size is expected, got " + arg.size }
    val items: List<Item> = (0 until arg.size / 4).map {
      Item.fromCommandline(arg.slice(it * 4 until (it + 1) * 4))
    }
    for (item in items) {
      for (i in 1..item.count) {
        print(item.getTextToPrint(i))
      }
    }
  }

  class Item(
    internal val prefix: String,
    internal val withIncrementingId: Boolean,
    internal val withNewLine: Boolean,
    val count: Int,
  ) {
    internal fun getTextToPrint(id: Int): String {
      return prefix + (if (withIncrementingId) id.toString() else "") + (if (withNewLine) LINE_SEPARATOR else "")
    }

    fun toCommandline(): List<String> {
      return listOf(prefix, withIncrementingId.toString(), withNewLine.toString(), count.toString())
    }

    companion object {
      fun fromCommandline(arg: List<String>): Item {
        return Item(arg[0], arg[1].toBooleanStrict(), arg[2].toBooleanStrict(), arg[3].toInt())
      }
    }
  }

  object Helper {
    fun newLine(shellIntegration: ShellIntegration): Item {
      return when (shellIntegration.shellType) {
        // An empty parameter cannot be escaped uniformly across different PowerShell versions
        ShellType.POWERSHELL -> Item("-", false, true, 1)
        else -> Item("", false, true, 1)
      }
    }

    fun generateCommand(items: List<Item>, eelDescriptor: EelDescriptor = LocalEelDescriptor): List<String> {
      val args: List<String> = items.flatMap { it.toCommandline() }
      if (eelDescriptor == LocalEelDescriptor) {
        return TerminalSessionTestUtil.getJavaCommand(SimpleTextRepeater::class.java, args)
      }
      return when (eelDescriptor.osFamily) {
        EelOsFamily.Posix -> {
          val script =
            "BEGIN { nl = sprintf(\"%c\", 10); for (k = 1; k < ARGC; k += 4) { " +
            "p = ARGV[k]; inc = ARGV[k + 1]; wnl = ARGV[k + 2]; n = ARGV[k + 3] + 0; " +
            "for (i = 1; i <= n; i++) { printf \"%s\", p; if (inc == \"true\") printf \"%d\", i; if (wnl == \"true\") printf \"%s\", nl } " +
            "} exit }"
          listOf("awk", script) + args
        }
        EelOsFamily.Windows -> {
          val script = items.joinToString("; ") { item ->
            val escapedPrefix = item.prefix.replace("'", "''")
            val idPart = if (item.withIncrementingId) "+[string]\$i" else ""
            val nlPart = if (item.withNewLine) "+[char]10" else ""
            "for (\$i = 1; \$i -le ${item.count}; \$i++) { [Console]::Write('$escapedPrefix'$idPart$nlPart) }"
          }
          val encoded = Base64.getEncoder().encodeToString(script.toByteArray(StandardCharsets.UTF_16LE))
          listOf("powershell.exe", "-NoProfile", "-EncodedCommand", encoded)
        }
      }
    }

    fun getExpectedOutput(items: List<Item>): String {
      return items.flatMap { item ->
        (1..item.count).map { item.getTextToPrint(it) }
      }.joinToString("")
    }
  }
}

/**
 * Same line separator as used in block command output and in [com.intellij.openapi.editor.Document].
 * @see org.jetbrains.plugins.terminal.exp.ShellCommandOutputScraper
 */
internal const val LINE_SEPARATOR: String = "\n"
