// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.move

import com.google.gson.JsonObject
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiMember
import com.intellij.refactoring.move.moveInner.MoveInnerProcessor
import com.intellij.refactoring.move.moveMembers.MockMoveMembersOptions
import com.intellij.refactoring.move.moveMembers.MoveMembersProcessor
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.base.util.getNullableString
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.base.util.projectScope
import org.jetbrains.kotlin.idea.core.util.toPsiDirectory
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveOperationDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveSourceDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveTargetDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.K2MoveDeclarationsRefactoringProcessor
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.sourceRoot
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType

/**
 * Runs the move test data with [K2MoveNestedRefactoringAction]. See [doK2MoveTest] for the configuration.
 */
abstract class AbstractK2MoveNestedTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doK2MoveTest(fixture, it, K2MoveNestedRefactoringAction) }, javaClass, testDataFilePath)
    }

    companion object {
        private val DESCRIPTOR = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

internal object K2MoveNestedRefactoringAction : KotlinMoveRefactoringAction {
    @OptIn(KaAllowAnalysisOnEdt::class)
    override fun runRefactoring(rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject) {
        val project = mainFile.project
        val type = config.getString("type")
        when (type) {
            "MOVE_KOTLIN_NESTED_CLASS", "MOVE_KOTLIN_NESTED_DECLARATION" -> {
                val project = mainFile.project
                val moveOperationDescriptor = runReadAction {
                    val elementsToMove = elementsAtCaret.map { it.getNonStrictParentOfType<KtNamedDeclaration>()!! }
                    val fileName = (elementsToMove.first().name!!) + ".kt"
                    val targetClassName = config.getNullableString("targetClass")
                    val targetCompanionBlock = config.get("targetCompanionBlock")?.asBoolean == true
                    val targetPackageFqName = config.getNullableString("targetPackage")?.let {
                        FqName(it)
                    } ?: (mainFile as KtFile).packageFqName
                    val targetDir = mainFile.sourceRoot?.toPsiDirectory(project)!!
                    val dirStructureMatchesPkg = mainFile.sourceRoot != mainFile.virtualFile.parent
                    val target = if (targetClassName != null) {
                        val targetClass = KotlinFullClassNameIndex[targetClassName, project, project.projectScope()].first()
                        if (targetCompanionBlock) {
                            K2MoveTargetDescriptor.CompanionBlock(targetClass as KtClass)
                        } else {
                            K2MoveTargetDescriptor.ClassOrObject(targetClass)
                        }
                    } else {
                        K2MoveTargetDescriptor.File(fileName, targetPackageFqName, targetDir)
                    }
                    val moveDescriptor = K2MoveDescriptor.Declarations(
                        project,
                        source = K2MoveSourceDescriptor.ElementSource(elementsToMove),
                        target = target,
                    )
                    allowAnalysisOnEdt {
                        K2MoveOperationDescriptor.Declarations(
                            project = project,
                            moveDescriptors = listOf(moveDescriptor),
                            searchForText = config.searchForText(),
                            searchInComments = config.searchInComments(),
                            searchReferences = config.searchReferences(),
                            dirStructureMatchesPkg = dirStructureMatchesPkg
                        )
                    }
                }
                runInEdtAndWait { K2MoveDeclarationsRefactoringProcessor(moveOperationDescriptor).run() }
            }
            "MOVE_MEMBERS" -> {
                val members = runReadAction { elementsAtCaret.map { it.getNonStrictParentOfType<PsiMember>()!! } }
                val targetClassName = config.getString("targetClass")
                val visibility = config.getNullableString("visibility")

                val options = MockMoveMembersOptions(targetClassName, members.toTypedArray())
                if (visibility != null) {
                    options.memberVisibility = visibility
                }
                runInEdtAndWait { MoveMembersProcessor(project, options).run() }
            }

            "MOVE_INNER_CLASS" -> {
                val outerInstanceParameterName = config.getNullableString("outerInstanceParameterName")
                val targetPackage = config.getString("targetPackage")
                val (classToMove, newClassName, targetDirectory) = runReadAction {
                    val classToMove = elementsAtCaret.single().getNonStrictParentOfType<PsiClass>()!!
                    Triple(
                        classToMove,
                        config.getNullableString("newClassName") ?: classToMove.name!!,
                        JavaPsiFacade.getInstance(project).findPackage(targetPackage)!!.directories[0],
                    )
                }
                runInEdtAndWait {
                    MoveInnerProcessor(
                        project,
                        classToMove,
                        newClassName,
                        outerInstanceParameterName != null,
                        outerInstanceParameterName,
                        targetDirectory
                    ).run()
                }
            }
        }
    }
}