// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.index

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Path
import kotlin.io.path.exists

@TestRoot("idea/tests")
@TestMetadata("testData/index")
@TestApplication
class IndexKotlinTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = { mainFile -> libraryDescriptor(mainFile) })

    @TestMetadata("brokenClass")
    @Test
    fun testBrokenClass() {
        myFixture.createFile("1.kt", "fun foo() = Unit")
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()

        private fun libraryDescriptor(mainFile: File): LightProjectDescriptor = object : KotlinLightProjectDescriptor() {
            override fun configureModule(module: Module, model: ModifiableRootModel) {
                createLibrary(module.project, "lib")?.let(model::addLibraryEntry)
            }

            private fun createLibrary(project: Project, name: String): Library? {
                val path = mainFile.toPath().resolve("lib").takeIf(Path::exists) ?: return null
                val library = LibraryTablesRegistrar.getInstance()!!.getLibraryTable(project).createLibrary(name)
                val model = library.modifiableModel
                model.addRoot(VfsUtil.getUrlForLibraryRoot(path), OrderRootType.CLASSES)
                model.commit()
                return library
            }
        }
    }
}
