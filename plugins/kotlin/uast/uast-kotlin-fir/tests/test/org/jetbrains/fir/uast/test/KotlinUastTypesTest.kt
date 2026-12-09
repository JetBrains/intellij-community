// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.fir.uast.test

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.uast.test.kotlin.TEST_KOTLIN_MODEL_PATH
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class KotlinUastTypesTest : AbstractFirUastTypesTest() {

    override val testBasePath: Path = TEST_KOTLIN_MODEL_PATH

    @Test
    fun testLocalDeclarations(): Unit = doCheck("LocalDeclarations.kt")

    @Test
    fun testUnexpectedContainerException(): Unit = doCheck("UnexpectedContainerException.kt")

    @Test
    fun testCycleInTypeParameters(): Unit = doCheck("CycleInTypeParameters.kt")

    @Test
    fun testEa101715(): Unit = doCheck("ea101715.kt")

    @Test
    fun testStringTemplate(): Unit = doCheck("StringTemplate.kt")

    @Test
    fun testStringTemplateComplex(): Unit = doCheck("StringTemplateComplex.kt")

    @Test
    fun testInferenceInsideUnresolvedConstructor(): Unit = doCheck("InferenceInsideUnresolvedConstructor.kt")

    @Test
    fun testInnerNonFixedTypeVariable(): Unit = doCheck("InnerNonFixedTypeVariable.kt")

    @Test
    fun testAnnotatedTypes(): Unit = doCheck("AnnotatedTypes.kt")
}
