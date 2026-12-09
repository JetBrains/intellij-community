// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.fir.uast.test

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.fir.uast.test.env.kotlin.AbstractFirUastTest
import org.jetbrains.uast.UFile
import org.jetbrains.uast.test.common.kotlin.resolvableWithTargets
import org.jetbrains.uast.test.env.kotlin.assertEqualsToFile
import org.jetbrains.uast.test.kotlin.TEST_KOTLIN_MODEL_PATH
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class KotlinUastResolveEverythingTest : AbstractFirUastTest() {
    override val testBasePath: Path = TEST_KOTLIN_MODEL_PATH

    override fun check(filePath: String, file: UFile) {
        val expected = Path.of(filePath.removeSuffix(".kt") + ".resolved.txt").toFile()
        assertEqualsToFile("resolved", expected, file.resolvableWithTargets())
    }

    @Test
    fun testClassAnnotation(): Unit = doCheck("ClassAnnotation.kt")

    @Test
    fun testLocalDeclarations(): Unit = doCheck("LocalDeclarations.kt")

    @Test
    fun testConstructors(): Unit = doCheck("Constructors.kt")

    @Test
    fun testSimpleAnnotated(): Unit = doCheck("SimpleAnnotated.kt")

    @Test
    fun testAnonymous(): Unit = doCheck("Anonymous.kt")

    @Test
    fun testTypeReferences(): Unit = doCheck("TypeReferences.kt")

    @Test
    fun testImports(): Unit = doCheck("Imports.kt")

    @Test
    fun testReifiedResolve(): Unit = doCheck("ReifiedResolve.kt")

    @Test
    fun testResolve(): Unit = doCheck("Resolve.kt")

    @Test
    fun testPropertyReferences(): Unit = doCheck("PropertyReferences.kt")

    @Test
    fun testTypeAliasConstructorReference(): Unit = doCheck("TypeAliasConstructorReference.kt")

    @Test
    fun testComments(): Unit = doCheck("Comments.kt")
}