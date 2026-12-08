// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggester
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.SpecialNames
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class KotlinClassNameSuggesterTest {

    @Test
    fun testTopLevelClass(): Unit = test("x/y/Foo", "foo")
    @Test
    fun testJavaLangString(): Unit = test("java/lang/String", "string")
    @Test
    fun testKotlinList(): Unit = test("kotlin/collections/List", "list")
    @Test
    fun testNestedClass(): Unit = test("x/y/Foo.Bar.Baz", "baz", "barBaz", "fooBarBaz")
    @Test
    fun testDefaultPackageTopLevelClass(): Unit = test("Foo", "foo")
    @Test
    fun testDefaultPackageNestedClass(): Unit = test("Foo.Bar.Baz", "baz", "barBaz", "fooBarBaz")
    @Test
    fun testAnonymousClass(): Unit = test(ClassId(FqName.ROOT, FqName.topLevel(SpecialNames.ANONYMOUS), true), "anonymous")
    @Test
    fun testCompoundName(): Unit = test("FooBarBaz", "baz", "barBaz", "fooBarBaz")
    @Test
    fun testNestedCompoundName(): Unit = test("FooBar.BazBoo", "boo", "bazBoo", "fooBarBazBoo")

    private fun test(classIdString: String, vararg names: String) {
        test(ClassId.fromString(classIdString), *names)
    }

    private fun test(classId: ClassId, vararg names: String) {
        val nameSuggester = KotlinNameSuggester()
        val actualNames = nameSuggester.suggestClassNames(classId).toList().sorted()
        assertEquals(names.sorted(), actualNames)
    }
}