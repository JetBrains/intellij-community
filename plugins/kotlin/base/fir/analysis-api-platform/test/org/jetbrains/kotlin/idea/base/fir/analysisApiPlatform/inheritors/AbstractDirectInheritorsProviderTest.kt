// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.inheritors

import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinDirectInheritorsProvider
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KaResolutionScopeProvider
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.idea.base.psi.classIdIfNonLocal
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.projectStructureTest.projectStructureTestFixture
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtClass

abstract class AbstractDirectInheritorsProviderTest {
    private val fixture by projectStructureTestFixture(
        projectFixture,
        KotlinRoot.DIR.resolve("base").resolve("fir").resolve("analysis-api-platform").resolve("testData").resolve("directInheritors"),
        InheritorsProviderTestProjectStructureParser,
    )

    /**
     * Runs the test of the test data directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path -> fixture.doTest(path) { fixture.checkInheritors(it, ::resolveInheritors) } }, javaClass, testDataFilePath)
    }

    private fun resolveInheritors(targetClass: KtClass, useSiteModule: KaModule): List<ClassId> =
        KotlinDirectInheritorsProvider.getInstance(fixture.project)
            .getDirectKotlinInheritors(targetClass, KaResolutionScopeProvider.getInstance(useSiteModule.project).getResolutionScope(useSiteModule))
            .mapNotNull { it.classIdIfNonLocal }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
