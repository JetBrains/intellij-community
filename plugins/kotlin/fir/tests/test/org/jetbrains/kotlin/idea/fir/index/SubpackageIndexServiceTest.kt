// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.index

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.base.indices.KotlinPackageIndexUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class SubpackageIndexServiceTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testBasicWithoutCaching() {
        setupSimpleTest()
        basicSimpleTest()
    }

    @Test
    fun testBasicWithCaching() {
        setupSimpleTest()
        basicSimpleTest()
        basicSimpleTest()
    }

    private fun basicSimpleTest(): Unit = runReadAction {
        val fqName1 = FqName("foo")
        val fqName2 = fqName1.child(Name.identifier("bar"))
        val fqName30 = fqName2.child(Name.identifier("zoo"))
        val fqName31 = fqName2.child(Name.identifier("moo"))

        listOf(FqName.ROOT, fqName1, fqName2, fqName30, fqName31).forEach {
            assertTrue(KotlinPackageIndexUtils.packageExists(it, myFixture.project), "fqName `${it.asString()}` should exist")
        }

        val scope = myFixture.module.moduleProductionSourceScope

        listOf(FqName.ROOT, fqName1, fqName2, fqName30, fqName31).forEach {
            assertTrue(KotlinPackageIndexUtils.packageExists(it, scope), "fqName `${it.asString()}` should exist")
        }

        listOf(fqName2.child(Name.identifier("doo")), FqName("a")).forEach {
            assertFalse(KotlinPackageIndexUtils.packageExists(it, scope), "fqName `${it.asString()}` shouldn't exist")
        }

        assertThat(listOf(fqName1)).containsExactlyInAnyOrderElementsOf(KotlinPackageIndexUtils.getSubpackages(FqName.ROOT, scope) { true })
        assertThat(listOf(fqName2)).containsExactlyInAnyOrderElementsOf(KotlinPackageIndexUtils.getSubpackages(fqName1, scope, { true }))
        assertThat(listOf(fqName31, fqName30)).containsExactlyInAnyOrderElementsOf(KotlinPackageIndexUtils.getSubpackages(fqName2, scope, { true })
            .sortedBy(FqName::asString))

        listOf(fqName31, fqName30, fqName31.child(Name.identifier("a")), fqName30.child(Name.identifier("a"))).forEach {
            assertTrue(KotlinPackageIndexUtils.getSubpackages(it, scope, { true }).isEmpty())
        }
    }

    private fun setupSimpleTest() {
        myFixture.configureByText("1.kt", "package foo.bar.zoo")
        myFixture.configureByText("2.kt", "package foo.bar.moo")
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
