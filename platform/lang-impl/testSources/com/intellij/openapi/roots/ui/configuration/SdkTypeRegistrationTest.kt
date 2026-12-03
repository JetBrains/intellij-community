// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.ui.configuration

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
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
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class SdkTypeRegistrationTest {
  private lateinit var testRootDisposable: Disposable

  @BeforeEach
  fun setUp() {
    testRootDisposable = Disposer.newDisposable()
  }

  @AfterEach
  fun tearDown() {
    if (::testRootDisposable.isInitialized) {
      timeoutRunBlocking(context = Dispatchers.EDT) {
        Disposer.dispose(testRootDisposable)
      }
    }
  }

  @Test
  fun `test unregister sdk type and register again`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val sdkTable = ProjectJdkTable.getInstance()
    runWithRegisteredType {
      val sdk = sdkTable.createSdk("foo", MockSdkType.getInstance())
      val modificator = sdk.sdkModificator
      modificator.sdkAdditionalData = MockSdkAdditionalData("bar")
      runWriteAction {
        modificator.commitChanges()
        sdkTable.addJdk(sdk, testRootDisposable)
      }
      val sdks = sdkTable.getSdksOfType(MockSdkType.getInstance())
      assertThat(sdks).hasSize(1)
      assertEquals("foo", sdks.single().name)
    }

    assertThat(sdkTable.getSdksOfType(UnknownSdkType.getInstance("Mock"))).hasSize(1)

    registerSdkType(testRootDisposable)
    val reloadedSdks = sdkTable.getSdksOfType(MockSdkType.getInstance())
    assertThat(reloadedSdks).hasSize(1)
    val reloadedSdk = reloadedSdks.single()
    assertEquals("foo", reloadedSdk.name)
  }

  @Test
  fun testAdditionalDataIsLoadedWhenSdkTypeIsRegistered(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val sdk = addSdkWithDataOfUnknownType()
    assertFalse(sdk.sdkAdditionalData is MockSdkAdditionalData)

    registerSdkType(testRootDisposable)

    assertEquals(ADDITIONAL_DATA, assertInstanceOf(MockSdkAdditionalData::class.java, sdk.sdkAdditionalData).data)
  }

  @Test
  fun testAdditionalDataIsEmptyWhenRegisteredSdkTypeFailsToLoadIt(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val sdk = addSdkWithDataOfUnknownType()

    LoggedErrorProcessor.executeAndReturnLoggedError {
      registerSdkType(testRootDisposable, MockSdkType(failsToLoad = true))
    }

    assertNull(sdk.sdkAdditionalData)
  }

  @Test
  fun testAdditionalDataIsLoadedAgainAfterReadDuringSdkTypeRegistration(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val sdk = addSdkWithDataOfUnknownType()
    val sdkType = MockSdkType(dataSuffix = EARLY_DATA_SUFFIX)
    SdkType.EP_NAME.point.addExtensionPointListener(object : ExtensionPointListener<SdkType>, ExtensionPointPriorityListener {
      override fun extensionAdded(extension: SdkType, pluginDescriptor: PluginDescriptor) {
        assertEquals(ADDITIONAL_DATA + EARLY_DATA_SUFFIX, assertInstanceOf(MockSdkAdditionalData::class.java, sdk.sdkAdditionalData).data)
        sdkType.dataSuffix = ""
      }
    }, false, testRootDisposable)

    registerSdkType(testRootDisposable, sdkType)

    assertEquals(ADDITIONAL_DATA, assertInstanceOf(MockSdkAdditionalData::class.java, sdk.sdkAdditionalData).data)
  }

  @Test
  fun testAdditionalDataIsUnloadedWhenSdkTypeIsUnregistered(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val sdk = addSdkAndUnregisterItsType()

    assertFalse(sdk.sdkAdditionalData is MockSdkAdditionalData)
  }

  @Test
  fun testSdkDropsDataOfUnregisteredSdkType(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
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