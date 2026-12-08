// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block.testApps

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil
import com.jediterm.core.util.TermSize
import java.nio.charset.StandardCharsets
import java.util.Base64

internal object MoveCursorToLineEndAndPrint {

  @JvmStatic
  fun main(arg: Array<String>) {
    check(arg.isNotEmpty()) { "One or more arguments are expected, got " + arg.size }
    for (textToPrint in arg) {
      check(textToPrint.isNotEmpty())
      // [java.io.Console] doesn't provide terminal width =>
      // To place the cursor at the line end, move the cursor far away to the right - it should stop as it reaches the edge.
      val infiniteWidth = 10000
      print("\u001b[${infiniteWidth}C")
      print(textToPrint)
    }
    println() // new line to get rid of trailing '%' in zsh
  }

  object Helper {
    fun generateCommand(textsToPrint: List<String>, eelDescriptor: EelDescriptor = LocalEelDescriptor): List<String> {
      if (eelDescriptor == LocalEelDescriptor) {
        return TerminalSessionTestUtil.getJavaCommand(MoveCursorToLineEndAndPrint::class.java, textsToPrint)
      }
      return when (eelDescriptor.osFamily) {
        EelOsFamily.Posix -> {
          val script =
            "BEGIN { esc = sprintf(\"%c\", 27); nl = sprintf(\"%c\", 10); " +
            "for (k = 1; k < ARGC; k++) printf \"%s[10000C%s\", esc, ARGV[k]; printf \"%s\", nl; exit }"
          listOf("awk", script) + textsToPrint
        }
        EelOsFamily.Windows -> {
          val script = textsToPrint.joinToString("; ") { text ->
            val escaped = text.replace("'", "''")
            "[Console]::Write([char]27 + '[10000C' + '$escaped')"
          } + "; [Console]::Write([char]10)"
          val encoded = Base64.getEncoder().encodeToString(script.toByteArray(StandardCharsets.UTF_16LE))
          listOf("powershell.exe", "-NoProfile", "-EncodedCommand", encoded)
        }
      }
    }

    fun getExpectedOutput(termSize: TermSize, textsToPrint: List<String>): String {
      return " ".repeat(termSize.columns - 1) + textsToPrint.dropLast(1).joinToString("") {
        val emptyColumns = termSize.columns - (it.length - 1) % termSize.columns
        check(emptyColumns > 0)
        if (emptyColumns == termSize.columns) {
          it.dropLast(1) // string ends at the right edge
        }
        else {
          it + " ".repeat(emptyColumns - 1)
        }
      } + textsToPrint.last() + LINE_SEPARATOR
    }
  }
}
