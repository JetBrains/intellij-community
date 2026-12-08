// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.navigation

import org.jetbrains.kotlin.idea.navigation.AbstractKotlinGotoRelatedSymbolMultiModuleTest
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

abstract class AbstractFirGotoRelatedSymbolMultiModuleTest : AbstractKotlinGotoRelatedSymbolMultiModuleTest() {
    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }
}