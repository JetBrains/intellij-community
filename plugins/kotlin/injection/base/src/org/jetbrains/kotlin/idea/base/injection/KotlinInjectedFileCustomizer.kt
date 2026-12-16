// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.injection

import com.intellij.lang.injection.InjectedFileCustomizer
import com.intellij.psi.PsiFile
import org.jetbrains.kotlin.analysis.api.projectStructure.TRANSPARENT_COPY_ORIGIN_KEY

internal class KotlinInjectedFileCustomizer : InjectedFileCustomizer {
    override fun customize(file: PsiFile) {
        file.putUserData(TRANSPARENT_COPY_ORIGIN_KEY, true)
    }
}
