// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.fir.uast.test

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.uast.test.kotlin.TEST_KOTLIN_MODEL_PATH
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class KotlinUastValuesTest : AbstractFirUastValuesTest() {

    override val testBasePath: Path = TEST_KOTLIN_MODEL_PATH

    @Test
    fun testAssertion(): Unit = doCheck("Assertion.kt")

    @Test
    fun testDelegate(): Unit = doCheck("Delegate.kt")

    @Test
    fun testIn(): Unit = doCheck("In.kt")

    @Test
    fun testLocalDeclarations(): Unit = doCheck("LocalDeclarations.kt")

    @Test
    fun testSimple(): Unit = doCheck("Simple.kt")

    @Test
    fun testStringTemplateComplex(): Unit = doCheck("StringTemplateComplex.kt")
}