// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.projectStructure

import com.intellij.openapi.application.runReadActionBlocking
import org.jetbrains.kotlin.idea.artifacts.KotlinNativeVersion
import org.jetbrains.kotlin.idea.test.KotlinMultiPlatformProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.kotlinLightMultiplatformCodeInsightFixture
import java.lang.reflect.Method
import java.nio.file.Paths
import kotlin.io.path.div
import kotlin.io.path.readLines

/**
 * The base of the generated KMP project structure tests. Each test gets the light multiplatform project of the platforms in its
 * `platforms.txt`.
 */
abstract class AbstractKMPProjectStructureTest {
    private val myFixture by kotlinLightMultiplatformCodeInsightFixture(::projectDescriptor)

    /**
     * Runs the test of the test data directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(testDataPath: String) {
        val testDataPath = Paths.get(testDataPath)
        val (txt, mermaid) = runReadActionBlocking {
            val allModules = myFixture.project.getAllKaModules()
            KaModuleStructureTxtRenderer.render(allModules) to KaModuleStructureMermaidRenderer.render(allModules)
        }

        KotlinTestUtils.assertEqualsToFile(testDataPath / "kaModules.txt", sanitizeText(txt))
        KotlinTestUtils.assertEqualsToFile(testDataPath / "kaModules.mmd", sanitizeText(mermaid))
    }

    private fun sanitizeText(text: String): String {
        return text.replace(KotlinNativeVersion.resolvedKotlinGradlePluginVersion, "<kgp_version>")
    }
}

private fun projectDescriptor(testClass: Class<*>, testMethod: Method): KotlinMultiPlatformProjectDescriptor {
    val testDataFile = Paths.get(
        TestMetadataUtil.getTestDataPath(testClass),
        KotlinTestUtils.getTestDataFileName(testClass, testMethod.name),
        "platforms.txt"
    )
    val platformDescriptors = testDataFile.readLines()
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .map { KotlinMultiPlatformProjectDescriptor.PlatformDescriptor.valueOf(it) }
    return KotlinMultiPlatformProjectDescriptor(platformDescriptors)
}
