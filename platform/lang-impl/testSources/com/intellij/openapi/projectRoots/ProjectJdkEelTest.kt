// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.projectRoots

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.project.ProjectBundle
import com.intellij.openapi.roots.ui.configuration.projectRoot.ProjectSdksModel
import com.intellij.openapi.roots.ui.configuration.testSdkFixture
import com.intellij.platform.eel.EelPlatform
import com.intellij.platform.eel.provider.getEelMachine
import com.intellij.platform.eel.provider.utils.EelProjectUtils
import com.intellij.platform.testFramework.junit5.eel.fixture.eelFixture
import com.intellij.platform.testFramework.junit5.eel.fixture.tempDirFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator.SdkInfo
import com.intellij.workspaceModel.ide.impl.GlobalWorkspaceModel
import com.intellij.workspaceModel.ide.impl.legacyBridge.sdk.SdkBridgeImpl.Companion.findSdkEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions
import org.jetbrains.jps.util.JpsPathUtil
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Files


@TestApplication
class ProjectJdkEelTest {
  val eel = eelFixture(EelPlatform.Linux(EelPlatform.Arch.Unknown))

  val localProject = projectFixture(openAfterCreation = true)

  val tempDirFixture = eel.tempDirFixture()
  val eelProject = projectFixture(tempDirFixture, openAfterCreation = true)
  val testSdkGenerator = testSdkFixture()

