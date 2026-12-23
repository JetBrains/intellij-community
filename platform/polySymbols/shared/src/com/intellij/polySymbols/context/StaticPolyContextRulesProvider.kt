// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * Gives the same rules to each folder of each project, and to a file without a folder. The provider builds the rules one time.
 *
 * ```kotlin
 * internal class MyContextRulesProvider : StaticPolyContextRulesProvider({
 *   contextKind("my-kind") {
 *     contextName("my-name") {
 *       enabledWhen { fileExtensions(listOf("my")) }
 *     }
 *   }
 * })
 * ```
 */
abstract class StaticPolyContextRulesProvider(builder: PolyContextRules.Builder.() -> Unit) : PolyContextRulesProvider {

  private val rules: List<PolyContextRules> by lazy(LazyThreadSafetyMode.PUBLICATION) { listOf(contextRules(builder)) }

  final override fun getContextRules(project: Project, directory: VirtualFile?): List<PolyContextRules> = rules

}
