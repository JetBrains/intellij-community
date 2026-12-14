// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test.cases

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.debugger.test.AbstractK2RuntimeTypeEvaluatorTest
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test

@TestApplication
@TestRoot("jvm-debugger/test/k2")
@TestDataPath("\$PROJECT_ROOT/community/plugins/kotlin/jvm-debugger/test/k2")
@TestMetadata("../testData/runtimeType")
class K2RuntimeTypeEvaluatorTest : AbstractK2RuntimeTypeEvaluatorTest() {
    @Test
    @TestMetadata("runtimeType.kt")
    fun testRuntimeType() {
        doTest("../testData/runtimeType/runtimeType.kt")
    }

    @Test
    @TestMetadata("intersectionType.kt")
    fun testIntersectionType() {
        doTest("../testData/runtimeType/intersectionType.kt")
    }

    @Test
    @TestMetadata("localClass.kt")
    fun testLocalClass() {
        doTest("../testData/runtimeType/localClass.kt")
    }

    @Test
    @TestMetadata("intersectionLocal.kt")
    fun testIntersectionLocal() {
        doTest("../testData/runtimeType/intersectionLocal.kt")
    }
}
