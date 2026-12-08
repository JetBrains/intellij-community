// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.k2.quickDoc

import com.intellij.codeInsight.documentation.DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.runReadAction
import com.intellij.platform.backend.documentation.impl.resolveLink
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.codeinsight.utils.findExistingEditor
import org.jetbrains.kotlin.idea.k2.codeinsight.quickDoc.resolveKDocLink
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.startOffset
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestRoot("idea/tests")
@TestMetadata("testData/kdoc/navigate")
@TestApplication
class QuickDocNavigationTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private lateinit var testMethodName: String

    @BeforeEach
    fun setUp(testInfo: TestInfo) {
        testMethodName = testInfo.testMethod.get().name
    }

    @AfterEach
    fun tearDown() {
        runInEdtAndWait { myFixture.project.invalidateCaches() }
    }

    @Test
    fun testSimple() {
        val target = resolveDocLink("C")
        assertInstanceOf(KtClass::class.java, target)
        assertEquals("C", runReadAction { (target as KtClass).name })
    }

    @Test
    fun testJdkClass() {
        val target = resolveDocLink("ArrayList")
        assertInstanceOf(PsiClass::class.java, target)
        assertEquals("ArrayList", runReadAction { (target as PsiClass).name })
    }

    @Test
    fun testStdlibFunction() {
        val target = resolveDocLink("reader")
        assertInstanceOf(KtFunction::class.java, target)
        assertEquals("reader", runReadAction { (target as KtFunction).name })
    }

    @Test
    fun testQualifiedName() {
        val target = resolveDocLink("a.b.c.D")
        assertInstanceOf(KtClass::class.java, target)
        assertEquals("D", runReadAction { (target as KtClass).name })
    }

    @Test
    fun testTopLevelFun() {
        val target = resolveDocLink("doc.topLevelFun")
        assertInstanceOf(KtFunction::class.java, target)
        assertEquals("topLevelFun", runReadAction { (target as KtFunction).name })
    }

    @Test
    fun testTopLevelFunShortName() {
        val target = resolveDocLink("topLevelFun")
        assertInstanceOf(KtFunction::class.java, target)
        assertEquals("topLevelFun", runReadAction { (target as KtFunction).name })
    }

    @Test
    fun testTopLevelFunParameterName() {
        val target = resolveDocLink("x")
        assertInstanceOf(KtParameter::class.java, target)
        assertEquals("x", runReadAction { (target as KtParameter).name })
    }

    @Test
    fun testTopLevelProperty() {
        val target = resolveDocLink("doc.topLevelProperty")
        assertInstanceOf(KtProperty::class.java, target)
        assertEquals("topLevelProperty", runReadAction { (target as KtProperty).name })
    }

    @Test
    fun testTopLevelExtensionPropertyWithThis() {
        val target = resolveDocLink("this")
        assertInstanceOf(KtTypeReference::class.java, target)
        assertEquals("A", runReadAction { (target as KtTypeReference).text })
    }

    @Test
    fun testResolveFromJava() {
        val files = myFixture.configureByFiles(
            getTestName(false) + "_Java.java",
            getTestName(false) + "_Kotlin.kt"
        )

        val editor = runReadAction { files.first().findExistingEditor() }
        assertNotNull(editor)
        
        val targets = runReadAction {
            IdeDocumentationTargetProvider.getInstance(myFixture.project).documentationTargetsForInlineDoc(
                editor!!,
                files.first(),
                files.first().findElementAt(editor.caretModel.offset)!!.startOffset
            )
        }
        assertTrue(targets.isNotEmpty(), "No documentation target available")

        val resolved = runReadAction { resolveLink(targets.first(), "${PSI_ELEMENT_PROTOCOL}kotlinFun2") }
        assertNotNull(resolved, "The link isn't resolved")
    }

    private fun resolveDocLink(linkText: String): PsiElement? {
        myFixture.configureByFile(getTestName(true) + ".kt")
        val source = runReadAction { myFixture.elementAtCaret.getParentOfType<KtDeclaration>(false) }
        return ActionUtil.underModalProgress(myFixture.project, "") { resolveKDocLink(linkText.split('.'), source!!) }
    }

    private fun getTestName(lowercaseFirstLetter: Boolean): String = PlatformTestUtil.getTestName(testMethodName, lowercaseFirstLetter)

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
