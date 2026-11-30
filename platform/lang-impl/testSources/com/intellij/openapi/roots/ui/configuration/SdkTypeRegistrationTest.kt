// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.ui.configuration

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.ExtensionPointPriorityListener
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.projectRoots.AdditionalDataConfigurable
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkAdditionalData
import com.intellij.openapi.projectRoots.SdkModel
import com.intellij.openapi.projectRoots.SdkModificator
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.projectRoots.impl.SdkBridge
import com.intellij.openapi.projectRoots.impl.UnknownSdkType
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.LoggedErrorProcessor
import org.jdom.Element
import java.nio.file.Path

class SdkTypeRegistrationTest : HeavyPlatformTestCase() {
  fun `test unregister sdk type and register again`() {
    val sdkTable = ProjectJdkTable.getInstance()
    runWithRegisteredType {
      val sdk = sdkTable.createSdk("foo", MockSdkType.getInstance())
      val modificator = sdk.sdkModificator
      modificator.sdkAdditionalData = MockSdkAdditionalData("bar")
      runWriteAction {
        modificator.commitChanges()
        sdkTable.addJdk(sdk, testRootDisposable)
      }
      assertEquals("foo", assertOneElement(sdkTable.getSdksOfType(MockSdkType.getInstance())).name)
    }

    assertOneElement(sdkTable.getSdksOfType(UnknownSdkType.getInstance("Mock")))

    registerSdkType(testRootDisposable)
    val reloadedSdk = assertOneElement(sdkTable.getSdksOfType(MockSdkType.getInstance()))
    assertEquals("foo", reloadedSdk.name)
  }

  fun testAdditionalDataIsLoadedWhenSdkTypeIsRegistered() {
    val sdk = addSdkWithDataOfUnknownType()
    assertFalse(sdk.sdkAdditionalData is MockSdkAdditionalData)

    registerSdkType(testRootDisposable)

    assertEquals(ADDITIONAL_DATA, assertInstanceOf(sdk.sdkAdditionalData, MockSdkAdditionalData::class.java).data)
  }

  fun testAdditionalDataIsEmptyWhenRegisteredSdkTypeFailsToLoadIt() {
    val sdk = addSdkWithDataOfUnknownType()

    LoggedErrorProcessor.executeAndReturnLoggedError {
      registerSdkType(testRootDisposable, MockSdkType(failsToLoad = true))
    }

    assertNull(sdk.sdkAdditionalData)
  }

  fun testAdditionalDataIsLoadedAgainAfterReadDuringSdkTypeRegistration() {
    val sdk = addSdkWithDataOfUnknownType()
    val sdkType = MockSdkType(dataSuffix = EARLY_DATA_SUFFIX)
    SdkType.EP_NAME.point.addExtensionPointListener(object : ExtensionPointListener<SdkType>, ExtensionPointPriorityListener {
      override fun extensionAdded(extension: SdkType, pluginDescriptor: PluginDescriptor) {
        assertEquals(ADDITIONAL_DATA + EARLY_DATA_SUFFIX, assertInstanceOf(sdk.sdkAdditionalData, MockSdkAdditionalData::class.java).data)
        sdkType.dataSuffix = ""
      }
    }, false, testRootDisposable)

    registerSdkType(testRootDisposable, sdkType)

    assertEquals(ADDITIONAL_DATA, assertInstanceOf(sdk.sdkAdditionalData, MockSdkAdditionalData::class.java).data)
  }

  fun testAdditionalDataIsUnloadedWhenSdkTypeIsUnregistered() {
    val sdk = addSdkAndUnregisterItsType()

    assertFalse(sdk.sdkAdditionalData is MockSdkAdditionalData)
  }

  fun testSdkDropsDataOfUnregisteredSdkType() {
    val sdk = addSdkAndUnregisterItsType()

    LeakHunter.checkLeak(sdk, MockSdkAdditionalData::class.java)
  }

  private fun addSdkWithDataOfUnknownType(): Sdk {
    val serializedSdk = Element("jdk")
    runWithRegisteredType {
      val typedSdk = ProjectJdkTable.getInstance().createSdk(SDK_NAME, MockSdkType.getInstance())
      Disposer.register(testRootDisposable, typedSdk as Disposable)
      val modificator = typedSdk.sdkModificator
      modificator.sdkAdditionalData = MockSdkAdditionalData(ADDITIONAL_DATA)
      modificator.applyChangesWithoutWriteAction()
      (typedSdk as SdkBridge).writeExternal(serializedSdk)
    }
    val sdk = ProjectJdkTable.getInstance().createSdk(SDK_NAME, UnknownSdkType.getInstance(MOCK_TYPE_NAME))
    (sdk as SdkBridge).readExternal(serializedSdk)
    runWriteAction {
      ProjectJdkTable.getInstance().addJdk(sdk, testRootDisposable)
    }
    return sdk
  }

  private fun addSdkAndUnregisterItsType(): Sdk {
    val sdkTable = ProjectJdkTable.getInstance()
    val sdk = sdkTable.createSdk(SDK_NAME, UnknownSdkType.getInstance(MOCK_TYPE_NAME))
    runWithRegisteredType {
      val modificator = sdk.sdkModificator
      modificator.sdkAdditionalData = MockSdkAdditionalData(ADDITIONAL_DATA)
      runWriteAction {
        modificator.commitChanges()
        sdkTable.addJdk(sdk, testRootDisposable)
      }
    }
    return sdk
  }

  private fun runWithRegisteredType(action: () -> Unit) {
    val sdkTypeDisposable = Disposer.newDisposable()
    registerSdkType(sdkTypeDisposable)
    try {
      action()
    }
    finally {
      Disposer.dispose(sdkTypeDisposable)
    }
  }

  private fun registerSdkType(disposable: Disposable, sdkType: SdkType = MockSdkType()) {
    val sdkTypeDisposable = Disposer.newDisposable()
    Disposer.register(disposable, Disposable {
      runWriteAction {
        Disposer.dispose(sdkTypeDisposable)
      }
    })
    SdkType.EP_NAME.point.registerExtension(sdkType, sdkTypeDisposable)
  }
}

private const val SDK_NAME = "foo"
private const val MOCK_TYPE_NAME = "Mock"
private const val ADDITIONAL_DATA = "bar"

private const val EARLY_DATA_SUFFIX = " early"

private class MockSdkType(private val failsToLoad: Boolean = false, var dataSuffix: String = "") : SdkType(MOCK_TYPE_NAME) {
  companion object {
    @JvmStatic
    fun getInstance() = findInstance(MockSdkType::class.java)
  }

  override fun suggestHomePath(path: Path): String? = null

  override fun isValidSdkHome(path: String): Boolean = false

  override fun suggestSdkName(currentSdkName: String?, sdkHome: String): String = ""

  override fun createAdditionalDataConfigurable(sdkModel: SdkModel, sdkModificator: SdkModificator): AdditionalDataConfigurable? = null

  override fun getPresentableName(): String = "Mock"

  override fun saveAdditionalData(additionalData: SdkAdditionalData, additional: Element) {
    additional.setAttribute("data", (additionalData as MockSdkAdditionalData).data)
  }

  override fun loadAdditionalData(additional: Element): SdkAdditionalData {
    check(!failsToLoad) { "This SDK type cannot load its additional data" }
    return MockSdkAdditionalData((additional.getAttributeValue("data") ?: "") + dataSuffix)
  }
}

private class MockSdkAdditionalData(var data: String) : SdkAdditionalData