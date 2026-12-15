// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.documentation

import com.intellij.codeInsight.documentation.DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL
import com.intellij.lang.documentation.psi.psiDocumentationTargets
import com.intellij.model.Pointer
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.platform.backend.documentation.impl.resolveLinkToTarget
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.kdoc.psi.impl.KDocName
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Checks the KDoc `@sample` links of module `code` to samples in the test sources of module `samples`.
 * Module `samples` depends on module `code`, so the samples are outside the scope of the documented declaration.
 */
@TestApplication
class KDocSampleMultiModuleResolveTest {
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, IDEA_TEST_DATA_DIR.resolve("kdoc/multiModuleResolve").slashedPath)

    /**
     * The test data directory `fqName` holds the modules, so each check of this test shares one test method.
     */
    @Test
    fun testFqName(): Unit = timeoutRunBlocking {
        val documented = setUpDocumentedFunction()
        val target = readAction { psiDocumentationTargets(documented, documented).first().createPointer() }
        val sampleTargets = resolveSampleSubjects(documented)
        val html = computeDocumentationBlocking(target)!!.html
        val samplesLinkTarget = resolveLink(target, "samples.SampleGroup.mySample")
        val unresolvedLinkTarget = resolveLink(target, "smaplez.a.b.c.Samplez.sssample")

        assertAll(
            {
                assertEquals(
                    mapOf(
                        "samples.SampleGroup.mySample" to "samples.SampleGroup.mySample",
                        "samples.megasamples.MegaSamplesGroup.megaSample" to "samples.megasamples.MegaSamplesGroup.megaSample",
                        "samples.notindir.NotInDirSamples.sssample" to "samples.notindir.NotInDirSamples.sssample",
                        "smaplez.a.b.c.Samplez.sssample" to null,
                    ),
                    sampleTargets,
                )
            },
            { assertTrue(html.contains("Hello,&#32;world"), html) },
            { assertTrue(html.contains("...---..."), html) },
            { assertTrue(html.contains("location&#32;is&#32;samplesTest/"), html) },
            {
                val afterUnresolvedLink = html.substringAfter(PSI_ELEMENT_PROTOCOL + "smaplez.a.b.c.Samplez.sssample").substringBefore("</td>")
                assertFalse(afterUnresolvedLink.contains("<pre>"), html)
            },
            { assertEquals("samples.SampleGroup.mySample", samplesLinkTarget) },
            { assertNull(unresolvedLinkTarget) },
        )
    }

    private suspend fun setUpDocumentedFunction(): KtNamedFunction {
        val code = fixture.module("code")
        val samples = fixture.module("samples", hasTestRoot = true)
        ModuleRootModificationUtil.addDependency(samples, code)
        IndexingTestUtil.waitUntilIndexesAreReady(fixture.project)
        return readAction {
            val usageFile = code.contentRoot().findChild("usage.kt")!!
            val ktFile = PsiManager.getInstance(fixture.project).findFile(usageFile) as KtFile
            ktFile.declarations.single { it.name == "some" } as KtNamedFunction
        }
    }

    private suspend fun resolveSampleSubjects(documented: KtNamedFunction): Map<String, String?> = readAction {
        documented.docComment!!.getDefaultSection().findTagsByName("sample").associate { tag ->
            val subjectName = tag.getSubjectLink()!!.collectDescendantsOfType<KDocName>().last()
            val target = subjectName.reference?.resolve() as? KtNamedFunction
            subjectName.getQualifiedNameAsFqName().asString() to target?.fqName?.asString()
        }
    }

    private suspend fun resolveLink(target: Pointer<out DocumentationTarget>, link: String): String? {
        val resolved = resolveLinkToTarget(target, PSI_ELEMENT_PROTOCOL + link) ?: return null
        return readAction { ((resolved.dereference()?.navigatable as? PsiElement) as? KtNamedFunction)?.fqName?.asString() }
    }

    private fun Module.contentRoot() = ModuleRootManager.getInstance(this).contentRoots.single()

    private companion object {
        val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
