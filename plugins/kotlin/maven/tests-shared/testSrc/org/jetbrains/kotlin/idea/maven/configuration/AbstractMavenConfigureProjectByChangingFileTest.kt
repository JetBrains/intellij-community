// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.maven.configuration

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.idea.maven.model.MavenConstants
import org.jetbrains.kotlin.idea.base.test.AndroidStudioTestUtils
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.kotlin.idea.configuration.NotificationMessageCollector
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.plugins.groovy.GroovyFileType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.BeforeEach
import java.io.File

/**
 * The base of the generated tests that configure Kotlin in a Maven project by a change of the `pom.xml` file.
 * The generated `@Test` methods call [runTest].
 *
 * The module of a test has the mock JDK 9 when the `pom.xml` file of the test sets `<target>9</target>`, and the mock JDK 1.8 otherwise.
 *
 * The test copies its test data to the `temp:///src` directory, and adds that directory to the module as a content root and a source root.
 * The JUnit 3 base had its source root there. The configurator looks for `src/main/kotlin` and `src/test/kotlin` on the disk,
 * so the expected files show no such directory.
 */
abstract class AbstractMavenConfigureProjectByChangingFileTest {
    private val myFixture by kotlinLightCodeInsightFixture(
        projectFixture,
        defaultDescriptor = JDK_8_DESCRIPTOR,
        descriptorForMainFile = { testDataDirectory ->
            if (File(testDataDirectory, MavenConstants.POM_XML).readText().contains("<target>9</target>")) JDK_9_DESCRIPTOR
            else JDK_8_DESCRIPTOR
        },
    )
    private var tempSourceRoot: VirtualFile? = null

    @BeforeEach
    fun setUp(): Unit = timeoutRunBlocking {
        assumeFalse(AndroidStudioTestUtils.skipIncompatibleTestAgainstAndroidStudio())
        withContext(Dispatchers.EDT) {
            edtWriteAction {
                FileTypeManager.getInstance().associateExtension(GroovyFileType.GROOVY_FILE_TYPE, "gradle")
            }
            IdeaTestUtil.setProjectLanguageLevel(myFixture.project, LanguageLevel.HIGHEST, myFixture.testRootDisposable)
        }
    }

    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTestWithMaven(it) }, javaClass, testDataFilePath)
    }

    private fun doTestWithMaven(path: String): Unit = timeoutRunBlocking {
        val testDataDirectory = File(path)
        val beforeFile = MavenConstants.POM_XML
        val afterFile = beforeFile.replace("pom", "pom_after")

        val sourceRoot = copyAllFiles(testDataDirectory)
        val file = withContext(Dispatchers.EDT) {
            myFixture.configureFromExistingVirtualFile(sourceRoot.findChild(beforeFile)!!)
            myFixture.file
        }
        val fileText = readAction { file.text }

        val rawVersion = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// VERSION:")
        assertNotNull(rawVersion, "Directive with configured Kotlin version ('//VERSION: ') should be specified")
        val version = IdeKotlinVersion.get(rawVersion!!)

        val collector = NotificationMessageCollector.create(myFixture.project)

        addSourceRoots(fileText, sourceRoot, file.virtualFile)

        val module = myFixture.module
        withContext(Dispatchers.EDT) {
            WriteCommandAction.runWriteCommandAction(module.project) {
                KotlinJavaMavenConfigurator().configureModule(module, file, version, collector)
            }
        }

        collector.showNotification()

        KotlinTestUtils.assertEqualsToFile(File(testDataDirectory, afterFile), readAction { file.text })
    }

    @AfterEach
    fun removeSourceRoot(): Unit = timeoutRunBlocking {
        val sourceRoot = tempSourceRoot ?: return@timeoutRunBlocking
        tempSourceRoot = null
        withContext(Dispatchers.EDT) {
            PsiTestUtil.removeContentEntry(myFixture.module, sourceRoot)
            edtWriteAction {
                sourceRoot.delete(this@AbstractMavenConfigureProjectByChangingFileTest)
            }
        }
    }

    private suspend fun copyAllFiles(testDataDirectory: File): VirtualFile {
        val from = withContext(Dispatchers.IO) {
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(testDataDirectory.toPath())!!
        }
        val sourceRoot = edtWriteAction {
            val fsRoot = VirtualFileManager.getInstance().findFileByUrl("temp:///")!!
            val root = fsRoot.findChild("src") ?: fsRoot.createChildDirectory(this, "src")
            VfsUtil.copyDirectory(this, from, root, null)
            root
        }
        tempSourceRoot = sourceRoot
        withContext(Dispatchers.EDT) {
            PsiTestUtil.addContentRoot(myFixture.module, sourceRoot)
            PsiTestUtil.addSourceRoot(myFixture.module, sourceRoot)
        }
        return sourceRoot
    }

    private suspend fun addSourceRoots(fileText: String, sourceRoot: VirtualFile, file: VirtualFile) {
        val module = myFixture.module
        edtWriteAction {
            val sourceDirs = InTextDirectivesUtils.findArrayWithPrefixes(fileText, "// SOURCE_ROOTS:")
            for (sourceDir in sourceDirs) {
                val parent = file.parent
                val vDir = VfsUtil.findRelativeFile(sourceRoot, *sourceDir.split("/").toTypedArray())
                           ?: VfsUtil.findRelativeFile(parent, *sourceDir.split("/").toTypedArray())
                           ?: VfsUtil.createDirectoryIfMissing(sourceRoot, sourceDir)
                if (vDir != null) {
                    PsiTestUtil.addSourceRoot(module, vDir)
                }
            }
        }
    }

    private class MockJdkProjectDescriptor(private val sdk: () -> Sdk) : LightProjectDescriptor() {
        override fun getModuleTypeId(): String = JavaModuleType.JAVA_MODULE_ENTITY_TYPE_ID_NAME

        override fun getSdk(): Sdk = sdk()
    }

    companion object {
        private val JDK_8_DESCRIPTOR: LightProjectDescriptor = MockJdkProjectDescriptor { IdeaTestUtil.getMockJdk18() }
        private val JDK_9_DESCRIPTOR: LightProjectDescriptor = MockJdkProjectDescriptor { IdeaTestUtil.getMockJdk9() }
        private val projectFixture = kotlinProjectFixture(JDK_8_DESCRIPTOR)
    }
}
