// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.completion.test

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.template.impl.LiveTemplateCompletionContributor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.test.CONFIGURE_LIBRARY_PREFIX
import org.jetbrains.kotlin.idea.test.CompilerTestDirectives
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.configureRegistryAndRun
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.platform.TargetPlatform
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

/**
 * Runs the completion test of a test data file on [fixture].
 *
 * The test file has a `<caret>` and the directives of [ExpectedCompletionUtils], for example `// EXIST:`, `// ABSENT:`,
 * `// NUMBER:` and `// INVOCATION_COUNT:`. [testCompletion] checks the items of the lookup against them.
 * [platform] selects the platform directives, for example `// EXIST_JAVA_ONLY:`.
 * Without a directive, the completion has the type [defaultCompletionType] and the invocation count [defaultInvocationCount].
 *
 * [complete] completes at the caret. By default, it calls [JavaCodeInsightTestFixture.complete], and then calls
 * [checkLookupElement] for each item.
 */
@TestOnly
class KotlinCompletionTester(
    private val fixture: JavaCodeInsightTestFixture,
    private val platform: TargetPlatform,
    private val defaultCompletionType: CompletionType,
    private val defaultInvocationCount: Int = 0,
    private val checkLookupElement: (LookupElement) -> Unit = {},
    private val complete: (CompletionType, Int) -> Array<LookupElement>? = { completionType, invocationCount ->
        fixture.complete(completionType, invocationCount)?.also { items -> items.forEach(checkLookupElement) }
    },
) {
    /**
     * Runs the test of [testFile] with the excluded packages of [withCompletionExcludedPackages].
     *
     * [configure] opens the test files in [fixture]. By default, it configures [testFile] by its name in the test data path.
     * Then the tester applies the `// REGISTRY:` directives, the compiler option directives and the library directives of the file.
     * [executeTest] wraps the completion and its checks, for example in an `IGNORE_K2` check of [IgnoreTests].
     *
     * [configure] runs on the calling thread. The rest of the test runs in one EDT block,
     * because the lookup of the completion is a popup that lives on the EDT.
     */
    suspend fun doTest(
        testFile: File,
        configure: suspend () -> Unit = { fixture.configureByFile(testFile.name) },
        executeTest: (test: () -> Unit) -> Unit = { it() },
    ) {
        withCompletionExcludedPackages {
            configure()

            val fileText = FileUtil.loadFile(testFile, true)
            val project = fixture.project
            val module = fixture.module
            withContext(Dispatchers.EDT) {
                configureRegistryAndRun(project, fileText) {
                    withCustomCompilerOptions(fileText, project, module) {
                        assertTrue(fileText.contains("<caret>"), "\"<caret>\" is missing in file \"$testFile\"")
                        ConfigLibraryUtil.configureLibrariesByDirective(module, fileText)

                        executeTest {
                            if (ExpectedCompletionUtils.shouldRunHighlightingBeforeCompletion(fileText)) {
                                fixture.doHighlighting()
                            }
                            if (ExpectedCompletionUtils.isWithLiveTemplates(fileText)) {
                                LiveTemplateCompletionContributor.setShowTemplatesInTests(true, fixture.testRootDisposable)
                            }
                            testCompletion(
                                fileText,
                                platform,
                                complete,
                                defaultCompletionType,
                                defaultInvocationCount,
                                additionalValidDirectives = VALID_DIRECTIVES,
                            )
                        }
                    }
                }
            }
        }
    }

    private companion object {
        val VALID_DIRECTIVES: List<String> = CompilerTestDirectives.ALL_COMPILER_TEST_DIRECTIVES +
                listOf(IgnoreTests.DIRECTIVES.FIR_IDENTICAL, IgnoreTests.DIRECTIVES.IGNORE_K2) +
                listOf(CONFIGURE_LIBRARY_PREFIX, "WITH_STDLIB") +
                listOf("PLATFORM:", "FILE:", "MAIN") // the multiplatform directives
    }
}

/**
 * The packages that the completion test data excludes from the completion.
 */
@TestOnly
val COMPLETION_TEST_EXCLUDED_PACKAGES: Array<String> = arrayOf("excludedPackage", "somePackage.ExcludedClass")

/**
 * Runs [block] with [COMPLETION_TEST_EXCLUDED_PACKAGES] in [CodeInsightSettings.EXCLUDED_PACKAGES], and clears them after [block].
 */
@TestOnly
inline fun <T> withCompletionExcludedPackages(block: () -> T): T {
    CodeInsightSettings.getInstance().EXCLUDED_PACKAGES = COMPLETION_TEST_EXCLUDED_PACKAGES
    try {
        return block()
    }
    finally {
        CodeInsightSettings.getInstance().EXCLUDED_PACKAGES = emptyArray()
    }
}

/**
 * The descriptor of the JVM basic completion tests: the mock JDK 1.8 and the Kotlin runtime, without the JetBrains annotations.
 */
@TestOnly
object KotlinJdkAndLibraryProjectDescriptorOnJdk18 : KotlinWithJdkAndRuntimeLightProjectDescriptor() {
    override fun addDefaultLibraries(model: ModifiableRootModel) {
        // Skip adding JetBrains annotation for completion tests
    }
}

/**
 * Adds the classes that the JVM basic completion tests use and that the mock JDK 1.8 does not have.
 */
@TestOnly
fun JavaCodeInsightTestFixture.addClassesMissingInMockJdk18() {
    addCharacterCodingException()
    addAppendable()
    addHashSet()
    addLinkedHashSet()
    addNoSuchAlgorithmException()
    addUnknownHostException()
    addSocket()
    addSwingUtilities()
    addSqlStatement()
    addSqlArray()
    addSqlBlob()
    addSqlDate()
    addUrlConnection()
}
