package com.intellij.settingsSync.core

import com.intellij.ide.GeneralSettings
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.productMode.ProductMode
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.registerExtension
import com.intellij.testFramework.replaceService
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.div
import kotlin.io.path.exists

internal class SettingsProviderTest : SettingsSyncRealIdeTestBase() {

  private lateinit var settingsProvider: TestSettingsProvider

  @BeforeEach
  internal fun initFields() {
    settingsProvider = TestSettingsProvider()
    application.registerExtension(SettingsProvider.SETTINGS_PROVIDER_EP, settingsProvider, disposable)
  }

  @Test
  fun `settings from provider should be collected`() = timeoutRunBlockingAndStopBridge {
    val ideState = TestState("IDE value")
    settingsProvider.settings = ideState
    initModifyAndSave(GeneralSettings.getInstance()) {
      autoSaveFiles = false
    }

    initSettingsSync()

    val expectedContent = TestSettingsProvider().serialize(ideState)
    assertFileWithContent(expectedContent, settingsSyncStorage / ".metainfo" / settingsProvider.id / settingsProvider.fileName)

    val pushedSnapshot = remoteCommunicator.getVersionOnServer()
    assertNotNull(pushedSnapshot, "Nothing has been pushed")
    pushedSnapshot!!.assertSettingsSnapshot {
      fileState {
        GeneralSettings().withState {
          autoSaveFiles = false
        }
      }
      provided(settingsProvider.id, ideState)
    }
  }

  @Test
  fun `a remote development host sends only settingsSync xml of all files and no provider settings`() = timeoutRunBlockingAndStopBridge {
    application.replaceService(IdeProductMode::class.java, object : IdeProductMode {
      override val currentMode: ProductMode = ProductMode.BACKEND
    }, disposable)
    settingsProvider.settings = TestState("IDE value")
    initModifyAndSave(GeneralSettings.getInstance()) {
      autoSaveFiles = false
    }

    initSettingsSync()
    // the same event as the one of an XML write and of RiderBackendSettingsProvider
    syncSettingsAndWait(SyncSettingsEvent.IdeChange(settingsSnapshot {
      fileState("options/editor.xml", "<application />")
      fileState("options/settingsSync.xml", """
        <application>
          <component name="SettingsSyncSettings">
            <option name="disabledSubcategories">
              <map>
                <entry key="PLUGINS">
                  <value>
                    <list>
                      <option value="org.vlang" />
                    </list>
                  </value>
                </entry>
              </map>
            </option>
            <option name="syncEnabled" value="true" />
          </component>
        </application>
      """.trimIndent())
      provided(settingsProvider.id, TestState("Rider value"))
    }))
    syncSettingsAndWait(SyncSettingsEvent.ProviderChange(settingsProvider.id))

    val pushedSnapshot = remoteCommunicator.getVersionOnServer()
    assertNotNull(pushedSnapshot, "Nothing has been pushed")
    assertEquals(setOf("options/settingsSync.xml"), pushedSnapshot!!.fileStates.mapTo(HashSet()) { it.file })
    assertTrue(pushedSnapshot.settingsFromProviders.isEmpty()) { "The host has pushed ${pushedSnapshot.settingsFromProviders}" }
    val providerFile = settingsSyncStorage / ".metainfo" / settingsProvider.id / settingsProvider.fileName
    assertTrue(!providerFile.exists()) { "The settings log has $providerFile" }
  }

  @Test
  fun `settings from provider changed on another client should be applied`() = timeoutRunBlockingAndStopBridge {
    val state = TestState("Server value")
    remoteCommunicator.prepareFileOnServer(settingsSnapshot {
      provided(settingsProvider.id, state)
    })


    initSettingsSync(SettingsSyncBridge.InitMode.JustInit)
    syncSettingsAndWait()

    val expectedContent = TestSettingsProvider().serialize(state)
    assertFileWithContent(expectedContent, settingsSyncStorage / ".metainfo" / settingsProvider.id / settingsProvider.fileName)
    assertEquals("Server value", settingsProvider.settings!!.property, "Settings from server were not applied")
  }

  @Test
  fun `test merge settings provider settings`() = timeoutRunBlockingAndStopBridge {
    val serverState = TestState(property = "Server value")
    remoteCommunicator.prepareFileOnServer(settingsSnapshot {
      provided(settingsProvider.id, serverState)
    })
    initSettingsSync()

    val localState = TestState(foo = "Local value")
    SettingsSyncEvents.getInstance().fireSettingsChanged(SyncSettingsEvent.IdeChange(settingsSnapshot {
      provided(settingsProvider.id, localState)
    }))

    syncSettingsAndWait()

    val expectedState = TestState(property = "Server value", foo = "Local value")
    assertFileWithContent(TestSettingsProvider().serialize(expectedState),
                          settingsSyncStorage / ".metainfo" / settingsProvider.id / settingsProvider.fileName)
    assertEquals(expectedState, settingsProvider.settings, "Settings were not applied")
  }

