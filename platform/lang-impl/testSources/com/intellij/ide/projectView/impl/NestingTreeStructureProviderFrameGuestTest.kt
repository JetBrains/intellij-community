// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectView.impl

import com.intellij.ide.OpenProjectImplOptions
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile

/** The related files of a frame guest follow the nesting option of the Project View of its frame owner. */
@TestApplication
@Timeout(120)
internal class NestingTreeStructureProviderFrameGuestTest {
  private val directoryFixture = tempPathFixture()

  private val projects = ArrayList<Project>()
  private var savedRules: List<ProjectViewFileNestingService.NestingRule> = emptyList()

  @BeforeEach
  fun setUpRules() {
    val service = ProjectViewFileNestingService.getInstance()
    savedRules = service.getRules().toList()
    service.setRules(listOf(ProjectViewFileNestingService.NestingRule(".txt", ".txt.bak")))
  }

  @AfterEach
  fun tearDown(): Unit = timeoutRunBlocking {
    ProjectViewFileNestingService.getInstance().setRules(savedRules)
    // the guests first, as the frame owner closes them itself
    for (project in projects.sortedByDescending(IdeFrameGuests::isFrameGuest)) {
      if (!project.isDisposed) PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    }
  }

  @Test
  fun `a frame guest reads the nesting option of its frame owner`(): Unit = timeoutRunBlocking {
    val owner = open("owner", frameOwner = null)
    val guest = open("guest", frameOwner = owner)
    val parent = createFiles(guest, "a.txt", "a.txt.bak")

    ProjectViewState.getInstance(owner).useFileNestingRules = true
    ProjectViewState.getInstance(guest).useFileNestingRules = false
    assertThat(nestedNamesOf(guest, parent)).containsExactly("a.txt.bak")

    ProjectViewState.getInstance(owner).useFileNestingRules = false
    ProjectViewState.getInstance(guest).useFileNestingRules = true
    assertThat(nestedNamesOf(guest, parent)).isEmpty()
  }

  @Test
  fun `a project with a frame of its own reads its own nesting option`(): Unit = timeoutRunBlocking {
    val project = open("project", frameOwner = null)
    val other = open("other", frameOwner = null)
    val parent = createFiles(project, "b.txt", "b.txt.bak")

    ProjectViewState.getInstance(project).useFileNestingRules = true
    ProjectViewState.getInstance(other).useFileNestingRules = false

    assertThat(nestedNamesOf(project, parent)).containsExactly("b.txt.bak")
  }

  private suspend fun nestedNamesOf(project: Project, parent: VirtualFile): List<String> = readAction {
    NestingTreeStructureProvider.getFilesShownAsChildrenInProjectView(project, parent).map { it.file.name }
  }

  /** Creates [names] in the directory of [project] and gives the file of the first name. */
  private suspend fun createFiles(project: Project, vararg names: String): VirtualFile = withContext(Dispatchers.IO) {
    val directory = directoryFixture.get().resolve(project.name)
    for (name in names) directory.resolve(name).createFile()
    checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory.resolve(names.first()))).also {
      it.parent.refresh(false, false)
    }
  }

  private suspend fun open(name: String, frameOwner: Project?): Project {
    val path = withContext(Dispatchers.IO) { directoryFixture.get().resolve(name).createDirectories() }
    val options = OpenProjectTask(createTestOpenProjectOptions()) {
      isNewProject = true
      if (frameOwner != null) implOptions = OpenProjectImplOptions(frameOwner = frameOwner)
    }
    return checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(path, options)) { "No project opened at $path" }
      .also { projects.add(it) }
  }
}
