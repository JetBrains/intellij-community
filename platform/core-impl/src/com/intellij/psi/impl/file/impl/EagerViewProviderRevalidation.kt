// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.util.Disposer
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly

/**
 * The switch of the pure validity model of PSI files (IJPL-250756).
 *
 * When the switch is off, a possible invalidation marks the PSI files, and [com.intellij.psi.PsiElement.isValid] and the
 * lookups of [FileManagerImpl] evaluate the validity lazily.
 *
 * When the switch is on, the validity of a PSI file is one flag that only the final invalidation sets.
 * `isValid` takes no lock and does no IO. A possible invalidation sets no mark. It gives an explicit list of the
 * cached view providers to [ViewProviderRevalidator], and the revalidator evaluates them in the background.
 * The lookups return the cached view provider and evaluate nothing.
 *
 * The system property `psi.revalidate.view.providers.eagerly` sets the switch at the start of the application.
 * Do not change the switch while a possible invalidation waits for its evaluation.
 *
 * See [FileManagerEx.possiblyInvalidatePhysicalPsi].
 */
@ApiStatus.Internal
object EagerViewProviderRevalidation {
  val LOG: Logger = thisLogger()

  private const val PROPERTY_NAME: String = "psi.revalidate.view.providers.eagerly"

  @Volatile
  private var enabled: Boolean = if (System.getProperty(PROPERTY_NAME) != null) {
    java.lang.Boolean.getBoolean(PROPERTY_NAME)
  } else {
    true
  }

  @JvmStatic
  fun isEnabled(): Boolean = enabled

  @JvmStatic
  fun assertEnabled() {
    if (!isEnabled()) {
      LOG.error("This function is allowed only with `$PROPERTY_NAME=true`")
    }
  }

  @JvmStatic
  fun assertDisabled() {
    if (isEnabled()) {
      LOG.error("This function is not allowed under `$PROPERTY_NAME=true`")
    }
  }

  /**
   * Sets the switch to [value] until [disposable] is disposed.
   */
  @TestOnly
  @JvmStatic
  fun setEnabledInTests(value: Boolean, disposable: Disposable) {
    val previous = enabled
    enabled = value
    Disposer.register(disposable) {
      enabled = previous
    }
  }
}
