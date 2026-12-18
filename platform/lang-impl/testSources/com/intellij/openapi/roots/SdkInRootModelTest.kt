// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots

import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SimpleJavaSdkType
import com.intellij.openapi.roots.impl.RootConfigurationAccessor
import com.intellij.testFramework.addSdk
import com.intellij.testFramework.createModule
import com.intellij.testFramework.createSdk
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class SdkInRootModelTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val disposableFixture = disposableFixture()

  lateinit var module: Module

  @BeforeEach
  fun setUp() {
    module = projectFixture.get().createModule()
  }

  @Test
  fun `set module sdk`() {
    val model = createModifiableModel(module)
    val sdk = projectFixture.get().addSdk("my sdk", disposableFixture.get())
    model.sdk = sdk
    assertThat(model.isSdkInherited).isFalse()
    assertThat(model.sdk).isEqualTo(sdk)
    assertThat(model.sdkName).isEqualTo("my sdk")
    val orderEntry = dropModuleSourceEntry(model, 1).single() as JdkOrderEntry
    assertThat(orderEntry.ownerModule).isEqualTo(module)
    assertThat(orderEntry.presentableName).isEqualTo("< my sdk >")
    assertThat(orderEntry.isValid).isTrue()
    assertThat(orderEntry.isSynthetic).isTrue()
    assertThat(orderEntry.jdkName).isEqualTo("my sdk")
    assertThat(orderEntry.jdk).isEqualTo(sdk)
    val committed = commitModifiableRootModel(model)
    val committedEntry = dropModuleSourceEntry(committed, 1).single() as JdkOrderEntry
    assertThat(committedEntry.ownerModule).isEqualTo(module)
    assertThat(committedEntry.presentableName).isEqualTo("< my sdk >")
    assertThat(committedEntry.isValid).isTrue()
    assertThat(committedEntry.isSynthetic).isTrue()
    assertThat(committedEntry.jdkName).isEqualTo("my sdk")
    assertThat(committedEntry.jdk).isEqualTo(sdk)
    assertThat(committed.isSdkInherited).isFalse()
    assertThat(committed.sdk).isEqualTo(sdk)

    val cleared = commitModifiableRootModel(createModifiableModel(module).also { it.clear() }, assertChanged = false)
    assertThat(cleared.isSdkInherited).isFalse()
    assertThat(cleared.sdk).isEqualTo(sdk)
  }

  @Test
  fun `inherit project sdk`() {
    val sdk = projectFixture.get().addSdk("my sdk", disposableFixture.get())
    runWriteActionAndWait { ProjectRootManager.getInstance(projectFixture.get()).projectSdk = sdk }
    val model = createModifiableModel(module)
    model.inheritSdk()
    assertThat(model.isSdkInherited).isTrue()
    assertThat(model.sdk).isEqualTo(sdk)
    assertThat(model.sdkName).isEqualTo("my sdk")
    val orderEntry = dropModuleSourceEntry(model, 1).single() as JdkOrderEntry
    assertThat(orderEntry.presentableName).isEqualTo("< my sdk >")
    assertThat(orderEntry.isValid).isTrue()
    assertThat(orderEntry.isSynthetic).isFalse()
    assertThat(orderEntry.jdkName).isEqualTo("my sdk")
    assertThat(orderEntry.jdk).isEqualTo(sdk)
    val committed = commitModifiableRootModel(model)
    assertThat(committed.isSdkInherited).isTrue()
    assertThat(committed.sdk).isEqualTo(sdk)
    val committedEntry = dropModuleSourceEntry(committed, 1).single() as JdkOrderEntry
    assertThat(committedEntry.presentableName).isEqualTo("< my sdk >")
    assertThat(committedEntry.isValid).isTrue()
    assertThat(committedEntry.isSynthetic).isFalse()
    assertThat(committedEntry.jdkName).isEqualTo("my sdk")
    assertThat(committedEntry.jdk).isEqualTo(sdk)

    val cleared = commitModifiableRootModel(createModifiableModel(module).also { it.clear() })
    assertThat(cleared.isSdkInherited).isFalse()
    assertThat(cleared.sdk).isEqualTo(sdk)
  }

  @Test
  fun `set module sdk by name`() {
    val model = createModifiableModel(module)
    model.setInvalidSdk("my sdk", SimpleJavaSdkType.getInstance().name)
    assertThat(model.isSdkInherited).isFalse()
    assertThat(model.sdk).isNull()
    assertThat(model.sdkName).isEqualTo("my sdk")
    val orderEntry = dropModuleSourceEntry(model, 1).single() as JdkOrderEntry
    assertThat(orderEntry.presentableName).isEqualTo("< my sdk >")
    assertThat(orderEntry.isValid).isFalse()
    assertThat(orderEntry.isSynthetic).isTrue()
    val committed = commitModifiableRootModel(model)
    val committedEntry = dropModuleSourceEntry(committed, 1).single() as JdkOrderEntry
    assertThat(committed.isSdkInherited).isFalse()
    assertThat(committed.sdk).isNull()
    assertThat(committedEntry.isValid).isFalse()
    val sdk = projectFixture.get().addSdk("my sdk", disposableFixture.get())
    assertThat(committed.sdk).isEqualTo(sdk)
    val committedEntry2 = dropModuleSourceEntry(committed, 1).single() as JdkOrderEntry
    assertThat(committedEntry2.isValid).isTrue()
  }

  @Test
  fun `inherit project sdk by name`() {
    runWriteActionAndWait { ProjectRootManager.getInstance(projectFixture.get()).setProjectSdkName("my sdk", SimpleJavaSdkType.getInstance().name) }
    val model = createModifiableModel(module)
    model.inheritSdk()
    assertThat(model.isSdkInherited).isTrue()
    assertThat(model.sdk).isNull()
    assertThat(model.sdkName).isEqualTo("my sdk")
    val orderEntry = dropModuleSourceEntry(model, 1).single() as JdkOrderEntry
    assertThat(orderEntry.presentableName).isEqualTo("< my sdk >")
    assertThat(orderEntry.isValid).isFalse()
    val committed = commitModifiableRootModel(model)
    assertThat(committed.isSdkInherited).isTrue()
    assertThat(committed.sdk).isNull()
    val committedEntry = dropModuleSourceEntry(committed, 1).single() as JdkOrderEntry
    assertThat(committedEntry.presentableName).isEqualTo("< my sdk >")
    assertThat(committedEntry.isValid).isFalse()
    val sdk = projectFixture.get().addSdk("my sdk", disposableFixture.get())
    assertThat(committed.sdk).isEqualTo(sdk)
    val committedEntry2 = dropModuleSourceEntry(committed, 1).single() as JdkOrderEntry
    assertThat(committedEntry2.isValid).isTrue()
  }

  @Test
  fun `rename sdk`() {
    val sdk = projectFixture.get().addSdk("foo", disposableFixture.get())
    val model = createModifiableModel(module)
    model.sdk = sdk
    commitModifiableRootModel(model)

    renameSdk(sdk, "bar")

    val rootManager = ModuleRootManager.getInstance(module)
    val entry = dropModuleSourceEntry(rootManager, 1).single() as JdkOrderEntry
    assertThat(entry.isValid).isTrue()
    assertThat(entry.jdk).isEqualTo(sdk)
    assertThat(rootManager.isSdkInherited).isFalse()
    assertThat(rootManager.sdk).isEqualTo(sdk)
  }

  @Test
  fun `rename project sdk`() {
    val sdk = projectFixture.get().addSdk("foo", disposableFixture.get())
    runWriteActionAndWait { ProjectRootManager.getInstance(projectFixture.get()).projectSdk = sdk }
    val model = createModifiableModel(module)
    model.inheritSdk()
    commitModifiableRootModel(model)
    
    renameSdk(sdk, "baz")
    val rootManager = ModuleRootManager.getInstance(module)
    val entry = dropModuleSourceEntry(rootManager, 1).single() as JdkOrderEntry
    assertThat(entry.isValid).isTrue()
    assertThat(entry.jdkName).isEqualTo("baz")
    assertThat(entry.jdk).isEqualTo(sdk)
    assertThat(rootManager.isSdkInherited).isTrue()
    assertThat(rootManager.sdk).isEqualTo(sdk)
  }

  @Test
  fun `set module sdk from accessor`() {
    val sdk = projectFixture.get().createSdk("my sdk")
    val model = createModifiableModel(module, object : RootConfigurationAccessor() {
      override fun getSdk(existing: Sdk?, sdkName: String?): Sdk? {
        return if (sdkName == "my sdk") sdk else existing
      }
    })
    model.setInvalidSdk("my sdk", SimpleJavaSdkType.getInstance().name)
    assertThat(model.sdk).isEqualTo(sdk)
    assertThat(model.sdkName).isEqualTo("my sdk")
    val committed = commitModifiableRootModel(model)
    assertThat(committed.isSdkInherited).isFalse()
    assertThat(committed.sdk).isNull()
    projectFixture.get().addSdk(sdk, disposableFixture.get())
    assertThat(committed.sdk).isEqualTo(sdk)
  }

  @Test
  fun `set project sdk from accessor`() {
    val sdk = projectFixture.get().createSdk("my sdk")
    val model = createModifiableModel(module, object : RootConfigurationAccessor() {
      override fun getProjectSdk(project: Project): Sdk = sdk
      override fun getProjectSdkName(project: Project): String = "my sdk"
    })
    model.inheritSdk()
    assertThat(model.sdk).isEqualTo(sdk)
    assertThat(model.sdkName).isEqualTo("my sdk")
    val committed = commitModifiableRootModel(model)
    assertThat(committed.isSdkInherited).isTrue()
    assertThat(committed.sdk).isNull()
    projectFixture.get().addSdk(sdk, disposableFixture.get())
    runWriteActionAndWait { ProjectRootManager.getInstance(projectFixture.get()).projectSdk = sdk }
    assertThat(committed.sdk).isEqualTo(sdk)
  }

  @Test
  fun `set project sdk from accessor by name`() {
    val sdk = projectFixture.get().createSdk("my sdk")
    val model = createModifiableModel(module, object : RootConfigurationAccessor() {
      override fun getProjectSdkName(project: Project): String = "my sdk"
    })
    model.inheritSdk()
    assertThat(model.sdk).isNull()
    assertThat(model.sdkName).isEqualTo("my sdk")
    val committed = commitModifiableRootModel(model)
    assertThat(committed.isSdkInherited).isTrue()
    assertThat(committed.sdk).isNull()
    projectFixture.get().addSdk(sdk, disposableFixture.get())
    runWriteActionAndWait { ProjectRootManager.getInstance(projectFixture.get()).projectSdk = sdk }
    assertThat(committed.sdk).isEqualTo(sdk)
  }

  private fun renameSdk(sdk: Sdk, newName: String) {
    val clone = sdk.clone()
    val modificator = clone.sdkModificator
    modificator.name = newName

    runWriteActionAndWait {
      modificator.commitChanges()
      ProjectJdkTable.getInstance().updateJdk(sdk, clone)
    }
  }
}