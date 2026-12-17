// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommandExecutor
import com.intellij.modcommand.ModCommandQuickFix
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.codeInsight.inspections.ImplicitInlineValueClassMigrationInspection
import org.jetbrains.kotlin.idea.multiplatform.setupMppProjectFromDirStructure
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.allKotlinFiles
import org.jetbrains.kotlin.idea.test.findFileWithCaret
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Applies the fix of [ImplicitInlineValueClassMigrationInspection] as the inspection results view of a batch run does.
 * That view calls the fix on the EDT, where analysis is not allowed.
 */
@TestApplication
@TestRoot("code-insight/inspections-k2/tests")
@TestDataPath("\$PROJECT_ROOT/community/plugins/kotlin/code-insight/inspections-k2/tests")
@TestMetadata("../../../idea/tests/testData/multiModuleQuickFix/inlineValueClass")
class ImplicitInlineValueClassMigrationBatchFixTest {
    private val fixture by kotlinMultiModuleTestFixture(
        projectFixture,
        File(TestMetadataUtil.getTestDataPath(javaClass)).slashedPath,
        testProjectJdk = { IdeaTestUtil.getMockJdk18() },
    )

    @Test
    fun testFixOnEdtChangesExpectAndActual() {
        val testDataDir = File(TestMetadataUtil.getTestDataPath(javaClass), "addInlineToExpectActual")
        runInEdtAndWait { fixture.setupMppProjectFromDirStructure(testDataDir) }
        val project = fixture.project
        fixture.configureByExistingFile(runReadAction { project.findFileWithCaret() }.virtualFile)
        val file = fixture.file as KtFile

        val descriptor = ApplicationManager.getApplication().executeOnPooledThread<ProblemDescriptor> {
            runReadAction {
                val holder = ProblemsHolder(InspectionManager.getInstance(project), file, false)
                val visitor = ImplicitInlineValueClassMigrationInspection().buildVisitor(holder, false)
                file.declarations.forEach { it.accept(visitor) }
                holder.results.single()
            }
        }.get()

        runInEdtAndWait {
            val fix = descriptor.fixes!!.single() as ModCommandQuickFix
            CommandProcessor.getInstance().executeCommand(project, {
                val command = runReadAction { fix.perform(project, descriptor) }
                ModCommandExecutor.getInstance().executeInBatch(ActionContext.from(descriptor), command)
            }, null, null)
            PsiDocumentManager.getInstance(project).commitAllDocuments()
        }

        for (file in runReadAction { project.allKotlinFiles() }) {
            val afterFile = File(testDataDir, "${file.virtualFile.nameWithoutExtension}/${file.name}.after")
            KotlinTestUtils.assertEqualsToFile(afterFile, runReadAction { file.text })
        }
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
