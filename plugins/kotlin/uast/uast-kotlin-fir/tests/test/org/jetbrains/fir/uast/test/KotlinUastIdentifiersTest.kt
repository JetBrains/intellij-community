// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.fir.uast.test

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.uast.test.kotlin.TEST_KOTLIN_MODEL_PATH
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class KotlinUastIdentifiersTest : AbstractFirUastIdentifiersTest() {

    override val testBasePath: Path = TEST_KOTLIN_MODEL_PATH

    @Test
    fun testLocalDeclarations(): Unit = doCheck("LocalDeclarations.kt")

    @Test
    fun testComments(): Unit = doCheck("Comments.kt")

    @Test
    fun testConstructors(): Unit = doCheck("Constructors.kt")

    @Test
    fun testSimpleAnnotated(): Unit = doCheck("SimpleAnnotated.kt")

    @Test
    fun testAnonymous(): Unit = doCheck("Anonymous.kt")

    @Test
    fun testLambdas(): Unit = doCheck("Lambdas.kt")

    @Test
    fun testSuperCalls(): Unit = doCheck("SuperCalls.kt")

    @Test
    fun testPropertyInitializer(): Unit = doCheck("PropertyInitializer.kt")

    @Test
    fun testEnumValuesConstructors(): Unit = doCheck("EnumValuesConstructors.kt")

    @Test
    fun testNonTrivialIdentifiers(): Unit = doCheck("NonTrivialIdentifiers.kt")

    @Test
    fun testBrokenDataClass(): Unit = doCheck("BrokenDataClass.kt")

    @Test
    fun testBrokenGeneric(): Unit = doCheck("BrokenGeneric.kt")
}