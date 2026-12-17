// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.search

import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiClass
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.AnnotatedElementsSearch
import com.intellij.psi.stubs.StubUpdatingIndex
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FileBasedIndexEx
import com.intellij.util.indexing.FileContentImpl
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.ref.Reference
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinAnnotatedElementsSearcherTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @Test
    fun testApproximateSearchIncludesUnresolvedAnnotations(): Unit = timeoutRunBlocking {
        checkApproximateSearch(byName = false, local = false)
    }

    @Test
    fun testApproximateSearchByNameIncludesUnresolvedAnnotations(): Unit = timeoutRunBlocking {
        checkApproximateSearch(byName = true, local = false)
    }

    @Test
    fun testApproximateLocalSearchIncludesUnresolvedAnnotations(): Unit = timeoutRunBlocking {
        checkApproximateSearch(byName = false, local = true)
    }

    @Test
    fun testExactSearchRejectsAnnotationsWithSameShortName(): Unit = timeoutRunBlocking {
        val project = fixture.project
        fixture.addClass("package test; public @interface SearchAnnotation {}")
        fixture.addClass("package other; public @interface SearchAnnotation {}")
        val file = fixture.addFileToProject(
            "test/SearchTarget.kt",
            """
                package test
                import test.SearchAnnotation as Alias
                @Alias class SearchTarget
                @other.SearchAnnotation class OtherTarget
            """.trimIndent()
        )
        IndexingTestUtil.suspendUntilIndexesAreReady(project)

        val actual = readAction {
            val parameters = AnnotatedElementsSearch.Parameters(
                findPsiClass(project, "test.SearchAnnotation"),
                GlobalSearchScope.fileScope(project, file.virtualFile),
                false,
                PsiClass::class.java
            )
            AnnotatedElementsSearch.searchElements(parameters).findAll().map { (it as PsiClass).name }
        }
        assertEquals(listOf("SearchTarget"), actual)
    }

    private suspend fun checkApproximateSearch(byName: Boolean, local: Boolean) {
        val project = fixture.project
        fixture.addClass("package test; public @interface SearchAnnotation {}")
        val file = fixture.addFileToProject(
            "test/SearchTarget.kt",
            """
                package test
                import test.SearchAnnotation as Alias
                import missing.SearchAnnotation as UnresolvedAlias
                @Alias class SearchTarget
                @UnresolvedAlias class UnresolvedTarget
            """.trimIndent()
        )
        IndexingTestUtil.suspendUntilIndexesAreReady(project)

        val actual = readAction {
            val scope = if (local) LocalSearchScope(file) else GlobalSearchScope.fileScope(project, file.virtualFile)
            val parameters = if (byName) {
                AnnotatedElementsSearch.Parameters(project, "test.SearchAnnotation", scope, true, PsiClass::class.java)
            } else {
                AnnotatedElementsSearch.Parameters(findPsiClass(project, "test.SearchAnnotation"), scope, true, PsiClass::class.java)
            }
            AnnotatedElementsSearch.searchElements(parameters).findAll().map { (it as PsiClass).name }.sortedBy { it }
        }
        assertEquals(listOf("SearchTarget", "UnresolvedTarget"), actual)
    }

    @Test
    fun testReindexesFileWhenAnnotationIndexPointsToClass(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val project = fixture.project
        fixture.addClass("package test; public @interface StubRecoveryAnnotation {}")
        val packageLine = "package test\n"
        val annotation = "@StubRecoveryAnnotation\n"
        val precedingClasses = "class First\nclass Second\n"
        val target = "class StubRecoveryTarget\n"
        val file = fixture.addFileToProject(
            "test/StubRecoveryTarget.kt",
            packageLine + precedingClasses + annotation + target
        )
        IndexingTestUtil.suspendUntilIndexesAreReady(project)

        val virtualFile = file.virtualFile
        val scope = GlobalSearchScope.fileScope(project, virtualFile)
        val errors = mutableListOf<String>()
        val errorProcessor = object : LoggedErrorProcessor() {
            override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
                if (!message.contains("psiElement is not instance of requiredClass")) {
                    return super.processError(category, message, details, t)
                }
                errors.add(message)
                return Action.NONE
            }
        }
        readActionBlocking {
            val index = FileBasedIndex.getInstance() as FileBasedIndexEx
            assertNotNull(index.getSingleEntryIndexData(StubUpdatingIndex.INDEX_ID, virtualFile, project))
            val ast = file.node
            try {
                // The old annotation stub ID points to a class in the current AST.
                val staleText = packageLine + annotation + precedingClasses + target
                val staleContent = FileContentImpl.createByContent(virtualFile, { staleText.toByteArray() }, project)
                val stubIndex = index.getIndex(StubUpdatingIndex.INDEX_ID)
                index.runCleanupAction {
                    stubIndex.mapInputAndPrepareUpdate(FileBasedIndex.getFileId(virtualFile), staleContent).update()
                }
                LoggedErrorProcessor.executeWith(errorProcessor).use {
                    val members = findAnnotatedMembers(project, scope)
                    assertTrue(members.isEmpty(), members.toString())
                }
            } finally {
                Reference.reachabilityFence(ast)
            }
        }
        assertEquals(1, errors.size, errors.toString())
        val error = errors.single()
        assertTrue(error.contains("Looking for StubRecoveryAnnotation in"), error)

        IndexingTestUtil.suspendUntilIndexesAreReady(project)
        assertEquals(listOf("StubRecoveryTarget"), readAction { findAnnotatedMembers(project, scope) })
    }

    @RequiresReadLock
    private fun findAnnotatedMembers(project: Project, scope: GlobalSearchScope): List<String?> {
        val annotationClass = findPsiClass(project, "test.StubRecoveryAnnotation")
        return AnnotatedElementsSearch.searchElements(annotationClass, scope, PsiClass::class.java).findAll().map { it.name }
    }

    companion object {
        private val DESCRIPTOR = KotlinLightProjectDescriptor.INSTANCE
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