  @Test
  fun `settings of a provider that tells about its change should be collected and pushed`() = timeoutRunBlockingAndStopBridge {
    initSettingsSync()

    val ideState = TestState("IDE value")
    settingsProvider.settings = ideState
    syncSettingsAndWait(SyncSettingsEvent.ProviderChange(settingsProvider.id))

    val expectedContent = TestSettingsProvider().serialize(ideState)
    assertFileWithContent(expectedContent, settingsSyncStorage / ".metainfo" / settingsProvider.id / settingsProvider.fileName)

    val pushedSnapshot = remoteCommunicator.getVersionOnServer()
    assertNotNull(pushedSnapshot, "Nothing has been pushed")
    pushedSnapshot!!.assertSettingsSnapshot {
      provided(settingsProvider.id, ideState)
    }
  }

  @Test
  fun `a provider that tells about its change is asked for its settings after the server change that came before`() = timeoutRunBlockingAndStopBridge {
    val logAwareProvider = registerLogAwareProvider()
    initSettingsSync()

    val serverState = TestState("Server value")
    // The bridge handles the events in the order of their arrival.
    SettingsSyncEvents.getInstance().fireSettingsChanged(SyncSettingsEvent.CloudChange(settingsSnapshot {
      provided(logAwareProvider.id, serverState)
    }, null))
    syncSettingsAndWait(SyncSettingsEvent.ProviderChange(logAwareProvider.id))

    assertEquals(listOf(null, serverState), logAwareProvider.recordedStates,
                 "The provider must get the state of the settings log that holds the server change")
    assertEquals(serverState, logAwareProvider.settings, "Settings from server were not applied")
  }

  @Test
  fun `the IDE mediator gives the recorded state of a provider to that provider`() {
    val logAwareProvider = registerLogAwareProvider()
    val recordedState = TestState("Recorded value")
    val ideMediator = SettingsSyncIdeMediatorImpl(componentStore, configDir, enabledCondition = { true })

    ideMediator.getInitialSnapshot(configDir, settingsSnapshot { provided(logAwareProvider.id, recordedState) })
    ideMediator.getInitialSnapshot(configDir, settingsSnapshot { })

    assertEquals(listOf(recordedState, null), logAwareProvider.recordedStates)
  }

  @Test
  fun `a provider gets its state of the settings log at the next start of the sync`() = timeoutRunBlockingAndStopBridge {
    val logAwareProvider = registerLogAwareProvider()
    val ideState = TestState("IDE value")
    logAwareProvider.settings = ideState

    initSettingsSync()
    assertEquals(listOf<TestState?>(null), logAwareProvider.recordedStates, "The settings log holds no state at the first start")

    bridge.waitForAllExecuted()
    // The stop makes the bridge not initialized at once. After a plain switch-off, the queue stops only at its next turn.
    bridge.stop()
    SettingsSyncSettings.getInstance().syncEnabled = true
    bridge.initialize(SettingsSyncBridge.InitMode.JustInit)
    waitUntil("Waiting for the second collection of the IDE settings") {
      logAwareProvider.recordedStates.size == 2
    }

    assertEquals(listOf(null, ideState), logAwareProvider.recordedStates)
  }

  private fun registerLogAwareProvider(): LogAwareSettingsProvider {
    val logAwareProvider = LogAwareSettingsProvider(TestSettingsProvider())
    application.registerExtension(SettingsProvider.SETTINGS_PROVIDER_EP, logAwareProvider, disposable)
    return logAwareProvider
  }

  private suspend fun syncSettingsAndWait(event: SyncSettingsEvent = SyncSettingsEvent.SyncRequest) {
    SettingsSyncEvents.getInstance().fireSettingsChanged(event)
    bridge.waitForAllExecuted()
    timeoutRunBlocking {
      waitUntil("Waiting for queue to finish processing") {
        bridge.queueSize == 0
      }
    }
  }


  @Serializable
  internal data class TestState(
    var property: String? = null,
    var foo: String? = null
  )

  internal class TestSettingsProvider : SettingsProvider<TestState> {

    var settings: TestState? = null
    private val json = Json { prettyPrint = true }

    override val id: String = "test"
    override val fileName: String = "test.json"

    override fun collectCurrentSettings(): TestState? {
      return settings
    }

    override fun applyNewSettings(newSettings: TestState) {
      settings = newSettings
    }

    override fun serialize(settings: TestState): String {
      return json.encodeToString(settings)
    }

    @Throws(Exception::class)
    override fun deserialize(text: String): TestState {
      return json.decodeFromString(text)
    }

    override fun mergeStates(base: TestState?, older: TestState, newer: TestState): TestState {
      val mergedProperty = if (newer.property == null) older.property else newer.property
      val mergedFoo = if (newer.foo == null) older.foo else newer.foo
      return TestState(mergedProperty, mergedFoo)
    }
  }

  /** Records each state of the settings log that the Settings Sync gives to it when it collects the settings of the IDE. */
  internal class LogAwareSettingsProvider(private val delegate: TestSettingsProvider) : SettingsProvider<TestState> by delegate {
    val recordedStates = CopyOnWriteArrayList<TestState?>()

    var settings: TestState? by delegate::settings

    override val id: String = "testLogAware"

    override fun collectCurrentSettings(lastRecorded: TestState?): TestState? {
      recordedStates.add(lastRecorded)
      return delegate.settings
    }
  }
}