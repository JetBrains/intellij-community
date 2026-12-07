// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring

import com.google.gson.JsonParser
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.classMembers.MemberInfoBase
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.refactoring.memberInfo.lightElementForMemberInfo
import org.jetbrains.kotlin.idea.test.KotlinLightCodeInsightFixtureTestCase
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.util.findElementsByCommentPrefix
import org.jetbrains.kotlin.psi.NotNullableUserDataProperty
import org.jetbrains.kotlin.psi.KtSuperTypeEntry
import org.junit.jupiter.api.Assertions.assertEquals
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.pathString
import kotlin.io.path.readText

abstract class AbstractMemberPullPushTest : KotlinLightCodeInsightFixtureTestCase() {
    val fixture: JavaCodeInsightTestFixture get() = myFixture

    protected fun doTest(path: String, action: (mainFile: PsiFile) -> Unit) {
        doMemberPullPushTest(fixture, path, getSuffix(), action)
    }

    protected open fun getSuffix(): String? {
        return null
    }
}

/**
 * Configures the main file [path] and its extra files `<name>.*.kt` and `<name>.*.java` in [fixture], marks the members, and runs [action].
 * Then it compares the files with their `.after` files.
 * A conflict or a refactoring error must agree with the `.messages` file, and a dialog message with the `.dialog` file.
 * When [suffix] is set, a `.messages.<suffix>` or a `.dialog.<suffix>` file replaces the file without the suffix.
 */
@ApiStatus.Internal
fun doMemberPullPushTest(fixture: JavaCodeInsightTestFixture, path: String, suffix: String?, action: (mainFile: PsiFile) -> Unit) {
    val mainFile = Path(path)
    val afterFile = Path("$path.after")
    val conflictFile = getTestFile(path, TestFileExtension.MESSAGES, suffix)
    val dialogFile = getTestFile(path, TestFileExtension.DIALOG, suffix)

    fixture.testDataPath = mainFile.parent.pathString

    val mainFileName = mainFile.name
    val mainFileBaseName = mainFile.nameWithoutExtension
    val extraFiles = mainFile.parent.listDirectoryEntries().filter { file ->
        val name = file.name
        name != mainFileName && name.startsWith("$mainFileBaseName.") && (name.endsWith(".kt") || name.endsWith(".java"))
    }
    val extraFilesToPsi = extraFiles.associateBy { fixture.configureByFile(it.name) }
    val file = fixture.configureByFile(mainFileName)

    try {
        runReadAction {
            markMembersInfo(file)
            extraFilesToPsi.keys.forEach(::markMembersInfo)
        }

        val expectedDialogMessage = if (dialogFile.exists()) dialogFile.readText().trim() else null
        if (expectedDialogMessage != null) {
            TestDialogManager.setTestDialog { actualDialogMessage ->
                assertEquals(expectedDialogMessage, actualDialogMessage)
                Messages.OK
            }
        }

        action(file)

        assert(!conflictFile.exists()) { "Conflict file $conflictFile should not exist" }

        runInEdtAndWait {
            PsiDocumentManager.getInstance(fixture.project).commitAllDocuments()
        }

        KotlinTestUtils.assertEqualsToFile(afterFile, runReadAction { file.text!! })
        for ((extraPsiFile, extraFile) in extraFilesToPsi) {
            KotlinTestUtils.assertEqualsToFile(Path("${extraFile.pathString}.after"), runReadAction { extraPsiFile.text })
        }
    } catch (e: Exception) {
        val message = when (e) {
            is BaseRefactoringProcessor.ConflictsInTestsException -> e.messages.sorted().joinToString("\n")
            is CommonRefactoringUtil.RefactoringErrorHintException -> e.message!!
            else -> throw e
        }
        KotlinTestUtils.assertEqualsToFile(conflictFile, message)
    }
}

private object TestFileExtension {
    const val MESSAGES = "messages"
    const val DIALOG = "dialog"
}

private fun getTestFile(path: String, extension: String, suffix: String?): Path {
    val testFile = if (suffix != null) Path("$path.${extension}.$suffix") else null
    return testFile?.takeIf { it.exists() } ?: Path("$path.${extension}")
}

@ApiStatus.Internal
fun markMembersInfo(file: PsiFile) {
    for ((element, info) in file.findElementsByCommentPrefix("// INFO: ")) {
        val parsedInfo = JsonParser.parseString(info).asJsonObject
        element.elementInfo = ElementInfo(
            parsedInfo["checked"]?.asBoolean ?: false,
            parsedInfo["toAbstract"]?.asBoolean ?: false
        )
    }
}

internal data class ElementInfo(val checked: Boolean, val toAbstract: Boolean)

internal var PsiElement.elementInfo: ElementInfo by NotNullableUserDataProperty(Key.create("ELEMENT_INFO"), ElementInfo(false, false))

@ApiStatus.Internal
fun <T : MemberInfoBase<*>> chooseMembers(members: List<T>): List<T> {
    members.forEach {
        val memberPsi = it.member.let { member ->
            if (member is KtSuperTypeEntry) lightElementForMemberInfo(member)?.unwrapped ?: member else member
        }
        val info = memberPsi.elementInfo
        it.isChecked = info.checked
        it.isToAbstract = info.toAbstract
    }
    return members.filter { it.isChecked }
}