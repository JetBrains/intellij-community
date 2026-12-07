// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.bindToElement

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMember
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelPropertyFqnNameIndex
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtElement
import java.io.File

abstract class AbstractK2BindToElementTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [doK2BindToTest] with [bindToElement] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path -> doK2BindToTest(fixture, path) { bindToElement(fixture, path, it) } }, javaClass, testDataFilePath)
    }

    companion object {
        private val DESCRIPTOR = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

/**
 * Binds the main reference of [refElement] to the element that the `BIND_TO` directive names,
 * and compares the file with the `.after` file of [path].
 * The directive gives a class, a top-level function or property, or a member of a Java class.
 * Only the write command runs on the EDT.
 */
private fun bindToElement(fixture: JavaCodeInsightTestFixture, path: String, refElement: KtElement) {
    val (mainReference, bindTarget) = runReadAction {
        val mainReference = refElement.mainReference ?: error("Ref element doesn't have a main reference")
        val bindTarget = findElementToBind(fixture)?.unwrapped ?: error("Could not find element to bind")
        mainReference to bindTarget
    }
    runInEdtAndWait {
        fixture.project.executeWriteCommand("bindToElement") {
            mainReference.bindToElement(bindTarget)
        }
    }
    fixture.checkResultByFile("${File(path).name}.after")
}

private fun findElementToBind(fixture: JavaCodeInsightTestFixture): PsiElement? {
    val nameToBind = InTextDirectivesUtils.findStringWithPrefixes(fixture.file.text, BIND_TO) ?: return null
    val projectScope = GlobalSearchScope.allScope(fixture.project)
    return JavaPsiFacade.getInstance(fixture.project).findClass(nameToBind, projectScope)
           ?: KotlinTopLevelFunctionFqnNameIndex[nameToBind, fixture.project, projectScope].firstOrNull()
           ?: KotlinTopLevelPropertyFqnNameIndex[nameToBind, fixture.project, projectScope].firstOrNull()
           ?: findMember(fixture, nameToBind, projectScope)
}

private fun findMember(fixture: JavaCodeInsightTestFixture, nameToBind: String, projectScope: GlobalSearchScope): PsiMember? {
    val containerFqn = nameToBind.substringBeforeLast(".")
    val memberName = nameToBind.substringAfterLast(".")
    val containingClass = JavaPsiFacade.getInstance(fixture.project).findClass(containerFqn, projectScope) ?: return null
    return containingClass.findMethodsByName(memberName, /* checkBases = */ false).firstOrNull()
           ?: containingClass.findFieldByName(memberName, /* checkBases = */ false)
           ?: containingClass.findMethodsByName("get" + memberName.replaceFirstChar { it.uppercase() }, /* checkBases = */ false).firstOrNull()
}
