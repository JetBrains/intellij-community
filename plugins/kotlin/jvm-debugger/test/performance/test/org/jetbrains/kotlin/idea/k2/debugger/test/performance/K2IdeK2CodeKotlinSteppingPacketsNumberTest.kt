// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test.performance

import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.debugger.test.KotlinDebuggerTestOptions
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test

@PerformanceUnitTest
@TestApplication
@TestRoot("jvm-debugger/test/k2")
@TestDataPath("\$PROJECT_ROOT/community/plugins/kotlin/jvm-debugger/test/k2")
@TestMetadata("../testData/stepping/packets")
class K2IdeK2CodeKotlinSteppingPacketsNumberTest : AbstractKotlinSteppingPacketsNumberTest(
    KotlinDebuggerTestOptions().withCompileWithK2(true)
) {
    @Test
    @TestMetadata("coroutineStepping.kt")
    fun testCoroutineStepping() {
        runTest("../testData/stepping/packets/coroutineStepping.kt", ::doCustomTest)
    }

    @Test
    @TestMetadata("evaluatableGetters.kt")
    fun testEvaluatableGetters() {
        runTest("../testData/stepping/packets/evaluatableGetters.kt", ::doCustomTest)
    }

    @Test
    @TestMetadata("veryLongCoroutineStack.kt")
    fun testVeryLongCoroutineStack() {
        runTest("../testData/stepping/packets/veryLongCoroutineStack.kt", ::doCustomTest)
    }
}
