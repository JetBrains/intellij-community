// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.highlighter

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.test.KotlinCompilerStandalone
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test
import java.io.File

@TestRoot("idea/tests")
@TestMetadata("testData/highlightingWithDependentLibraries")
@TestApplication
class HighlightingWithDependentLibrariesTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    @Test
    fun testHighlightingWithDependentLibraries() {
        myFixture.configureByFile("module/usingLibs.kt")
        myFixture.checkHighlighting(false, false, false)
    }

    companion object {
        private val testDataDirectory: File
            get() = File(TestMetadataUtil.getTestDataPath(HighlightingWithDependentLibrariesTest::class.java))

        private val descriptor = object : KotlinLightProjectDescriptor() {
            override fun configureModule(module: Module, model: ModifiableRootModel) {
                val compiledJar1 = KotlinCompilerStandalone(
                    listOf(File(testDataDirectory, "lib1")),
                    options = listOf("-Xabi-stability=stable")
                ).compile()
                val compiledJar2 = KotlinCompilerStandalone(
                    listOf(File(testDataDirectory, "lib2")),
                    options = listOf("-Xabi-stability=stable"),
                    classpath = listOf(compiledJar1)
                ).compile()

                model.addLibraryEntry(createLibrary(module.project, compiledJar1, "baseLibrary"))
                model.addLibraryEntry(createLibrary(module.project, compiledJar2, "dependentLibrary"))
            }

            private fun createLibrary(project: Project, jarFile: File, name: String): Library {
                val library = LibraryTablesRegistrar.getInstance()!!.getLibraryTable(project).createLibrary(name)
                val model = library.modifiableModel
                model.addRoot(VfsUtil.getUrlForLibraryRoot(jarFile), OrderRootType.CLASSES)
                model.commit()
                return library
            }
        }

        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}
