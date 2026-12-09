// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.resolve

import com.intellij.psi.augment.PsiAugmentProvider
import com.intellij.testFramework.ExtensionTestUtil
import de.plushnikov.intellij.plugin.provider.LombokAugmentProvider
import org.jetbrains.kotlin.idea.resolve.CompilerPluginConfiguration
import org.jetbrains.kotlin.idea.resolve.doReferenceResolveWithCompilerPluginInSourceTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.BeforeEach
import java.io.File

/**
 * Runs the tests of [doReferenceResolveWithCompilerPluginInSourceTest] with the Lombok compiler plugin,
 * without the [LombokAugmentProvider] of the IDE plugin.
 */
abstract class AbstractLombokReferenceResolveWithCompilerPluginWithoutIdePluginTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @BeforeEach
    fun maskLombokAugmentProvider() {
        // The IDE provider generates Java PSI members that can hide failures in compiler plugin reference resolution.
        // Mask only this provider to keep the Lombok plugin and its index loaded. The test disposable restores it.
        val point = PsiAugmentProvider.EP_NAME
        ExtensionTestUtil.maskExtensions(
            point,
            point.extensionList.filterNot { it is LombokAugmentProvider },
            myFixture.testRootDisposable,
        )
    }

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({
            doReferenceResolveWithCompilerPluginInSourceTest(myFixture, File(it), listOf(LOMBOK_COMPILER_PLUGIN))
        }, javaClass, testDataFilePath)
    }

    private companion object {
        val LOMBOK_COMPILER_PLUGIN = CompilerPluginConfiguration(
            name = "LOMBOK",
            registrarClassName = "org.jetbrains.kotlin.lombok.LombokComponentRegistrar",
            libraryCoordinates = "org.projectlombok:lombok:1.18.26",
        )
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithStdlibJdk8()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
