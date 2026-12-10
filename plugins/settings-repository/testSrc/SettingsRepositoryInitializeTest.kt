// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.settingsRepository.test

import com.intellij.configurationStore.TestScheme
import com.intellij.configurationStore.serialize
import com.intellij.openapi.application.EDT
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.toByteArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.settingsRepository.SyncType
import org.jetbrains.settingsRepository.doSync
import org.jetbrains.settingsRepository.git.commit
import org.junit.jupiter.api.Test

@TestApplication
class SettingsRepositoryInitializeTest {
  private val tempDirFixture = tempPathFixture()
  private val icsFixture = icsFixture(tempDirFixture, createAndActivateRepository = false)

  private val tempDir get() = tempDirFixture.get()
  private val ics get() = icsFixture.get()
  private val icsManager get() = ics.icsManager
  private val provider get() = ics.provider

  @Test
  fun `scheme is loaded on settings repository initialization`() {
    val remoteScheme = TestScheme("remote")
    val remoteRepository = tempDir.createRepository()
    remoteRepository
      .add("$dirName/CustomKeymap.xml", serialize(remoteScheme)!!.toByteArray())
      .commit("add")
    val schemeManager = ics.createSchemeManager(dirName)

    runBlocking {
      // use EDT as production
      withContext(Dispatchers.EDT) {
        doSync(icsManager = icsManager,
               project = null,
               syncType = SyncType.OVERWRITE_LOCAL,
               url = remoteRepository.directory.path,
               owner = ModalTaskOwner.guess())
      }
    }

    assertThat(schemeManager.allSchemes).containsOnly(remoteScheme)
  }

  @Test
  fun `scheme is reloaded in case of merge`() {
    val remoteScheme = TestScheme("remote")
    val remoteRepository = tempDir.createRepository()
    remoteRepository
      .add("$dirName/CustomKeymap.xml", serialize(remoteScheme)!!.toByteArray())
      .commit("add")
    val schemeManager = ics.createSchemeManager(dirName)

    runBlocking {
      // use EDT as production
      withContext(Dispatchers.EDT) {
        doSync(icsManager, project = null, syncType = SyncType.MERGE, url = remoteRepository.directory.path, owner = ModalTaskOwner.guess())
      }
    }

    assertThat(schemeManager.allSchemes).containsOnly(remoteScheme)
  }
}