  @Test
  fun `only relevant jdks are visible`() = timeoutRunBlocking {
    val jdkTable = ProjectJdkTable.getInstance()

    withAddedSdk(jdkTable, "local sdk", EnvKind.Local) {
      withAddedSdk(jdkTable, "eel sdk", EnvKind.Eel) {
        val localModel = getLocalSdkModel()
        val eelModel = getEelSdkModel()

        Assertions.assertThat(localModel.sdks).hasSize(1)
        Assertions.assertThat(eelModel.sdks).hasSize(1)
        Assertions.assertThat(localModel.sdks.intersect(eelModel.sdks.toSet())).isEmpty()
      }
    }
  }

  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "true")
  fun `multiple SDKs with the same name can exist`() = timeoutRunBlocking {
    val jdkTable = ProjectJdkTable.getInstance()

    val sharedName = "shared sdk name"

    withAddedSdk(jdkTable, sharedName, EnvKind.Local) {
      withAddedSdk(jdkTable, sharedName, EnvKind.Eel) {
        val localModel = getLocalSdkModel()
        val eelModel = getEelSdkModel()

        Assertions.assertThat(localModel.sdks).hasSize(1)
        Assertions.assertThat(eelModel.sdks).hasSize(1)
        Assertions.assertThat(localModel.sdks.intersect(eelModel.sdks.asList())).isEmpty()
        Assertions.assertThat(localModel.sdks[0].name).isEqualTo(eelModel.sdks[0].name)
      }
    }
  }

  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "true")
  fun `removal of one jdk does not affect another`() = timeoutRunBlocking {
    val jdkTable = ProjectJdkTable.getInstance()

    val sharedName = "shared sdk name"

    withAddedSdk(jdkTable, sharedName, EnvKind.Local) {
      withAddedSdk(jdkTable, sharedName, EnvKind.Eel) {
        val localModel = getLocalSdkModel()
        val eelModel = getEelSdkModel()

        Assertions.assertThat(localModel.sdks).hasSize(1)
        Assertions.assertThat(eelModel.sdks).hasSize(1)

        eelModel.removeSdk(eelModel.sdks[0])
        withContext(Dispatchers.EDT) {
          eelModel.apply()
        }

        Assertions.assertThat(localModel.sdks).hasSize(1)
        Assertions.assertThat(eelModel.sdks).hasSize(0)
        Assertions.assertThat(localModel.sdks[0].name).isEqualTo(sharedName)
      }
    }
  }

  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "true")
  fun `addition of one jdk does not affect another`() = timeoutRunBlocking {
    val jdkTable = ProjectJdkTable.getInstance()

    val sharedName = "shared sdk name"

    withAddedSdk(jdkTable, sharedName, EnvKind.Eel) {
      val localModel = getLocalSdkModel()
      val eelModel = getEelSdkModel()


      val newSdk = testSdkGenerator.get().createTestSdk(SdkInfo(sharedName, "1", Files.createTempDirectory(sharedName).toString()))
      Assertions.assertThat(localModel.sdks).hasSize(0)
      Assertions.assertThat(eelModel.sdks).hasSize(1)

      edtWriteAction {
        jdkTable.addJdk(newSdk)
      }
      try {
        withContext(Dispatchers.EDT) {
          localModel.reset(localProject.get())
        }
        Assertions.assertThat(localModel.sdks).hasSize(1)
        Assertions.assertThat(eelModel.sdks).hasSize(1)
        Assertions.assertThat(localModel.sdks[0].homePath).isEqualTo(newSdk.homePath)
        Assertions.assertThat(eelModel.sdks[0].homePath).isNotEqualTo(newSdk.homePath)
      }
      finally {
        edtWriteAction {
          jdkTable.removeJdk(newSdk)
        }
      }
    }
  }

  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "false")
  fun `models are fine when separation is disabled`() = timeoutRunBlocking {
    val localJdkTableView = ProjectJdkTable.getInstance(localProject.get())
    val eelJdkTableView = ProjectJdkTable.getInstance(eelProject.get())

    withAddedSdk(localJdkTableView, "local sdk", EnvKind.Local) {
      withAddedSdk(eelJdkTableView, "eel sdk", EnvKind.Eel) {
        val localModel = getLocalSdkModel()
        val eelModel = getEelSdkModel()
        Assertions.assertThat(localModel.sdks).hasSize(1)
        Assertions.assertThat(eelModel.sdks).hasSize(1)
      }
    }
  }


  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "true")
  fun `different views of ProjectJdkTable are independent`() = timeoutRunBlocking {
    val globalTable = ProjectJdkTable.getInstance()
    val localJdkTableView = ProjectJdkTable.getInstance(localProject.get())
    val eelJdkTableView = ProjectJdkTable.getInstance(eelProject.get())

    withAddedSdk(localJdkTableView, "local sdk", EnvKind.Local) {
      withAddedSdk(eelJdkTableView, "eel sdk", EnvKind.Eel) {
        val allJdks = globalTable.allJdks.toList()
        val allLocalJdks = localJdkTableView.allJdks.toList()
        val allEelJdks = eelJdkTableView.getAllJdks().toList()
        Assertions.assertThat(allJdks).hasSize(2)
        Assertions.assertThat(allLocalJdks).hasSize(1)
        Assertions.assertThat(allEelJdks).hasSize(1)
        Assertions.assertThat(allLocalJdks[0]).isNotEqualTo(allEelJdks[0])
        Assertions.assertThat(allLocalJdks).allMatch { it in allJdks }
        Assertions.assertThat(allEelJdks).allMatch { it in allJdks }
      }
    }
  }

  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "true")
  fun `sdks are identifiable by their name in different views`() = timeoutRunBlocking {
    val globalTable = ProjectJdkTable.getInstance()
    val localJdkTableView = ProjectJdkTable.getInstance(localProject.get())
    val eelJdkTableView = ProjectJdkTable.getInstance(eelProject.get())

    val commonName = "common sdk name"
    withAddedSdk(globalTable, commonName, EnvKind.Local) {
      withAddedSdk(globalTable, commonName, EnvKind.Eel) {
        val localSdk = localJdkTableView.findJdk(commonName)!!
        val eelSdk = eelJdkTableView.findJdk(commonName)!!
        Assertions.assertThat(localSdk.name).isEqualTo(eelSdk.name)
        Assertions.assertThat(localSdk.homePath).isNotEqualTo(eelSdk.homePath)
      }
    }
  }

  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "true")
  fun `updateJdk fails when the home moves to another machine`() = timeoutRunBlocking {
    val jdkTable = ProjectJdkTable.getInstance()
    val name = "local sdk"

    withAddedSdk(jdkTable, name, EnvKind.Local) {
      val localSdk = ProjectJdkTable.getInstance(localProject.get()).findJdk(name)!!
      val localHome = localSdk.homePath
      val clone = cloneWithHome(localSdk, EelProjectUtils.createTemporaryDirectory(eelProject.get()).toString())

      edtWriteAction {
        Assertions.assertThatThrownBy { jdkTable.updateJdk(localSdk, clone) }
          .isInstanceOf(IllegalStateException::class.java)
          .hasMessageContaining("cannot move to another machine")
      }

      Assertions.assertThat(localSdk.homePath).isEqualTo(localHome)
    }
  }

  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "true")
  fun `updateJdk does not change the SDK of the same name on another machine`() = timeoutRunBlocking {
    val jdkTable = ProjectJdkTable.getInstance()
    val sharedName = "shared sdk name"

    withAddedSdk(jdkTable, sharedName, EnvKind.Local) {
      withAddedSdk(jdkTable, sharedName, EnvKind.Eel) {
        val localSdk = ProjectJdkTable.getInstance(localProject.get()).findJdk(sharedName)!!
        val eelSdk = ProjectJdkTable.getInstance(eelProject.get()).findJdk(sharedName)!!
        val localHome = localSdk.homePath
        val eelHome = eelSdk.homePath
        val clone = cloneWithHome(localSdk, EelProjectUtils.createTemporaryDirectory(eelProject.get()).toString())

        edtWriteAction {
          Assertions.assertThatThrownBy { jdkTable.updateJdk(localSdk, clone) }
            .isInstanceOf(IllegalStateException::class.java)
        }

        Assertions.assertThat(getEelEntityHomePath(eelSdk)).isEqualTo(eelHome)
        Assertions.assertThat(eelSdk.homePath).isEqualTo(eelHome)
        Assertions.assertThat(localSdk.homePath).isEqualTo(localHome)
      }
    }
  }

  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "true")
  fun `updateJdk fails when only the bridge has a home on another machine`() = timeoutRunBlocking {
    val jdkTable = ProjectJdkTable.getInstance()
    val name = "eel sdk"

    withAddedSdk(jdkTable, name, EnvKind.Eel) {
      val eelSdk = ProjectJdkTable.getInstance(eelProject.get()).findJdk(name)!!
      val eelHome = eelSdk.homePath!!
      setHome(eelSdk, Files.createTempDirectory(name).toString())
      try {
        Assertions.assertThat(getEelEntityHomePath(eelSdk)).isEqualTo(eelHome)

        edtWriteAction {
          Assertions.assertThatThrownBy { jdkTable.updateJdk(eelSdk, eelSdk.clone()) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("cannot move to another machine")
        }

        Assertions.assertThat(getEelEntityHomePath(eelSdk)).isEqualTo(eelHome)
      }
      finally {
        setHome(eelSdk, eelHome)
      }
    }
  }

  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "true")
  fun `updateJdk changes the home to another directory on the same machine`() = timeoutRunBlocking {
    val jdkTable = ProjectJdkTable.getInstance()
    val name = "eel sdk"

    withAddedSdk(jdkTable, name, EnvKind.Eel) {
      val eelSdk = ProjectJdkTable.getInstance(eelProject.get()).findJdk(name)!!
      val clone = cloneWithHome(eelSdk, EelProjectUtils.createTemporaryDirectory(eelProject.get()).toString())

      edtWriteAction {
        jdkTable.updateJdk(eelSdk, clone)
      }

      Assertions.assertThat(getEelEntityHomePath(eelSdk)).isEqualTo(clone.homePath)
      Assertions.assertThat(eelSdk.homePath).isEqualTo(clone.homePath)
    }
  }

  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "true")
  fun `apply refuses an SDK home on another machine`() = timeoutRunBlocking {
    val jdkTable = ProjectJdkTable.getInstance()
    val sdkName = "eel sdk"

    withAddedSdk(jdkTable, sdkName, EnvKind.Eel) {
      val eelModel = getEelSdkModel()
      val original = jdkTable.allJdks.single { it.name == sdkName }
      val originalHome = original.homePath
      setHome(eelModel.projectSdks.getValue(original), Files.createTempDirectory(sdkName).toString())

      withContext(Dispatchers.EDT) {
        repeat(2) {
          val exception = assertThrows<ConfigurationException> { eelModel.apply() }
          Assertions.assertThat(exception.message).isEqualTo(ProjectBundle.message("sdk.list.home.on.other.machine.error", sdkName))
        }
      }

      Assertions.assertThat(eelModel.isModified).isTrue()
      Assertions.assertThat(original.homePath).isEqualTo(originalHome)
    }
  }

  @Test
  @RegistryKey("ide.workspace.model.per.environment.model.separation", "false")
  fun `apply changes an SDK home to another machine when separation is disabled`() = timeoutRunBlocking {
    val jdkTable = ProjectJdkTable.getInstance()
    val sdkName = "eel sdk"

    withAddedSdk(jdkTable, sdkName, EnvKind.Eel) {
      val eelModel = getEelSdkModel()
      val original = jdkTable.allJdks.single { it.name == sdkName }
      val localHome = Files.createTempDirectory(sdkName).toString()
      setHome(eelModel.projectSdks.getValue(original), localHome)

      withContext(Dispatchers.EDT) {
        eelModel.apply()
      }

      Assertions.assertThat(jdkTable.allJdks.single { it.name == sdkName }.homePath).isEqualTo(localHome)
    }
  }

  enum class EnvKind {
    Eel,
    Local
  }

  private suspend fun withAddedSdk(table: ProjectJdkTable, name: String, kind: EnvKind, block: suspend CoroutineScope.() -> Unit) {
    coroutineScope {
      val tempDir = when (kind) {
        EnvKind.Eel -> EelProjectUtils.createTemporaryDirectory(eelProject.get())
        EnvKind.Local -> Files.createTempDirectory(name)
      }
      val sdk = testSdkGenerator.get().createTestSdk(SdkInfo(name, "1", tempDir.toString()))
      edtWriteAction {
        table.addJdk(sdk)
      }
      try {
        block()
      }
      finally {
        edtWriteAction {
          table.removeJdk(sdk)
        }
      }
    }
  }

  private suspend fun cloneWithHome(sdk: Sdk, homePath: String): Sdk {
    val clone = sdk.clone()
    setHome(clone, homePath)
    return clone
  }

  private suspend fun setHome(sdk: Sdk, homePath: String) {
    val modificator = sdk.sdkModificator
    modificator.homePath = homePath
    edtWriteAction { modificator.commitChanges() }
  }

  private fun getEelEntityHomePath(sdk: Sdk): String? {
    val sdkEntity = GlobalWorkspaceModel.getInstance(eelProject.get().getEelMachine()).currentSnapshot.findSdkEntity(sdk)!!
    return JpsPathUtil.urlToPath(sdkEntity.homePath?.url)
  }

  private suspend fun getLocalSdkModel(): ProjectSdksModel {
    return ProjectSdksModel().apply {
      withContext(Dispatchers.EDT) {
        reset(localProject.get())
      }
    }
  }

  private suspend fun getEelSdkModel(): ProjectSdksModel {
    return ProjectSdksModel().apply {
      withContext(Dispatchers.EDT) {
        reset(eelProject.get())
      }
    }
  }
}