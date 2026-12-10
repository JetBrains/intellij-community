// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.inheritors

import com.google.gson.JsonObject
import com.intellij.openapi.application.readAction
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.idea.base.projectStructure.getKaModule
import org.jetbrains.kotlin.idea.base.util.getAsJsonObjectList
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.findSourceKtFile
import org.jetbrains.kotlin.idea.test.projectStructureTest.ProjectStructureTestFixture
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectLibrary
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectModule
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectStructure
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectStructureParser
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtClass
import kotlin.io.path.Path

/**
 * Checks the inheritors of each target of the project structure of [testDirectory] against the expected file of the target.
 * [resolveInheritors] resolves the inheritors of the target class. It runs in a read action.
 */
internal fun ProjectStructureTestFixture<InheritorsProviderTestProjectStructure>.checkInheritors(
    testDirectory: String,
    resolveInheritors: (targetClass: KtClass, useSiteModule: KaModule) -> List<ClassId>,
) {
    testProjectStructure.targets.forEach { checkTargetFile(it, testDirectory, resolveInheritors) }
}

private fun ProjectStructureTestFixture<InheritorsProviderTestProjectStructure>.checkTargetFile(
    testTarget: InheritorsProviderTestTarget,
    testDirectory: String,
    resolveInheritors: (targetClass: KtClass, useSiteModule: KaModule) -> List<ClassId>,
) {
    val module = modulesByName[testTarget.moduleName] ?: error("The target module `${testTarget.moduleName}` does not exist.")
    val ktFile = module.findSourceKtFile(testTarget.filePath)
    val caretPosition = getCaretPosition(ktFile)

    val actualInheritors = runBlockingMaybeCancellable {
        readAction {
            val kaModule = ktFile.getKaModule(project, useSiteModule = null)
            val targetClass = ktFile.findReferenceAt(caretPosition)?.resolve() as? KtClass
                ?: error("Expected a `${KtClass::class.simpleName}` reference at the caret position.")

            resolveInheritors(targetClass, kaModule).sortedBy { it.toString() }
        }
    }

    val expectedFile = Path(testDirectory, testTarget.moduleName, testTarget.filePath.removeSuffix(".kt") + ".txt")
    val renderedInheritors = actualInheritors.joinToString("\n")
    KotlinTestUtils.assertEqualsToFile(expectedFile, renderedInheritors)
}

data class InheritorsProviderTestProjectStructure(
    override val libraries: List<TestProjectLibrary>,
    override val modules: List<TestProjectModule>,
    val targets: List<InheritorsProviderTestTarget>,
) : TestProjectStructure

/**
 * The test target file identified by [moduleName] and [filePath] must contain a top-level property `target`. The test checks the inheritors
 * of that property's type.
 */
data class InheritorsProviderTestTarget(
    val moduleName: String,
    val filePath: String,
)

object InheritorsProviderTestProjectStructureParser : TestProjectStructureParser<InheritorsProviderTestProjectStructure> {
    override fun parse(
        libraries: List<TestProjectLibrary>,
        modules: List<TestProjectModule>,
        json: JsonObject,
    ): InheritorsProviderTestProjectStructure {
        val targetObjects = json.getAsJsonObjectList("targets") ?: error("Expected at least one target.")
        val targets = targetObjects.map { jsonObject ->
            InheritorsProviderTestTarget(
                moduleName = jsonObject.getString("module"),
                filePath = jsonObject.getString("file"),
            )
        }

        return InheritorsProviderTestProjectStructure(libraries, modules, targets)
    }
}
