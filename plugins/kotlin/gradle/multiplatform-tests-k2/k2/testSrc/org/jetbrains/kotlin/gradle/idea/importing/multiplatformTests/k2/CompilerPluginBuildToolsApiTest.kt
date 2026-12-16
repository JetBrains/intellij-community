// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.cli.common.arguments.CommonCompilerArguments
import org.jetbrains.kotlin.config.IKotlinFacetSettings
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.facets.KotlinFacetSettingsChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.hooks.KotlinMppTestHooks
import org.jetbrains.kotlin.idea.codeInsight.gradle.GradleKotlinTestUtils.setupRemoteRepositoriesForJps
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Test


@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("compilerPluginsBuildToolsApi")
@K2TestApplication
@KmpParametrizedClass
class CompilerPluginBuildToolsApiTest(val versions: KmpVersions) : KotlinMppImportingTestSuite {
    /**
     * The Build Tools API runner compiles with the embeddable compiler, so the facet keeps the jars
     * as Gradle resolved them: the substitution of KTIJ-38888 must not run.
     */
    private val mpp: KotlinMppImportingTestFixture by kotlinMppImportingFixture(versions) {
        onlyCheckers(KotlinFacetSettingsChecker, KotlinMppTestHooks)
        onlyFacetFields(IKotlinFacetSettings::compilerArguments)
        onlyCompilerArguments(CommonCompilerArguments::pluginClasspaths)
        runBeforeTestExecution {
            setupRemoteRepositoriesForJps(testProject)
            mpp.importing.currentExternalProjectSettings.delegatedBuild = false
            Registry.get("kotlin.jps.use.build.tools.api").setValue(true, mpp.testRootDisposable)
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.5.20-dev-100+")
    fun testCompilerPluginsJvmWithBuildToolsApi() {
        mpp.doTest()
    }
}
