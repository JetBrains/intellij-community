// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.resolve

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.Module
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinCompilerStandalone
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.addModuleDependency
import org.jetbrains.kotlin.idea.test.addModuleLibrary
import org.jetbrains.kotlin.idea.test.allKotlinFiles
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
class Java9MultiModuleHighlightingTest {
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, IDEA_TEST_DATA_DIR.resolve("multiModuleHighlighting/java9").slashedPath)

    private fun module(name: String): Module = fixture.module(name, false) { IdeaTestUtil.getMockJdk9() }

    // KT-85271
    fun _testSimpleModuleExportsPackage() {
        module("main").addModuleDependency(module("dependency"))
        checkHighlightingInProject()
    }

    // KT-85271
    fun _testSimpleLibraryExportsPackage() {
        val sources = listOf(File(fixture.testDataPath, fixture.getTestName(true) + "/library"))
        // -Xallow-kotlin-package to avoid "require kotlin.stdlib" in module-info.java
        val extraOptions = listOf(
            "-jdk-home", KotlinTestUtils.getCurrentProcessJdkHome().path,
            "-Xallow-kotlin-package",
            "-Xabi-stability=stable"
        )
        val libraryJar = KotlinCompilerStandalone(
            sources,
            platform = KotlinCompilerStandalone.Platform.Jvm(JvmTarget.JVM_9),
            options = extraOptions
        ).compile()

        module("main").addModuleLibrary(libraryJar, "library")
        checkHighlightingInProject()
    }

    // KT-85271
    fun _testNamedDependsOnUnnamed() {
        module("main").addModuleDependency(module("dependency"))
        checkHighlightingInProject()
    }

    @Test
    fun testUnnamedDependsOnNamed() {
        module("main").addModuleDependency(module("dependency"))
        checkHighlightingInProject()
    }

    // KT-85271
    fun _testDeclarationKinds() {
        module("main").addModuleDependency(module("dependency"))
        checkHighlightingInProject()
    }

    // KT-85271
    fun _testExportsTo() {
        val d = module("dependency")
        module("first").addModuleDependency(d)
        module("second").addModuleDependency(d)
        module("unnamed").addModuleDependency(d)
        checkHighlightingInProject()
    }

    // KT-85271
    fun _testExportedPackageIsInaccessibleWithoutRequires() {
        module("main").addModuleDependency(module("dependency"))
        checkHighlightingInProject()
    }

    // KT-85271
    fun _testTypealiasToUnexported() {
        module("main").addModuleDependency(module("dependency"))
        checkHighlightingInProject()
    }

    @Test
    fun testCyclicDependency() {
        val a = module("moduleA")
        val b = module("moduleB")
        val c = module("moduleC")
        module("main").addModuleDependency(a).addModuleDependency(b).addModuleDependency(c)
        checkHighlightingInProject()
    }

    @Test
    fun testAutomaticModuleFromManifest() {
        val d = module("dependency")
        module("automaticByManifest").addModuleDependency(d)
        checkHighlightingInProject()
    }

    @Test
    fun testJavaBaseIsIncludedByDefault() {
        module("main")
        checkHighlightingInProject()
    }

    private fun checkHighlightingInProject() {
        val files = runReadAction { fixture.project.allKotlinFiles() }
        for (file in files) {
            fixture.configureByExistingFile(file.virtualFile!!)
            fixture.doDoTest(true, false)
        }
        assertTrue(files.isNotEmpty())
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
