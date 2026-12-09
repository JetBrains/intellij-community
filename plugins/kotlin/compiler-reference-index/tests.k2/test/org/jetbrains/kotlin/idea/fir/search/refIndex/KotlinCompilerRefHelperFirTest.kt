// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.search.refIndex

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.search.refIndex.AbstractKotlinCompilerRefHelperTest
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.junit.jupiter.api.BeforeEach

@TestApplication
class KotlinCompilerRefHelperFirTest : AbstractKotlinCompilerRefHelperTest() {

    @BeforeEach
    fun setUp(): Unit = timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
            ConfigLibraryUtil.configureKotlinRuntime(module)
        }
    }
}