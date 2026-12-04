// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.codeVision

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.TechnologyAware
import com.intellij.openapi.extensions.TechnologyAwareExtensionPointName
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.project.Project
import org.jetbrains.annotations.ApiStatus

/**
 * Factory allows creating programmatically [CodeVisionProvider] for the given project.
 */
@TechnologyAware
interface CodeVisionProviderFactory {
  companion object {
    @ApiStatus.Internal
    val EP_NAME: ExtensionPointName<CodeVisionProviderFactory> = ExtensionPointName("com.intellij.codeInsight.codeVisionProviderFactory")

    private val TECHNOLOGY_AWARE_EP = TechnologyAwareExtensionPointName(EP_NAME)

    fun createAllProviders(project: Project): List<CodeVisionProvider<*>> {
      val providers = ArrayList<List<CodeVisionProvider<*>>>()
      EP_NAME.forEachExtensionSafe { providers.add(it.createProviders(project).toList()) }
      return withoutDuplicateIds(providers)
    }

    /**
     * The providers of [createAllProviders] that apply to [project], see [TechnologyFilter].
     * The module of a factory decides if the factory applies, and the factory decides for each of its providers.
     */
    @ApiStatus.Experimental
    fun createApplicableProviders(project: Project): List<CodeVisionProvider<*>> {
      val providers = ArrayList<List<CodeVisionProvider<*>>>()
      TECHNOLOGY_AWARE_EP.forEachExtensionSafe(project) { providers.add(it.createApplicableProviders(project).toList()) }
      return withoutDuplicateIds(providers)
    }

    private fun withoutDuplicateIds(providersOfFactories: List<List<CodeVisionProvider<*>>>): List<CodeVisionProvider<*>> {
      val knownIds = mutableSetOf<String>()
      val extensions = mutableListOf<CodeVisionProvider<*>>()
      for (provider in providersOfFactories.asSequence().flatten()) {
        if (knownIds.add(provider.id)) {
          extensions.add(provider)
        }
        else {
          val oldProvider = extensions.find { it.id == provider.id }
          logger<CodeVisionProviderFactory>().warn("Duplicate provider id: ${provider.id}, provider1: $oldProvider, provider2: $provider")
        }
      }
      return extensions
    }
  }

  fun createProviders(project: Project): Sequence<CodeVisionProvider<*>>

  /**
   * The providers of [createProviders] that apply to [project], see [TechnologyFilter].
   * A factory that collects the providers of other modules overrides it. By default, every provider applies.
   */
  @ApiStatus.Experimental
  fun createApplicableProviders(project: Project): Sequence<CodeVisionProvider<*>> = createProviders(project)
}