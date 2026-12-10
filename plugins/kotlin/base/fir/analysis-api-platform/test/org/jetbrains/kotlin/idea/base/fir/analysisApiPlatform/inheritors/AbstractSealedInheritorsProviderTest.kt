// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.inheritors

import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.namedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.sealedClassInheritors
import org.jetbrains.kotlin.idea.base.psi.classIdIfNonLocal
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.projectStructureTest.projectStructureTestFixture
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtClass
import org.junit.jupiter.api.Assertions.assertTrue

abstract class AbstractSealedInheritorsProviderTest {
    private val fixture by projectStructureTestFixture(
        projectFixture,
        KotlinRoot.DIR.resolve("base").resolve("fir").resolve("analysis-api-platform").resolve("testData").resolve("sealedInheritors"),
        InheritorsProviderTestProjectStructureParser,
    )

    /**
     * Runs the test of the test data directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path -> fixture.doTest(path) { fixture.checkInheritors(it, ::resolveInheritors) } }, javaClass, testDataFilePath)
    }

    private fun resolveInheritors(targetClass: KtClass, useSiteModule: KaModule): List<ClassId> {
        assertTrue(targetClass.isSealed(), "Expected the target type `${targetClass.classIdIfNonLocal}` to be sealed.")

        return analyze(useSiteModule) {
            val classSymbol = targetClass.namedClassSymbol
                ?: error("Expected the target class `${targetClass.classIdIfNonLocal}` to have a named class or object symbol.")

            classSymbol.sealedClassInheritors.map { it.classId ?: error("Sealed class inheritors should not be local.") }
        }
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
