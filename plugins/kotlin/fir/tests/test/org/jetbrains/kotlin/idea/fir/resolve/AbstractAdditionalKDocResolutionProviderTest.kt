// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.resolve

import com.intellij.openapi.application.ApplicationManager
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.KaSpiExtensionPoint
import org.jetbrains.kotlin.analysis.api.symbols.KaAdditionalKDocResolutionProvider
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.resolve.KotlinReferenceResolveTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.io.File

/**
 * Runs the reference resolve tests of [KotlinReferenceResolveTester] for KDoc references with a test [KaAdditionalKDocResolutionProvider].
 */
abstract class AbstractAdditionalKDocResolutionProviderTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = FIR_REFERENCE_RESOLVE_PROJECT_DESCRIPTOR)

    private object AdditionalKDocResolutionProviderForTest: KaAdditionalKDocResolutionProvider {
        /**
         * This function returns symbols whose name is the same as `fqName.shortName().asString()` among declarations
         * in the file where [contextElement] is located. Note that the symbols does not have FqNames that matches
         * FqName of [contextElement]. Therefore, this can show AdditionalKDocResolutionProvider works as we intended.
         */
        @KaSpiExtensionPoint
        override fun resolveKdocFqName(
            analysisSession: KaSession,
            fqName: FqName,
            contextElement: KtElement
        ): Collection<KaSymbol> {
            context(analysisSession) {
                return contextElement.containingKtFile.declarations
                    .filter { it.name == fqName.shortName().asString() }
                    .map { it.symbol }
            }
        }
    }

    @BeforeEach
    fun registerKDocResolutionProvider() {
        ApplicationManager.getApplication().extensionArea.getExtensionPoint<KaAdditionalKDocResolutionProvider>("org.jetbrains.kotlin.kaAdditionalKDocResolutionProvider")
            .registerExtension(AdditionalKDocResolutionProviderForTest, myFixture.testRootDisposable)
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ KotlinReferenceResolveTester(myFixture).doTest(File(it)) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    private companion object {
        val projectFixture = kotlinProjectFixture(FIR_REFERENCE_RESOLVE_PROJECT_DESCRIPTOR)
    }
}
