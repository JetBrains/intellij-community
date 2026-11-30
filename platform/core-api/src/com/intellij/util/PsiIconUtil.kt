// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util

import com.intellij.ide.IconProvider
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.TechnologyAwareExtensionPointName
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.util.Iconable.IconFlags
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiInvalidElementAccessException
import com.intellij.util.concurrency.annotations.RequiresReadLock
import javax.swing.Icon

object PsiIconUtil {

  @JvmStatic
  @RequiresReadLock(generateAssertion = false)
  fun getIconFromProviders(element: PsiElement, @IconFlags flags: Int): Icon? {
    for (provider in providers(element)) {
      val icon = kotlin.runCatching {
        provider.getIcon(element, flags)
      }.getOrHandleException {
        if (it !is IndexNotReadyException) {
          LOG.warn("IconProvider $provider threw an exception", it)
        }
      }
      if (icon != null) {
        return icon
      }
    }
    return null
  }

  @JvmStatic
  @Suppress("IdentifierGrammar")
  @Deprecated("Use `getIconFromProviders` instead", ReplaceWith("getIconFromProviders(element, flags)"))
  fun getProvidersIcon(element: PsiElement, @IconFlags flags: Int): Icon? {
    return getIconFromProviders(element, flags)
  }
}

private val LOG = logger<PsiIconUtil>()

private val TECH_AWARE_PROVIDERS = TechnologyAwareExtensionPointName(IconProvider.EXTENSION_POINT_NAME)

/** The providers that apply to the project of [element]. An invalid element has no project, so it gets all providers. */
private fun providers(element: PsiElement): List<IconProvider> {
  try {
    if (element.isValid) {
      return TECH_AWARE_PROVIDERS.extensionList(element.project)
    }
  }
  catch (_: PsiInvalidElementAccessException) {
  }
  return IconProvider.EXTENSION_POINT_NAME.extensionList
}
