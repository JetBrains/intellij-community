// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.ide.util.EditorHelper
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import org.jetbrains.kotlin.analysis.api.projectStructure.KaLibraryModule
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.LibraryKindsChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.ReferenceTargetChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.ReferenceTargetCheckerDsl
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.highlighting.HighlightingChecker
import org.jetbrains.kotlin.idea.base.projectStructure.getKaModule
import org.jetbrains.kotlin.idea.base.projectStructure.getKotlinLibraries
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertIs

/**
 * Can be used to cover regressions that require full import or can't be checked by light tests for infrastructural reasons.
 * Please prefer the light tests for regressions whenever possible.
 *
 * @see: [org.jetbrains.kotlin.idea.test.KotlinLightMultiplatformCodeInsightFixtureTestCase]
 */
@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/k2/custom")
@K2TestApplication
@KmpParametrizedClass
class K2MppRegressionTests(val versions: KmpVersions) : KotlinMppImportingTestSuite, ReferenceTargetCheckerDsl {
    private val mpp by kotlinMppImportingFixture(versions)

    /**
     * Issue: KTIJ-30257
     *
     * Check that analyzing decompiled .knm declarations with the `@ObjCMethod` annotation doesn't trigger exceptions.
     * The referenced declaration is `platform.UIKit.UIApplicationMeta#new` from the UIKit library of the K/N distribution.
     */
    @Test
    fun testObjCMethodNoExceptionsInDecompiledFiles() {
        mpp.doTest {
            onlyCheckers(HighlightingChecker, ReferenceTargetChecker)
            checkReference { referencedDeclaration ->
                val kaModule = referencedDeclaration.getKaModule(mpp.project, useSiteModule = null)
                assertIs<KaLibraryModule>(kaModule)
                assertTrue(
                    kaModule.getKotlinLibraries(mpp.project).isNotEmpty(),
                    "A `KaLibrary` containing CInterop definitions should be a KLib-based one but was ${kaModule}",
                )
                val file = referencedDeclaration.containingKtFile
                val psiFile = file.virtualFile.toPsiFile(mpp.project)!!
                val editor = EditorHelper.openInEditor(file)
                Runnable {
                    CodeInsightTestFixtureImpl.instantiateAndRun(
                        psiFile, editor,
                        /* toIgnore = */ intArrayOf(),
                        /* canChangeDocument = */ false,
                    )
                }
            }
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.0+", gradleVersion = "7.6.3+")
    fun testComposeApp() {
        mpp.doTest {
            onlyCheckers(LibraryKindsChecker)
        }
    }

    /**
     * Relevant tickets: 
     * - KTIJ-35244 for K2 Mode
     * - KTIJ-29619 for K1 Mode
     */
    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20-RC2+")
    fun testKTIJ29619KotlinJvmWithTestFixtures() {
        mpp.doTest {
            onlyCheckers(HighlightingChecker)
            hideLineMarkers = true
        }
    }
}
