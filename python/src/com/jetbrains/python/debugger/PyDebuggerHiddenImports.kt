// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.debugger

import com.intellij.xdebugger.XExpression
import org.jetbrains.annotations.ApiStatus

/**
 * The hidden imports of a debugger expression: the imports that the Import quick fix adds to the expression and that
 * its text does not hold. The editors provider writes them, and the evaluators run them before the expression.
 *
 * They go into [XExpression.customInfo], one statement per line. Only this object reads or writes that format.
 * The platform saves the custom info with watches, breakpoint conditions and the evaluation history,
 * so a new format must still read this one.
 */
@ApiStatus.Internal
object PyDebuggerHiddenImports {
  /** The custom info that keeps [imports], the text of each import statement, or null when there are none. */
  @JvmStatic
  fun toCustomInfo(imports: List<String>): String? = imports.joinToString("\n").ifEmpty { null }

  /** The hidden imports of [expression], one statement per line, or null when it has none. */
  @JvmStatic
  fun of(expression: XExpression): String? = expression.customInfo?.ifBlank { null }
}
