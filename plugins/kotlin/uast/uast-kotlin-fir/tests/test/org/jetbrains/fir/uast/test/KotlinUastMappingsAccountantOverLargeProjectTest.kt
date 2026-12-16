// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.uast.testFramework.common.PsiClassToString
import com.intellij.platform.uast.testFramework.common.UastMappingsAccountantSingleTestBase
import com.intellij.platform.uast.testFramework.common.UastMappingsAccountantTest
import com.intellij.platform.uast.testFramework.common.sourcesFromLargeProject
import com.intellij.platform.uast.testFramework.env.largeProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * Computes Kotlin PSI to Uast mappings over the custom large project.
 *
 * It is recommended to clone Kotlin IDE repo with Intellij under it
 * (with `git clone --depth 1`) and specify the [testProjectPath] to it.
 * Or you can run it on the very same repo you are working from,
 * but be careful -- some *.iml files may then be updated, revert them.
 */
@TestApplication
@Disabled("Very laborious task, should be invoked manually only")
class KotlinUastMappingsAccountantOverLargeProjectTest : UastMappingsAccountantSingleTestBase {
    companion object {
        private val LOG = logger<KotlinUastMappingsAccountantOverLargeProjectTest>()
    }

    private val testProjectPath: Path
        get() = throw NotImplementedError("Must be specified manually")

    private val projectFixture = largeProjectFixture(
        projectPath = { testProjectPath },
        projectLibraries = listOf(Pair("KotlinStdlibTestArtifacts", listOf(TestKotlinArtifacts.kotlinStdlib.toFile()))),
    )

    private val sourcesToProcessLimit = 50000 // will require up to 4 hours to finish

    private val delegate by lazy(LazyThreadSafetyMode.NONE) {
        UastMappingsAccountantTest(
          sources = sourcesFromLargeProject(KotlinFileType.INSTANCE, projectFixture.get(), sourcesToProcessLimit, LOG).asIterable(),
          storeResultsTo = testProjectPath,
          resultsNamePrefix = "FULL-kotlin-mappings",
          psiClassPrinter = PsiClassToString.asIs,
          doInParallel = true,
          logger = LOG
        )
    }

    @Test
    override fun `test compute all mappings and print in all variations`() {
        delegate.`test compute all mappings and print in all variations`()
    }
}
