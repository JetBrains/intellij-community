// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.tools.projectWizard.compatibility

import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
class WizardVersionTest {
    @Test
    fun testDefaultVersionsExist() {
        assertNotNull(KotlinWizardVersionStore.getInstance().state, "Wizard version default data should exist")
    }
}