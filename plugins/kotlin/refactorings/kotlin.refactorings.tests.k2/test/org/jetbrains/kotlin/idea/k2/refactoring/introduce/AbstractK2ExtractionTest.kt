// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.refactoring.util.DocCommentPolicy
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.refactoring.checkConflictsInteractively
import org.jetbrains.kotlin.idea.refactoring.chooseMembers
import org.jetbrains.kotlin.idea.refactoring.introduce.ExtractionRefactoring
import org.jetbrains.kotlin.idea.refactoring.introduce.doExtractionTest
import org.jetbrains.kotlin.idea.refactoring.introduce.extractClass.ExtractSuperInfo
import org.jetbrains.kotlin.idea.refactoring.introduce.extractClass.KotlinExtractSuperConflictSearcher
import org.jetbrains.kotlin.idea.refactoring.introduce.extractClass.KotlinExtractSuperRefactoring
import org.jetbrains.kotlin.idea.refactoring.markMembersInfo
import org.jetbrains.kotlin.idea.refactoring.memberInfo.extractClassMembers
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.util.findElementByCommentPrefix
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

abstract class AbstractK2ExtractionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with [doExtractSuperclassTest] or [doExtractInterfaceTest].
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doExtractSuperclassTest(path: String) {
        doExtractSuperTest(fixture, path, DESCRIPTOR.sdk, isInterface = false)
    }

    protected fun doExtractInterfaceTest(path: String) {
        doExtractSuperTest(fixture, path, DESCRIPTOR.sdk, isInterface = true)
    }

    companion object {
        private val DESCRIPTOR = JavaLightProjectDescriptors.JAVA_LATEST
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

/**
 * Extracts a superclass or an interface from the class at the caret in the main file [path], and compares the result with the expected files.
 * The `// INFO:` directives of the files in the directory mark the members. The `// NAME:` directive names the new class.
 */
@OptIn(KaAllowAnalysisOnEdt::class)
private fun doExtractSuperTest(fixture: JavaCodeInsightTestFixture, path: String, sdk: Sdk?, isInterface: Boolean) {
    doExtractionTest(fixture, path, sdk, checkAdditionalAfterdata = true) { file ->
        val editor = fixture.editor
        runReadAction {
            // Members may be declared in extra files as well (e.g. a super interface declared in Java),
            // so their "// INFO:" directives have to be picked up too.
            file.containingDirectory?.files?.forEach(::markMembersInfo) ?: markMembersInfo(file)
        }

        val targetParent = runReadAction { file.findElementByCommentPrefix("// SIBLING:")?.parent ?: file.parent!! }
        val fileText = runReadAction { file.text }
        val className = InTextDirectivesUtils.stringWithDirective(fileText, "NAME")
        val targetFileName = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// TARGET_FILE_NAME:")
            ?: "$className.${KotlinFileType.EXTENSION}"
        val originalClass = runReadAction { file.findElementAt(editor.caretModel.offset)?.getStrictParentOfType<KtClassOrObject>()!! }

        ExtractionRefactoring {
            val memberInfos = allowAnalysisOnEdt { chooseMembers(extractClassMembers(originalClass)) }
            val conflicts = KotlinExtractSuperConflictSearcher.getInstance().collectConflicts(
                originalClass,
                memberInfos,
                targetParent,
                className,
                isInterface,
            )
            fixture.project.checkConflictsInteractively(conflicts) {
                val extractInfo = ExtractSuperInfo(
                    originalClass,
                    memberInfos,
                    targetParent,
                    targetFileName,
                    className,
                    isInterface,
                    DocCommentPolicy(DocCommentPolicy.ASIS)
                )
                KotlinExtractSuperRefactoring.getInstance().performRefactoring(extractInfo)
            }
        }
    }
}
