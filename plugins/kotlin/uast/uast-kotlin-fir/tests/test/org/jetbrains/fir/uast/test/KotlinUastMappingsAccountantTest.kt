// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher
import com.intellij.platform.uast.testFramework.common.PsiClassToString
import com.intellij.platform.uast.testFramework.common.UastMappingsAccountantTest
import com.intellij.platform.uast.testFramework.common.UastMappingsAccountantTestBase
import com.intellij.platform.uast.testFramework.common.sourcesFromDirRecursive
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.uast.test.kotlin.TEST_KOTLIN_MODEL_DIR
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

/**
 * Computes Kotlin PSI to UAST mappings over the [org.jetbrains.uast.test.kotlin.TEST_KOTLIN_MODEL_DIR]
 */
@TestApplication
@Disabled("Not a test suite, should be called manually only")
class KotlinUastMappingsAccountantTest : UastMappingsAccountantTestBase {
    companion object {
        private val LOG = logger<KotlinUastMappingsAccountantTest>()
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    private val ktFileMatcher = ExtensionFileNameMatcher(KotlinFileType.INSTANCE.defaultExtension)

    private val delegate by lazy(LazyThreadSafetyMode.NONE) {
        UastMappingsAccountantTest(
          sources = sourcesFromDirRecursive(TEST_KOTLIN_MODEL_DIR, ktFileMatcher, myFixture).asIterable(),
          storeResultsTo = TEST_KOTLIN_MODEL_DIR.absoluteFile.parentFile.toPath(),
          resultsNamePrefix = "kotlin-mappings",
          psiClassPrinter = PsiClassToString.kotlinAsIs,
          logger = LOG
        )
    }

    @Test
    override fun `test compute mappings by PSI element and print as trees oriented as child to parent`(): Unit =
        delegate.`test compute mappings by PSI element and print as trees oriented as child to parent`()

    @Test
    override fun `test compute mappings by PSI element and print as trees oriented as parent to child`(): Unit =
        delegate.`test compute mappings by PSI element and print as trees oriented as parent to child`()

    @Test
    override fun `test compute mappings by PSI element and print as lists oriented as child to parent`(): Unit =
        delegate.`test compute mappings by PSI element and print as lists oriented as child to parent`()

    @Test
    override fun `test compute mappings by PSI element and print as lists oriented as parent to child`(): Unit =
        delegate.`test compute mappings by PSI element and print as lists oriented as parent to child`()

    @Test
    override fun `test compute mappings by UAST element and print as trees oriented as child to parent`(): Unit =
        delegate.`test compute mappings by UAST element and print as trees oriented as child to parent`()

    @Test
    override fun `test compute mappings by UAST element and print as trees oriented as parent to child`(): Unit =
        delegate.`test compute mappings by UAST element and print as trees oriented as parent to child`()

    @Test
    override fun `test compute mappings by UAST element and print as lists oriented as child to parent`(): Unit =
        delegate.`test compute mappings by UAST element and print as lists oriented as child to parent`()

    @Test
    override fun `test compute mappings by UAST element and print as lists oriented as parent to child`(): Unit =
        delegate.`test compute mappings by UAST element and print as lists oriented as parent to child`()

    @Test
    override fun `test compute mappings by UAST element and print as a priory lists of PSI elements`(): Unit =
        delegate.`test compute mappings by UAST element and print as a priory lists of PSI elements`()
}