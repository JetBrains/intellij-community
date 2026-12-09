// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.codeInsight

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.Iconable
import com.intellij.psi.search.searches.ClassInheritorsSearch
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.icons.RowIcon
import com.intellij.util.PsiIconUtil
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import javax.swing.Icon

@TestApplication
class FirKotlinIconProviderTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    @AfterEach
    fun tearDown() {
        myFixture.project.invalidateCaches()
    }

    @Test
    fun testJavaBase() {
        val aClass = myFixture.addClass("public class BaseJavaClass {}")
        myFixture.addFileToProject("foo.kt", "class Foo : BaseJavaClass() {}")
        val iconString = runReadAction {
            val psiClass = ClassInheritorsSearch.search(aClass).findFirst()!!
            val icon = PsiIconUtil.getIconFromProviders(psiClass, Iconable.ICON_FLAG_VISIBILITY or Iconable.ICON_FLAG_READ_STATUS)
            ((icon as? RowIcon)?.allIcons?.joinToString(transform = Icon::toString) ?: icon)?.toString()
        }
        assertEquals("org/jetbrains/kotlin/idea/icons/classKotlin.svg", iconString)
    }

    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}
