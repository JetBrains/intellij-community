// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.execution

import com.intellij.execution.AlternativeJreSdksSynchronizer
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.jar.JarApplicationConfiguration
import com.intellij.execution.jar.JarApplicationConfigurationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

private const val INDEX_ALTERNATIVE_JRE_KEY = "index.run.configuration.jre"

/**
 * No module of the project uses the JDK of these tests. Its roots are in the file index only while a run configuration names the JDK
 * as its alternative JRE.
 */
@TestApplication
internal class AlternativeJreSdkRootsTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val tempDirFixture = tempPathFixture()

  private val project get() = projectFixture.get()
  private val synchronizer get() = project.service<AlternativeJreSdksSynchronizer>()

  @Test
  @RegistryKey(key = INDEX_ALTERNATIVE_JRE_KEY, value = "true")
  fun `the JDK of an enabled alternative JRE is a library`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val marker = createMarkerFile()
    val jdk = addJdk("alternative JRE of a configuration", marker.parent, disposable)
    synchronizer.scheduleSync().join()
    assertFalse(isInLibrary(marker), "no run configuration uses the JDK")

    addConfigurationWithAlternativeJre(jdk.name)

    waitUntil("the roots of the alternative JRE are not in the file index") { isInLibrary(marker) }
    assertEquals(listOf(jdk.name), readAction { ProjectFileIndex.getInstance(project).findContainingSdks(marker).map { it.name } })
  }

  @Test
  @RegistryKey(key = INDEX_ALTERNATIVE_JRE_KEY, value = "true")
  fun `the roots leave when the configuration is removed`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val marker = createMarkerFile()
    val jdk = addJdk("alternative JRE of a removed configuration", marker.parent, disposable)
    // Creates the service, and so its listeners, before the first event.
    synchronizer.scheduleSync().join()
    val settings = addConfigurationWithAlternativeJre(jdk.name)
    waitUntil("the roots of the alternative JRE are not in the file index") { isInLibrary(marker) }

    RunManager.getInstance(project).removeConfiguration(settings)

    waitUntil("the roots of the alternative JRE are still in the file index") { !isInLibrary(marker) }
  }

  @Test
  @RegistryKey(key = INDEX_ALTERNATIVE_JRE_KEY, value = "true")
  fun `a JDK added after the configuration becomes a library`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val marker = createMarkerFile()
    val jdkName = "alternative JRE added later"
    addConfigurationWithAlternativeJre(jdkName)
    synchronizer.scheduleSync().join()
    assertFalse(isInLibrary(marker), "the SDK table does not have the JDK")

    addJdk(jdkName, marker.parent, disposable)

    waitUntil("the roots of the alternative JRE are not in the file index") { isInLibrary(marker) }
  }

  @Test
  fun `the key off adds nothing`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val marker = createMarkerFile()
    val jdk = addJdk("alternative JRE without the key", marker.parent, disposable)
    addConfigurationWithAlternativeJre(jdk.name)

    synchronizer.scheduleSync().join()

    assertFalse(isInLibrary(marker), "the registry key is off")
  }

  private fun createMarkerFile(): VirtualFile {
    val root = tempDirFixture.get().resolve("jdk").createDirectories()
    val marker = root.resolve("marker.txt")
    marker.writeText("")
    return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(marker)!!
  }

  private suspend fun addJdk(name: String, root: VirtualFile, disposable: Disposable): Sdk = edtWriteAction {
    val jdkTable = ProjectJdkTable.getInstance(project)
    val jdk = jdkTable.createSdk(name, JavaSdk.getInstance())
    val modificator = jdk.sdkModificator
    modificator.homePath = root.path
    modificator.addRoot(root, OrderRootType.CLASSES)
    modificator.commitChanges()
    jdkTable.addJdk(jdk, disposable)
    jdk
  }

  /**
   * The setters of a JAR configuration do not call `AlternativeSdkRootsProvider.reindexIfNeeded`, as the setters of an application
   * configuration do. So only the listener of the run manager can start the update.
   */
  private fun addConfigurationWithAlternativeJre(jdkName: String): RunnerAndConfigurationSettings {
    val runManager = RunManager.getInstance(project)
    val settings = runManager.createConfiguration("jar application", JarApplicationConfigurationType::class.java)
    val configuration = settings.configuration as JarApplicationConfiguration
    configuration.alternativeJrePath = jdkName
    configuration.isAlternativeJrePathEnabled = true
    runManager.addConfiguration(settings)
    return settings
  }

  private suspend fun isInLibrary(file: VirtualFile): Boolean = readAction { ProjectFileIndex.getInstance(project).isInLibrary(file) }
}
