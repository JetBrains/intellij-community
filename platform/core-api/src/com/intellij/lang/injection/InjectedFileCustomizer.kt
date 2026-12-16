// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.injection

import com.intellij.psi.PsiFile
import org.jetbrains.annotations.ApiStatus

/**
 * Configures injected files for the language registered in `com.intellij.injectedFileCustomizer`.
 * Implementations must be thread-safe.
 */
@ApiStatus.Internal
@ApiStatus.OverrideOnly
interface InjectedFileCustomizer {
  /**
   * Sets user data after the platform creates or reuses [file].
   * This method can run more than once for the same file. It must not change the file text.
   */
  fun customize(file: PsiFile)
}
