// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path

@TestApplication
class FirCompletionOutsideSourceRootTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun testFunctionName() {
        val tempFile = createTempFile("kt", null, "fun <caret>", Charset.defaultCharset())
        myFixture.configureFromExistingVirtualFile(tempFile)
        myFixture.completeBasic()
    }

    @Test
    fun testOverrideHandler() {
        val tempFile = createTempFile("kt", null, "interface A {fu<caret>}", Charset.defaultCharset())
        myFixture.configureFromExistingVirtualFile(tempFile)
        myFixture.completeBasic()
    }

    @Test
    fun testInFunctionBody() {
        val tempFile = createTempFile("kt", null, "fun foo() {val Str<caret>}", Charset.defaultCharset())
        myFixture.configureFromExistingVirtualFile(tempFile)
        myFixture.completeBasic()
    }

    @Test
    fun testInLambda() {
        val tempFile = createTempFile("kt", null, "fun f(): () -> Unit {  return {\"\".<caret> }}", Charset.defaultCharset())
        myFixture.configureFromExistingVirtualFile(tempFile)
        myFixture.completeBasic()
    }

    @AfterEach
    fun tearDown() {
        myFixture.project.invalidateCaches()
    }

    private fun createTempFile(ext: String, bom: ByteArray?, content: String, charset: Charset): VirtualFile {
        val file = Files.createTempFile(tempDir, "copy", ".$ext")
        Files.write(file, (bom ?: ByteArray(0)) + content.toByteArray(charset))
        return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file) ?: error("No virtual file for $file")
    }

    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}
