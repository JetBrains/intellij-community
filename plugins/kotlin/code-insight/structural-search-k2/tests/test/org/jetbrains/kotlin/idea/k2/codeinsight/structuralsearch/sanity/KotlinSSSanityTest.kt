// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.sanity

import com.intellij.idea.IJIgnore
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.search.GlobalSearchScopes
import com.intellij.structuralsearch.Matcher
import com.intellij.structuralsearch.plugin.ui.SearchConfiguration
import com.intellij.structuralsearch.plugin.util.CollectingMatchResultSink
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.KotlinStructuralSearchProfile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.random.Random

/**
 * Test class for spotting Kotlin constructs that are not matched by structural search.
 */
@IJIgnore(issue = "KTIJ-291")
@Disabled("Useful for local testing")
@TestApplication
class KotlinSSSanityTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    private val myConfiguration = SearchConfiguration().apply {
        name = "SSR"
        matchOptions.setFileType(KotlinFileType.INSTANCE)
    }
    private var random = Random(System.currentTimeMillis())

    @BeforeEach
    fun setUp() {
        random = Random(project.hashCode())
    }

    private fun doTest(source: String): Boolean {
        myFixture.configureByText(KotlinFileType.INSTANCE, source)

        val subtree = runReadActionBlocking {
            val tree = KtPsiFactory(project).createFile(source).children
            SanityTestElementPicker.pickFrom(tree)
        }
        if (subtree == null) {
            println("No element picked.")
            return true
        }
        val subtreeText = runReadActionBlocking { subtree.text }
        if (KotlinStructuralSearchProfile.TYPED_VAR_PREFIX in subtreeText) {
            println("The search pattern contains the typed var prefix. Aborting.")
            return true
        }

        println()
        println("Search pattern [${subtree::class.toString().split('.').last()}]:")
        println()
        println(subtreeText.lines().first())
        if (subtreeText.lines().size > 1) println(subtreeText.lines().drop(1).joinToString("\n").trimIndent())
        println()

        val matchOptions = myConfiguration.matchOptions.apply {
            fillSearchCriteria(subtreeText)
            setFileType(KotlinFileType.INSTANCE)
            scope = runReadActionBlocking { GlobalSearchScopes.openFilesScope(project) }
        }
        val matcher = Matcher(project, matchOptions)
        val sink = CollectingMatchResultSink()
        matcher.findMatches(sink)

        return sink.matches.isNotEmpty()
    }

    /** Picks a random .kt file from this project and returns its content and PSI tree. */
    private fun localKotlinSource(): List<File> {
        val kotlinFiles = File("../../../../../../community/platform/").walk().toList().filter { it.extension == "kt" && "Predefined" !in it.name }
        assert(kotlinFiles.any()) { "No .kt source found." }
        return kotlinFiles
    }

    @Test
    fun testLocalSSS() {
        val sources = localKotlinSource()
        assertTrue(sources.isNotEmpty(), "Couldn't find Kotlin source code")

        repeat(1) {
            val source = sources.random()
            println("- ${source.absolutePath}")
            assert(doTest(source.readText())) { "No match found." }
            println("Matched\n")
        }
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinLightSanityProjectDescriptor())
    }
}
