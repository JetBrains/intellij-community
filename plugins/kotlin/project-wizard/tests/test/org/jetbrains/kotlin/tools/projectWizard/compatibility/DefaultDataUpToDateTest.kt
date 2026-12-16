// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.tools.projectWizard.compatibility

import com.intellij.openapi.application.ApplicationInfo
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
class DefaultDataUpToDateTest {
    @Test
    fun testDefaultDataUpToDate() {
        val applicationVersion = ApplicationInfo.getInstance().fullVersion

        WizardDefaultDataGeneratorSettings.getGenerators().forEach { generator ->
            val generatedOutput = generator.generateDefaultData(applicationVersion)
            val generatedFolder = KotlinRoot.DIR.resolve(generator.outputFolder)
            val existingFile = File(generatedFolder, generator.ktFileName)

            assertTrue(
                existingFile.isFile,
                "Could not find generated ${generator.ktFileName}. Please run the 'Generate Kotlin Wizard Default Data' task."
            )

            // We drop the copyright notice because we do not care for the year to be up-to-date here
            val generatedContent = generatedOutput.lines().drop(1)
            val existingContent = existingFile.readLines().drop(1)

            assertEquals(
                generatedContent,
                existingContent,
                "Generated file ${generator.ktFileName} differs from Json content and is likely outdated. Please run the 'Generate Kotlin Wizard Default Data' task."
            )
        }
    }
}