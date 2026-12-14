// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.debugger.engine.DebugProcess
import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.execution.process.ProcessOutputTypes
import org.jetbrains.kotlin.idea.debugger.KotlinPositionManager
import org.jetbrains.kotlin.idea.debugger.core.KotlinPositionManagerFactory
import org.jetbrains.kotlin.idea.debugger.core.KotlinSourcePositionHighlighter
import org.junit.jupiter.api.Assertions.assertNotNull

/** The base of the generated breakpoint highlighting tests. After the location of each stop, it prints the highlighted range. */
abstract class AbstractIrBreakpointHighlightingTest(
  options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions(),
) : AbstractIrKotlinSteppingTest(options.withExtraPrintContext(::printHighlightingRange))

private fun printHighlightingRange(fixture: KotlinDebuggerTestFixture, context: SuspendContextImpl) {
  val positionManager = createPositionManager(context.debugProcess)
  val position = positionManager.getSourcePosition(context.location)
  val highlightRange = KotlinSourcePositionHighlighter().getHighlightRange(position)
  if (highlightRange == null) {
    fixture.println("Highlight whole line", ProcessOutputTypes.SYSTEM)
  }
  else {
    val lambdaText = position!!.file.text.substring(highlightRange.startOffset, highlightRange.endOffset)
    fixture.println("Highlight lambda range: '$lambdaText'", ProcessOutputTypes.SYSTEM)
  }
}

private fun createPositionManager(process: DebugProcess): KotlinPositionManager {
  val positionManager = KotlinPositionManagerFactory().createPositionManager(process) as KotlinPositionManager
  assertNotNull(positionManager)
  return positionManager
}
