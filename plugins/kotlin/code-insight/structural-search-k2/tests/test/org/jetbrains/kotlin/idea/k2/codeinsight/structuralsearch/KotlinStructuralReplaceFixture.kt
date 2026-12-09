// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch

import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.application.readAction
import com.intellij.psi.search.GlobalSearchScopes
import com.intellij.structuralsearch.Matcher
import com.intellij.structuralsearch.PatternContext
import com.intellij.structuralsearch.impl.matcher.compiler.StringToConstraintsTransformer
import com.intellij.structuralsearch.plugin.replace.ReplacementInfo
import com.intellij.structuralsearch.plugin.replace.impl.Replacer
import com.intellij.structuralsearch.plugin.replace.ui.ReplaceConfiguration
import com.intellij.structuralsearch.plugin.ui.SearchConfiguration
import com.intellij.structuralsearch.plugin.util.CollectingMatchResultSink
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.SmartList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.intellij.lang.annotations.Language
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * Creates a [KotlinStructuralReplaceFixture] on [codeInsightFixture]. Declare it as an instance property.
 * After the test, the fixture invalidates the Kotlin caches of the project.
 */
@TestOnly
fun kotlinStructuralReplaceFixture(
    codeInsightFixture: TestFixture<LightJavaCodeInsightTestFixture>,
): TestFixture<KotlinStructuralReplaceFixture> = testFixture("kotlinStructuralReplaceFixture") {
    val fixture = codeInsightFixture.init()
    initialized(KotlinStructuralReplaceFixture(fixture)) {
        fixture.project.invalidateCaches()
    }
}

/**
 * Checks a structural replace in a Kotlin file.
 */
@TestOnly
class KotlinStructuralReplaceFixture internal constructor(private val fixture: LightJavaCodeInsightTestFixture) {
    private val searchConfiguration = SearchConfiguration().apply {
        name = "SSR"
        matchOptions.setFileType(KotlinFileType.INSTANCE)
    }

    /**
     * Configures a Kotlin file with [match], replaces each match of [searchPattern] with [replacePattern],
     * and checks that the file text is [result].
     */
    fun doTest(
        searchPattern: String,
        replacePattern: String,
        @Language("kotlin") match: String,
        @Language("kotlin") result: String,
        reformat: Boolean = false,
        shortenFqNames: Boolean = false,
        context: PatternContext = KotlinStructuralSearchProfile.DEFAULT_CONTEXT
    ) {
        val project = fixture.project
        fixture.configureByText(KotlinFileType.INSTANCE, match)
        runBlocking {
            val matchOptions = searchConfiguration.matchOptions.apply {
                fillSearchCriteria(searchPattern)
                patternContext = context
                setFileType(KotlinFileType.INSTANCE)
                scope = readAction {
                    GlobalSearchScopes.openFilesScope(project)
                }
            }
            val sink = async(Dispatchers.IO) {
                val matcher = Matcher(project, matchOptions)
                val sink = CollectingMatchResultSink()
                matcher.findMatches(sink)
                sink
            }.await()
            val replaceOptions = ReplaceConfiguration(searchConfiguration).replaceOptions.apply {
                isToReformatAccordingToStyle = reformat
                isToShortenFQN = shortenFqNames
                StringToConstraintsTransformer.transformCriteria(replacePattern, matchOptions)
                replacement = matchOptions.searchPattern
            }
            invokeAndWaitIfNeeded {
                val replacer = Replacer(project, replaceOptions)
                val replacements: MutableList<ReplacementInfo> = SmartList()
                sink.matches.mapTo(replacements, replacer::buildReplacement)
                project.executeWriteCommand("Structural Replace") { replacements.forEach(replacer::replace) }
                NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
                assertEquals(result, fixture.file.text)
            }
        }
    }
}
