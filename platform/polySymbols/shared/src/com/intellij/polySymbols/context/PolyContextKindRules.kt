// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.polySymbols.PolyContextName
import com.intellij.polySymbols.context.impl.PolyContextKindRulesBuilderImpl
import com.intellij.polySymbols.context.impl.PolyContextKindRulesImpl
import com.intellij.psi.PsiFile
import org.jetbrains.annotations.ApiStatus

interface PolyContextKindRules {

  val enable: Map<PolyContextName, List<EnablementRules>>
  val disable: Map<PolyContextName, List<DisablementRules>>

  @ApiStatus.NonExtendable
  interface DisablementRules {
    val fileExtensions: List<String>
    val fileNamePatterns: List<Regex>
  }

  @ApiStatus.NonExtendable
  interface EnablementRules {
    val pkgManagerDependencies: Map<String, List<String>>
    val projectToolExecutables: List<String>
    val fileExtensions: List<String>
    val ideLibraries: List<String>
    val fileNamePatterns: List<Regex>
    val psiFileConditions: List<PsiFileLocation.() -> Boolean>
    val virtualFileConditions: List<VirtualFileLocation.() -> Boolean>
  }

  /**
   * The receiver of a [EnablementRulesBuilder.psiFile] condition.
   */
  @PolyContextRulesDsl
  @ApiStatus.NonExtendable
  interface PsiFileLocation {
    val file: PsiFile
  }

  /**
   * The receiver of a [EnablementRulesBuilder.virtualFile] condition.
   */
  @PolyContextRulesDsl
  @ApiStatus.NonExtendable
  interface VirtualFileLocation {
    val project: Project

    /**
     * The file can be outside the local file system, for example in memory or in a JAR file.
     */
    val file: VirtualFile
  }

  @PolyContextRulesDsl
  @ApiStatus.NonExtendable
  interface Builder {
    /**
     * Adds the conditions of [name]. A name without a condition never applies to a file, but a `.jb-context` file can select it.
     */
    fun contextName(name: PolyContextName, builder: ContextKindBuilder.() -> Unit)
  }

  @PolyContextRulesDsl
  @ApiStatus.NonExtendable
  interface ContextKindBuilder {
    fun enabledWhen(builder: EnablementRulesBuilder.() -> Unit)
    fun disableWhen(builder: DisablementRulesBuilder.() -> Unit)
  }

  @PolyContextRulesDsl
  @ApiStatus.NonExtendable
  interface DisablementRulesBuilder {
    fun fileExtensions(fileExtensions: List<String>): DisablementRulesBuilder
    fun fileNamePatterns(filenamePatterns: List<Regex>): DisablementRulesBuilder
    fun build(): DisablementRules
  }

  /**
   * The name applies if one of the conditions is true.
   */
  @PolyContextRulesDsl
  @ApiStatus.NonExtendable
  interface EnablementRulesBuilder {
    fun fileExtensions(fileExtensions: List<String>): EnablementRulesBuilder
    fun fileNamePatterns(filenamePatterns: List<Regex>): EnablementRulesBuilder
    fun ideLibraries(ideLibraries: List<String>): EnablementRulesBuilder
    fun projectToolExecutables(projectToolExecutables: List<String>): EnablementRulesBuilder
    fun pkgManagerDependencies(packageManager: String, dependencies: List<String>): EnablementRulesBuilder
    fun pkgManagerDependencies(dependencies: Map<String, List<String>>): EnablementRulesBuilder
    fun pkgManagerDependencies(packageManager: PolyContextPackageManagerId<*>, dependencies: List<String>): EnablementRulesBuilder =
      pkgManagerDependencies(packageManager.id, dependencies)

    /**
     * Enables the name in a parsed file that matches [condition], for example a file with a particular import.
     * Only a query with a PSI location evaluates the condition.
     *
     * The condition wins over a `.jb-context` file and over the other conditions.
     * Each query evaluates the condition, so cache a result that needs a scan of the file.
     */
    fun psiFile(condition: PsiFileLocation.() -> Boolean): EnablementRulesBuilder

    /**
     * Enables the name in a file that matches [condition]. A query can evaluate the condition before the file has a PSI,
     * so do not search for a PSI file.
     *
     * The condition wins over a `.jb-context` file and over the other conditions, except [psiFile].
     * Use [fileExtensions] or [fileNamePatterns] if a `.jb-context` file must win.
     * Each query evaluates the condition, so cache a result that needs much work.
     */
    fun virtualFile(condition: VirtualFileLocation.() -> Boolean): EnablementRulesBuilder

    fun build(): EnablementRules
  }

  companion object {

    @JvmStatic
    fun create(
      enable: Map<PolyContextName, List<EnablementRules>>,
      disable: Map<PolyContextName, List<DisablementRules>>,
    ): PolyContextKindRules =
      PolyContextKindRulesImpl(enable, disable)


    @JvmStatic
    fun create(builder: Builder.() -> Unit): PolyContextKindRules =
      PolyContextKindRulesBuilderImpl().apply(builder).build()

    @JvmStatic
    fun createEnablementRules(builder: EnablementRulesBuilder.() -> Unit): EnablementRules =
      PolyContextKindRulesBuilderImpl.EnablementRulesBuilderImpl().apply(builder).build()

    @JvmStatic
    fun createDisablementRules(builder: DisablementRulesBuilder.() -> Unit): DisablementRules =
      PolyContextKindRulesBuilderImpl.DisablementRulesBuilderImpl().apply(builder).build()

    @JvmStatic
    fun enablementRulesBuilder(): EnablementRulesBuilder =
      PolyContextKindRulesBuilderImpl.EnablementRulesBuilderImpl()

    @JvmStatic
    fun disablementRulesBuilder(): DisablementRulesBuilder =
      PolyContextKindRulesBuilderImpl.DisablementRulesBuilderImpl()
  }

}
