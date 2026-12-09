// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VfsUtil
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.vfilefinder.KotlinStdlibIndex
import org.jetbrains.kotlin.tools.projectWizard.BuildSystemKotlinNewProjectWizard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import kotlin.io.path.name

/**
 * Runs the tests of [AbstractK2JvmBasicCompletionTest] with a second Kotlin standard library in the module,
 * the library of the new project wizard.
 */
abstract class AbstractK2JvmBasicCompletionStdlibDuplicationTest : AbstractK2JvmBasicCompletionTest() {
    @BeforeEach
    fun addWizardStdlib() {
        val libraryRoot = TestKotlinArtifacts.kotlinStdLibProjectWizardDefault

        assertEquals(
            "${
                KotlinStdlibIndex.KOTLIN_STDLIB_NAME.shortName().asString()
            }-${BuildSystemKotlinNewProjectWizard.DEFAULT_KOTLIN_VERSION}.jar",
            libraryRoot.name
        )

        ModuleRootModificationUtil.addModuleLibrary(
            /* module = */ myFixture.module,
            /* classesRootUrl = */ VfsUtil.getUrlForLibraryRoot(libraryRoot),
        )
    }
}
