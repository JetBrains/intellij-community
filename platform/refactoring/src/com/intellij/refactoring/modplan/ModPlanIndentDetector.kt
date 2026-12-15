// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.openapi.components.serviceOrNull
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CommonCodeStyleSettings.IndentOptions
import org.jetbrains.annotations.ApiStatus

/**
 * Detects the indent of a file now, as the editor detects it when it opens the file, for a file that no editor detected: in the language
 * server, in MCP, in a test. [ModPlan] writes the copy of such a file with that indent, so a new member gets the indent of its neighbours.
 *
 * For example, with the 4-space indent of the code style, Introduce Constant of `"Hello, world"` in the 2-space file
 * ```
 * public class Usage {
 *   public static String greeting() {
 *     return "Hello, world";
 *   }
 * }
 * ```
 * gives the constant 2 spaces, as its neighbours:
 * ```
 * public class Usage {
 *
 *   public static final String HELLO_WORLD = "Hello, world";
 *
 *   public static String greeting() {
 *     return HELLO_WORLD;
 *   }
 * }
 * ```
 */
@ApiStatus.Internal
interface ModPlanIndentDetector {
  /**
   * @return the indent options of the code style of [file] adjusted to the indent of its text; null if the code style does not detect
   * indents (`AUTODETECT_INDENTS`) or the text tells nothing
   */
  fun detectIndentOptions(file: PsiFile): IndentOptions?

  companion object {
    /** @return the service; null if the platform has no detector */
    fun getInstance(): ModPlanIndentDetector? = serviceOrNull()
  }
}
