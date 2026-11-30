// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectWizard

import com.intellij.configurationStore.runInAllowSaveMode
import com.intellij.ide.fileTemplates.FileTemplateManager
import com.intellij.ide.fileTemplates.impl.FileTemplateManagerImpl
import com.intellij.ide.highlighter.ModuleFileType
import com.intellij.ide.util.PropertiesComponent
import com.intellij.ide.util.projectWizard.ProjectTemplateParameterFactory
import com.intellij.mock.MockProgressIndicator
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.module.BasePackageParameterFactory
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.templates.ArchivedTemplatesFactory
import com.intellij.platform.templates.LocalArchivedTemplate
import com.intellij.platform.templates.SaveProjectAsTemplateAction
import com.intellij.project.stateStore
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.SystemProperties
import com.intellij.util.io.createParentDirectories
import com.intellij.util.text.DateFormatUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.Date
import kotlin.io.path.createFile
import kotlin.time.Duration.Companion.minutes

private const val FOO_BAR_JAVA = "foo/Bar.java"
private val TEST_DATE = Date(0)

/**
 * Each test has its own project, because each test creates the same file in the content root.
 */
@TestApplication
class SaveProjectAsTemplateTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val project by projectFixture
  private val wizards by projectWizardFixture(projectFixture)

  @Test
  fun testSaveProject(): Unit = timeoutRunBlocking(5.minutes) {
    doTest(
      shouldEscape = true,
      replaceParameters = true,
      initialText = """/** No comments */

/**
 * Created by Dmitry.Avdeev on 1/22/13.
 */
package foo;
public class Bar {
}""",
      expected = """/** No comments */

/**
 * Created by ${SystemProperties.getUserName()} on ${DateFormatUtil.formatDate(TEST_DATE)}.
 */

package foo;
public class Bar {
}""")
  }

  @Test
  fun testSaveProjectUnescaped(): Unit = timeoutRunBlocking(5.minutes) {
    doTest(
      shouldEscape = false,
      replaceParameters = false,
      initialText = """/** No comments */

/**
 * Created by Dmitry.Avdeev on 1/22/13.
 */
package foo;
public class Bar {
}
    """,
      expected = """
/** No comments */

/**
 * Created by ${SystemProperties.getUserName()} on ${DateFormatUtil.formatDate(TEST_DATE)}.
 */

package foo;
public class Bar {
}""")
  }

  private suspend fun doTest(shouldEscape: Boolean, replaceParameters: Boolean, initialText: String, expected: String) {
    assertThat(project.stateStore.directoryStorePath).isNotNull()
    val root = ProjectRootManager.getInstance(project).contentRoots[0]
    val rootFile = root.toNioPath().resolve(FOO_BAR_JAVA)
    rootFile.createParentDirectories().createFile()
    val file = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(rootFile)
    withContext(Dispatchers.EDT) {
      writeIntentReadAction {
        assertThat(file).isNotNull
        WriteAction.runAndWait<Throwable> { LoadTextUtil.write(null, file!!, file, initialText, -1) }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        val basePackage = BasePackageParameterFactory().detectParameterValue(project)
        assertEquals("foo", basePackage)
      }
    }

    val zipFile = ArchivedTemplatesFactory.getTemplateFile("foo")
    runInAllowSaveMode(true) {
      SaveProjectAsTemplateAction.saveProject(project, zipFile, null, "bar", replaceParameters, MockProgressIndicator(), shouldEscape)
    }
    assertThat(zipFile.fileName.toString()).isEqualTo("foo.zip")
    assertThat(Files.size(zipFile)).isGreaterThan(0)
    val fromTemplate = wizards.createProject { step ->
      if (step is ProjectTypeStep) {
        assertTrue(step.setSelectedTemplate("foo", null))
      }
    }
    val descriptionFile = SaveProjectAsTemplateAction.getDescriptionFile(fromTemplate, LocalArchivedTemplate.DESCRIPTION_PATH)
    assertThat(descriptionFile).isNotNull
    assertThat(VfsUtilCore.loadText(descriptionFile)).isEqualTo("bar")
    val roots = ProjectRootManager.getInstance(fromTemplate).contentRoots
    val child = roots[0].findFileByRelativePath(FOO_BAR_JAVA)
    assertNotNull(child, listOf(*roots[0].children).toString())
    assertThat(VfsUtilCore.loadText(child!!).trim()).isEqualToIgnoringNewLines(expected.trim())
    assertThat(Path.of(fromTemplate.basePath!!, ".idea/workspace.xml")).isRegularFile
  }

  @BeforeEach
  fun setUp(): Unit = timeoutRunBlocking {
    wizards.removeOtherSdks()
    // the main module of the JUnit 3 base: the module file and the content root are in the project directory
    val moduleFile = project.stateStore.projectBasePath.resolve(project.name + ModuleFileType.DOT_DEFAULT_EXTENSION)
    val baseDir = PlatformTestUtil.getOrCreateProjectBaseDir(project)
    edtWriteAction {
      val module = ModuleManager.getInstance(project).newModule(moduleFile, ModuleType.EMPTY.id)
      val model = ModuleRootManager.getInstance(module).modifiableModel
      val entry = model.addContentEntry(baseDir)
      entry.addSourceFolder(baseDir, false)
      model.commit()
    }
    IndexingTestUtil.suspendUntilIndexesAreReady(project)
    (FileTemplateManager.getDefaultInstance() as FileTemplateManagerImpl).setTestDate(TEST_DATE)
    PropertiesComponent.getInstance().unsetValue(ProjectTemplateParameterFactory.IJ_BASE_PACKAGE)
    PlatformTestUtil.setLongMeaninglessFileIncludeTemplateTemporarilyFor(project, project)
  }

  @AfterEach
  fun tearDown() {
    WriteAction.runAndWait<RuntimeException> {
      ProjectJdkTable.getInstance(project).apply {
        allJdks.forEach { removeJdk(it) }
      }
    }
    (FileTemplateManager.getDefaultInstance() as FileTemplateManagerImpl).setTestDate(null)
    PropertiesComponent.getInstance().unsetValue(ProjectTemplateParameterFactory.IJ_BASE_PACKAGE)
  }
}
