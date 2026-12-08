// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggester
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggester.Case
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.SpecialNames
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class KotlinNameSuggesterModeTest {

    @Test
    fun testCamel(): Unit = test("Foo.Bar.Baz", Case.CAMEL, "baz", "barBaz", "fooBarBaz")
    @Test
    fun testPascal(): Unit = test("Foo.Bar.Baz", Case.PASCAL, "Baz", "BarBaz", "FooBarBaz")
    @Test
    fun testSnake(): Unit = test("Foo.Bar.Baz", Case.SNAKE, "baz", "bar_baz", "foo_bar_baz")
    @Test
    fun testScreamingSnake(): Unit = test("Foo.Bar.Baz", Case.SCREAMING_SNAKE, "BAZ", "BAR_BAZ", "FOO_BAR_BAZ")
    @Test
    fun testKebab(): Unit = test("Foo.Bar.Baz", Case.KEBAB, "baz", "bar-baz", "foo-bar-baz")

    @Test
    fun testRootPackage(): Unit = test(SpecialNames.ROOT_PACKAGE, Case.PASCAL, "Value")
    @Test
    fun testNoNameProvided(): Unit = test(SpecialNames.NO_NAME_PROVIDED, Case.CAMEL, "value")
    @Test
    fun testAnonymous(): Unit = test(SpecialNames.ANONYMOUS, Case.SCREAMING_SNAKE, "ANONYMOUS")
    @Test
    fun testSpecialInitCamel(): Unit = test(SpecialNames.INIT, Case.CAMEL, "init")
    @Test
    fun testSpecialInitPascal(): Unit = test(SpecialNames.INIT, Case.PASCAL, "Init")

    @Test
    fun testKeywordInit(): Unit = test("init", Case.CAMEL, "init")
    @Test
    fun testKeywordClassCamel(): Unit = test("class", Case.CAMEL, "klass", "clazz")
    @Test
    fun testKeywordClassPascal(): Unit = test("class", Case.PASCAL, "Class")
    @Test
    fun testKeywordPackageCamel(): Unit = test("package", Case.CAMEL, "pkg")
    @Test
    fun testKeywordPackagePascal(): Unit = test("package", Case.PASCAL, "Package")
    @Test
    fun testKeywordWhenCamel(): Unit = test("when", Case.CAMEL, "`when`")
    @Test
    fun testKeywordWhenPascal(): Unit = test("when", Case.PASCAL, "When")

    private fun test(name: Name, case: Case, vararg names: String) {
        test(ClassId.topLevel(FqName.topLevel(name)), case, *names)
    }

    private fun test(classIdString: String, case: Case, vararg names: String) {
        test(ClassId.fromString(classIdString), case, *names)
    }

    private fun test(classId: ClassId, case: Case, vararg names: String) {
        val actualNames = KotlinNameSuggester(case).suggestClassNames(classId).toList().sorted()
        assertEquals(names.sorted(), actualNames)
    }
}