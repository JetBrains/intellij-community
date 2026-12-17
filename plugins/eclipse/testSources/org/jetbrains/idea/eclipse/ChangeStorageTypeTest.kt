// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.eclipse

import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.impl.storage.ClassPathStorageUtil
import com.intellij.openapi.roots.impl.storage.ClasspathStorage
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.rules.TestNameExtension
import com.intellij.util.io.copy
import org.jetbrains.jps.eclipse.model.JpsEclipseClasspathSerializer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import kotlin.io.path.div

@TestApplication
class ChangeStorageTypeTest {
  private val tempDir = vfsDeletedTempPathFixture()

  @JvmField
  @RegisterExtension
  val testName = TestNameExtension()

  @Test
  fun `switch to default storage`() {
    val commonRoot = eclipseTestDataRoot / "common" / "testModuleWithClasspathStorage"
    val classpathRoot = eclipseTestDataRoot / "storageType" / "eclipse"
    loadEditSaveAndCheck(listOf(commonRoot, classpathRoot), tempDir.get(), false, listOf("test" to "test/test"),
                         { switchStorage(it, ClassPathStorageUtil.DEFAULT_STORAGE) },
                         { (eclipseTestDataRoot / "storageType" / "default" / "test.iml").copy(it / "test" / "test.iml")})
  }

  @Test
  fun `switch to classpath storage`() {
    val commonRoot = eclipseTestDataRoot / "common" / "testModuleWithClasspathStorage"
    val defaultRoot = eclipseTestDataRoot / "storageType" / "default"
    loadEditSaveAndCheck(listOf(commonRoot, defaultRoot), tempDir.get(), false, listOf("test" to "test/test"),
                         { switchStorage(it, JpsEclipseClasspathSerializer.CLASSPATH_STORAGE_ID) },
                         {
                           (eclipseTestDataRoot / "common" / "testModuleWithClasspathStorage" / "test.iml").copy(it / "test" / "test.iml")
                           (eclipseTestDataRoot / "storageType" / "eclipse" / "test" / ".classpath").copy(it / "test" / ".classpath")
                         })
  }

  private fun switchStorage(project: Project, storageId: String) {
    val module = ModuleManager.getInstance(project).modules.single()
    ClasspathStorage.setStorageType(ModuleRootManager.getInstance(module), storageId)
  }
}