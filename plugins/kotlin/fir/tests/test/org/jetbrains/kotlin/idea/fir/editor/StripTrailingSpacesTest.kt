// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.editor

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.time.Duration.Companion.minutes

@TestApplication
class StripTrailingSpacesTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @BeforeEach
    fun setUp() {
        myFixture.testDataPath = IDEA_TEST_DATA_DIR.resolve("editor/stripTrailingSpaces").slashedPath
    }

    @Test
    fun testKeepTrailingSpacesInRawString(testInfo: TestInfo): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(testInfo)
    }

    suspend fun doTest(testInfo: TestInfo) {
        val testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
        myFixture.configureByFile("$testName.kt")

        val editorSettings = EditorSettingsExternalizable.getInstance()
        val stripSpaces = editorSettings.stripTrailingSpaces
        try {
            editorSettings.stripTrailingSpaces = EditorSettingsExternalizable.STRIP_TRAILING_SPACES_WHOLE
            withContext(Dispatchers.EDT) {
                val doc = myFixture.editor.document
                EditorTestUtil.performTypingAction(myFixture.editor, ' ')
                PsiDocumentManager.getInstance(myFixture.project).commitDocument(doc)
                FileDocumentManager.getInstance().saveDocument(doc)
            }
        } finally {
            editorSettings.stripTrailingSpaces = stripSpaces
        }

        myFixture.checkResultByFile("$testName.kt.after")
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST)
    }
}
