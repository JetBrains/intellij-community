// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.projectRoots.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager.DEFAULT_EXT
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.project.ProjectBundle
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.projectRoots.SdkTypeId
import com.intellij.openapi.util.Disposer
import com.intellij.platform.eel.EelMachine
import com.intellij.platform.workspace.jps.serialization.impl.JpsGlobalEntitiesSerializers
import com.intellij.platform.workspace.storage.InternalEnvironmentName
import com.intellij.workspaceModel.ide.impl.getInternalEnvironmentName
import com.intellij.workspaceModel.ide.legacyBridge.sdk.SdkTableImplementationDelegate
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.jetbrains.jps.model.serialization.JpsGlobalSettingsLoading.SDK_TABLE_COMPONENT_NAME

// This annotation is needed only for support of the "export settings" action
@ApiStatus.Internal
@State(name = SDK_TABLE_COMPONENT_NAME, storages = [Storage(value = JpsGlobalEntitiesSerializers.SDK_FILE_NAME + DEFAULT_EXT)], presentableName = ProjectJdkTableImpl.PresentableNameGetter::class)
open class ProjectJdkTableImpl: ProjectJdkTable(), EnvironmentScopedSdkTableOps {

  private val delegate: SdkTableImplementationDelegate

  private val cachedProjectJdks: MutableMap<String, Sdk> = HashMap()

  init {
    delegate = SdkTableImplementationDelegate.getInstance()

    SdkType.EP_NAME.addExtensionPointListener(object : ExtensionPointListener<SdkType> {
      override fun extensionAdded(extension: SdkType, pluginDescriptor: PluginDescriptor) {
        loadSdkType(extension)
      }

      override fun extensionRemoved(extension: SdkType, pluginDescriptor: PluginDescriptor) {
        forgetSdkType(extension)
      }
    }, null)
  }

  override fun findJdk(name: String): Sdk? = delegate.findSdkByName(name)

  override fun findJdk(name: String, type: String): Sdk? {
    val sdk = findJdk(name)
    if (sdk != null) return sdk
    return getCachedJdkOrTryCreateJdkUsingSystemProperty(name, type, InternalEnvironmentName.Local)
  }

  @ApiStatus.Internal
  override fun findJdk(name: String, eelMachine: EelMachine): Sdk? {
    return delegate.findSdkByName(name, eelMachine)
  }

  @ApiStatus.Internal
  override fun findJdk(name: String, type: String, eelMachine: EelMachine): Sdk? {
    val environmentName = eelMachine.getInternalEnvironmentName()
    val sdk = delegate.findSdkByName(name, eelMachine)
    if (sdk != null) return sdk
    return getCachedJdkOrTryCreateJdkUsingSystemProperty(name, type, environmentName)
  }

  private fun getCachedJdkOrTryCreateJdkUsingSystemProperty(name: String, type: String, environmentName: InternalEnvironmentName): Sdk? {
    val uniqueName = "$type.$name"
    val sdk = cachedProjectJdks[uniqueName]
    if (sdk != null) return sdk
    return when (environmentName) {
      InternalEnvironmentName.Local -> {
        val sdkPath = System.getProperty("jdk.$name")
        if (sdkPath == null) return null

        val sdkType = SdkType.findByName(type)
        if (sdkType != null && sdkType.isValidSdkHome(sdkPath)) {
          val createdSdk = delegate.createSdk(name, sdkType, sdkPath)
          sdkType.setupSdkPaths(createdSdk)
          cachedProjectJdks[uniqueName] = createdSdk
          return createdSdk
        }
        return null
      }
      is InternalEnvironmentName.Custom -> null
    }
  }

  @ApiStatus.Internal
  override fun createSdk(name: String, sdkType: SdkTypeId, eelMachine: EelMachine): Sdk {
    return delegate.createSdk(name, sdkType, eelMachine.getInternalEnvironmentName())
  }

  override fun getAllJdks(): Array<Sdk> = delegate.getAllSdks().toTypedArray()

  override fun getSdksOfType(type: SdkTypeId): List<Sdk> = delegate.getAllSdks().filter { it.sdkType.name == type.name }

  override fun addJdk(sdk: Sdk) {
    ApplicationManager.getApplication().assertWriteAccessAllowed()
    delegate.addNewSdk(sdk)
  }

  override fun removeJdk(sdk: Sdk) {
    ApplicationManager.getApplication().assertWriteAccessAllowed()
    delegate.removeSdk(sdk)
    if (sdk is Disposable) {
      Disposer.dispose(sdk)
    }
  }

  override fun updateJdk(originalSdk: Sdk, modifiedSdk: Sdk) {
    ApplicationManager.getApplication().assertWriteAccessAllowed()
    delegate.updateSdk(originalSdk, modifiedSdk)
  }

  override fun createSdk(name: String, sdkType: SdkTypeId): Sdk = delegate.createSdk(name, sdkType, null)

  @TestOnly
  override fun saveOnDisk(): Unit = delegate.saveOnDisk()

  override fun getDefaultSdkType(): SdkTypeId = UnknownSdkType.getInstance("")

  override fun getSdkTypeByName(sdkTypeName: String): SdkTypeId {
    return SdkType.getAllTypeList().firstOrNull { it.name == sdkTypeName } ?: UnknownSdkType.getInstance(sdkTypeName)
  }

  private fun loadSdkType(newSdkType: SdkType) {
    allJdks.forEach { sdk ->
      if (sdk is SdkBridge && sdk.sdkType.name == newSdkType.name) {
        sdk.reloadAdditionalData()
      }
    }
  }

  private fun forgetSdkType(extension: SdkType) {
    val sdkToRemove = hashSetOf<Sdk>()
    allJdks.forEach { sdk ->
      if (sdk is SdkBridge) {
        if (sdk.sdkType.name == extension.name) {
          sdk.reloadAdditionalData()
        }
      }
      else if (sdk.sdkType === extension) {
        //sdk was dynamically added by a plugin, so we can only remove it
        sdkToRemove.add(sdk)
      }
    }
    sdkToRemove.forEach { sdk ->
      ApplicationManager.getApplication().messageBus.syncPublisher(JDK_TABLE_TOPIC).jdkRemoved(sdk)
      removeJdk(sdk)
    }
  }

  internal class PresentableNameGetter : State.NameGetter() {
    override fun get(): String = ProjectBundle.message("sdk.table.settings")
  }
}
