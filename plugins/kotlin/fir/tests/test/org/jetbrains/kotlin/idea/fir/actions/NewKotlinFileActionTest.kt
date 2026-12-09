// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.actions

import com.intellij.ide.fileTemplates.impl.CustomFileTemplate
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.actions.createKotlinFileFromTemplate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class NewKotlinFileActionTest {
    private val myFixture by sharedCodeInsightFixture(projectFixture)

    private val testTemplate = CustomFileTemplate("test template", "kt").apply {
        text = """
        #if (${'$'}{PACKAGE_NAME} && ${'$'}{PACKAGE_NAME} != "")package ${'$'}{PACKAGE_NAME}
        
        #end
        class ${'$'}{NAME}
    """.trimIndent()
    }

    @Test
    fun testClassName(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        userInput = "MyClass",
        expectedDirPath = "",
        expectedFileName = "MyClass.kt",
        expectedPackage = "",
        expectedClassName = "MyClass"
    )
    }

    @Test
    fun testClassNameAndExtension(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        userInput = "Foo.kt",
        expectedDirPath = "",
        expectedFileName = "Foo.kt",
        expectedPackage = "",
        expectedClassName = "Foo"
    )
    }

    @Test
    fun testPackageAndClassName(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        userInput = "com.my.MyBar",
        expectedDirPath = "/com/my",
        expectedFileName = "MyBar.kt",
        expectedPackage = "com.my",
        expectedClassName = "MyBar"
    )
    }

    @Test
    fun testClassNameAndSuffix(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        userInput = "MyClass.suffix",
        expectedDirPath = "",
        expectedFileName = "MyClass.suffix.kt",
        expectedPackage = "",
        expectedClassName = "MyClass"
    )
    }

    @Test
    fun testPackageAndClassNameAndSuffix(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        userInput = "com.my.MyClass.suffix",
        expectedDirPath = "/com/my",
        expectedFileName = "MyClass.suffix.kt",
        expectedPackage = "com.my",
        expectedClassName = "MyClass"
    )
    }

    @Test
    fun testPackageAndClassNameAndSuffixAndExtension(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        userInput = "com.my.MyClass.suffix.kt",
        expectedDirPath = "/com/my",
        expectedFileName = "MyClass.suffix.kt",
        expectedPackage = "com.my",
        expectedClassName = "MyClass"
    )
    }

    @Test
    fun testPathAndClassName(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        userInput = "com/my/MyClass",
        expectedDirPath = "/com/my",
        expectedFileName = "MyClass.kt",
        expectedPackage = "com.my",
        expectedClassName = "MyClass"
    )
    }

    @Test
    fun testPathAndClassNameAndSuffixAndExtension(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        userInput = "com/my/MyClass.suffix.kt",
        expectedDirPath = "/com/my",
        expectedFileName = "MyClass.suffix.kt",
        expectedPackage = "com.my",
        expectedClassName = "MyClass"
    )
    }

    @Test
    fun testUppercasePackageAndClassNameAndThreeSuffixes(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        userInput = "com.my.Pack.foo.MyClass.suffix1.suffix2.suffix3",
        expectedDirPath = "/com/my/Pack/foo",
        expectedFileName = "MyClass.suffix1.suffix2.suffix3.kt",
        expectedPackage = "com.my.Pack.foo",
        expectedClassName = "MyClass"
    )
    }

    @Test
    fun testUppercasePackageAndLowercaseClassNameWhenDirExists(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        userInput = "com.My.Package.bar.myclass",
        existentPath = "/com/My/Package",
        expectedDirPath = "/com/My/Package/bar",
        expectedFileName = "myclass.kt",
        expectedPackage = "com.My.Package.bar",
        expectedClassName = "myclass"
    )
    }

    @Test
    fun testUppercasePackageAndClassNameAndSuffixWhenDirExists(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        userInput = "com.My.Foo.bar.MyClass.suffix",
        existentPath = "/com/My/Package",
        expectedDirPath = "/com/My/Foo/bar",
        expectedFileName = "MyClass.suffix.kt",
        expectedPackage = "com.My.Foo.bar",
        expectedClassName = "MyClass"
    )
    }

    private suspend fun doTest(
        userInput: String,
        existentPath: String? = null,
        expectedDirPath: String,
        expectedFileName: String,
        expectedPackage: String,
        expectedClassName: String
    ) {
        if (existentPath != null) {
            withContext(Dispatchers.EDT) { myFixture.tempDirFixture.findOrCreateDir(existentPath) }
        }

        val actDir = withContext(Dispatchers.EDT) { myFixture.psiManager.findDirectory(myFixture.tempDirFixture.findOrCreateDir("."))!! }
        val file = withContext(Dispatchers.EDT) { createKotlinFileFromTemplate(userInput, testTemplate, actDir)!! }

        assertEquals(expectedDirPath, file.virtualFile.parent.path.removePrefix(actDir.virtualFile.path))
        assertEquals(expectedFileName, file.name)

        val expectedContent =
            if (expectedPackage.isNotEmpty()) {
                """
                      package $expectedPackage
                      
                      class $expectedClassName
                """.trimIndent()
            } else {
                "class $expectedClassName"
            }
        assertEquals(expectedContent, readAction { file.text })
        assertEquals("", testTemplate.fileName, "Create action should not modify predefined template")
    }

    companion object {
        private val projectFixture = sharedCodeInsightProjectFixture()
    }
}