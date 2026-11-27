// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModelChangeListener
import com.intellij.platform.backend.workspace.WorkspaceModelTopics
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryRoot
import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.outputStream

@TestApplication
internal class WorkspaceModelUpdateFilePreloadTest {
  // VFS checks the access to a file only when a project is open.
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val dirFixture = tempPathFixture()
  private val disposableFixture = disposableFixture()

  @Test
  fun `the root of a new jar is in VFS before the write action`() {
    val jar = dirFixture.get().resolve("lib").createDirectories().resolve("new.jar")
    ZipOutputStream(jar.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("a.txt"))
      zip.closeEntry()
    }

    // A search for the root of a jar creates the root, so the test looks at the local file of the jar.
    val jarPath = jar.invariantSeparatorsPathString
    val files = filesBeforeChange(entityUrls = listOf("jar://$jarPath!/"), observedUrls = listOf("file://$jarPath")) { storage, urls ->
      val root = LibraryRoot(urls.single(), LibraryRootTypeId.COMPILED)
      storage.addEntity(LibraryEntity("lib", LibraryTableId.ProjectLibraryTableId, listOf(root), NonPersistentEntitySource))
    }

    assertThat(files).doesNotContainNull()
  }

  @Test
  fun `a new content root is in VFS before the write action`() {
    val dir = dirFixture.get().resolve("a/b/root").createDirectories()

    val dirUrl = "file://${dir.invariantSeparatorsPathString}"
    val files = filesBeforeChange(listOf(dirUrl)) { storage, urls ->
      storage.addEntity(ModuleEntity("module", emptyList(), NonPersistentEntitySource) {
        contentRoots = listOf(ContentRootEntity(urls.single(), emptyList(), NonPersistentEntitySource))
      })
    }

    assertThat(files).doesNotContainNull()
  }

  @Test
  fun `the new content roots of many directories are in VFS before the write action`() {
    val dirUrls = (0 until 120).map { i ->
      val dir = dirFixture.get().resolve("many/d${i % 40}/root$i").createDirectories()
      "file://${dir.invariantSeparatorsPathString}"
    }
    val files = filesBeforeChange(dirUrls) { storage, urls ->
      storage.addEntity(ModuleEntity("module", emptyList(), NonPersistentEntitySource) {
        contentRoots = urls.map { ContentRootEntity(it, emptyList(), NonPersistentEntitySource) }
      })
    }

    assertThat(files).hasSize(120).doesNotContainNull()
  }

  @Test
  fun `an update with a library file outside the allowed roots completes`() {
    // In a test, VFS rejects the first search for a file outside the roots of the open projects.
    val file = Path.of("/bin/sh")
    val fileUrl = "file://${file.invariantSeparatorsPathString}"
    assumeTrue(file.exists() && VfsUtil.findFileByUrlIfCached(fileUrl) == null)

    val project = projectFixture.get()
    timeoutRunBlocking {
      val workspaceModel = project.workspaceModel
      workspaceModel.update("Add a library with a file outside the allowed roots") { storage ->
        val root = LibraryRoot(workspaceModel.getVirtualFileUrlManager().getOrCreateFromUrl(fileUrl), LibraryRootTypeId.COMPILED)
        storage.addEntity(LibraryEntity("lib", LibraryTableId.ProjectLibraryTableId, listOf(root), NonPersistentEntitySource))
      }
    }

    assertThat(project.workspaceModel.currentSnapshot.entities<LibraryEntity>().map { it.name }.toList()).contains("lib")
  }

  /**
   * Returns the files that VFS holds for [observedUrls] when the listeners get the change of [updater].
   * The [updater] gets the URLs of [entityUrls].
   */
  private fun filesBeforeChange(
    entityUrls: List<String>,
    observedUrls: List<String> = entityUrls,
    updater: (MutableEntityStorage, List<VirtualFileUrl>) -> Unit,
  ): List<VirtualFile?> {
    val project = projectFixture.get()
    assertThat(observedUrls.map { VfsUtil.findFileByUrlIfCached(it) }).containsOnlyNulls()

    val filesBeforeChange = AtomicReference<List<VirtualFile?>>(emptyList())
    project.messageBus.connect(disposableFixture.get()).subscribe(WorkspaceModelTopics.CHANGED, object : WorkspaceModelChangeListener {
      override fun beforeChanged(event: VersionedStorageChange) {
        filesBeforeChange.set(observedUrls.map { VfsUtil.findFileByUrlIfCached(it) })
      }
    })
    timeoutRunBlocking {
      val workspaceModel = project.workspaceModel
      workspaceModel.update("Add an entity with new URLs") { storage ->
        val urlManager = workspaceModel.getVirtualFileUrlManager()
        updater(storage, entityUrls.map { urlManager.getOrCreateFromUrl(it) })
      }
    }
    return filesBeforeChange.get()
  }
}
