package com.intellij.settingsSync.core

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.util.Disposer
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.productMode.ProductMode
import com.intellij.platform.settings.v2.OS
import com.intellij.platform.settings.v2.PER_OS_SETTINGS
import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.platform.settings.v2.SettingsKey
import com.intellij.platform.settings.v2.SettingsSyncCategory
import com.intellij.platform.settings.v2.SettingsValue.IntValue
import com.intellij.platform.settings.v2.SettingsValue.StringValue
import com.intellij.platform.settings.v2.impl.AppSettingsTransfer
import com.intellij.platform.settings.v2.impl.AppTeamLayerPort
import com.intellij.platform.settings.v2.impl.SettingsKeyRegistry
import com.intellij.platform.settings.v2.impl.SettingsValuePath
import com.intellij.platform.settings.v2.settingsSync.AppSettingsSync
import com.intellij.platform.settings.v2.settingsSync.SyncedAppSettings
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Checks the sync of the application values of settings v2 through the Settings Sync core, with the real vault, the
 * real provider of the module `intellij.platform.settings.v2.settingsSync` and a mock server.
 *
 * The tests of the module share one application and one application layer of settings v2. So a test here removes the
 * values of its keys after itself. Otherwise the provider would give a state in the tests of the other classes.
 */
internal class SettingsV2SyncTest : SettingsSyncRealIdeTestBase() {
  companion object {
    private val uiKey = SettingsKey("test.settingsV2Sync.ui", default = "def", syncCategory = SettingsSyncCategory.UI)
    private val codeKey = SettingsKey("test.settingsV2Sync.code", default = 13, syncCategory = SettingsSyncCategory.CODE)
    private val noneKey = SettingsKey("test.settingsV2Sync.none", default = "def")
    private val perOsKey = SettingsKey("test.settingsV2Sync.perOs", default = "def", storageKey = PER_OS_SETTINGS,
                                       syncCategory = SettingsSyncCategory.KEYMAP)
    private val keys = listOf(uiKey, codeKey, noneKey, perOsKey)

    private val ui = SettingsValuePath(uiKey.identity)
    private val code = SettingsValuePath(codeKey.identity)
    private val none = SettingsValuePath(noneKey.identity)
    private val perOs = SettingsValuePath(PER_OS_SETTINGS.identity, OS[SettingsContext.app()], perOsKey.identity)
    private val otherOs = SettingsValuePath(PER_OS_SETTINGS.identity, "another-os", perOsKey.identity)
  }

  private val app = SettingsContext.app()
  private val port get() = AppTeamLayerPort.getInstance()
  private val providerFile get() = settingsSyncStorage / ".metainfo" / SyncedAppSettings.PROVIDER_ID / "app.settings.jsonl"

  @BeforeEach
  fun prepareKeys(): Unit = timeoutRunBlocking {
    val registry = SettingsKeyRegistry.getInstance()
    for (key in keys) assertTrue(registry.register(key, PluginManagerCore.CORE_ID)) { key.identity }
    AppSettingsSync.getInstance().setReportDelayForTests(50.milliseconds, disposable)
    removeStoredValues()
  }

  /** Stops the sync first, so the removal of the values is no change that the provider reports. */
  @AfterEach
  fun removeValues(): Unit = timeoutRunBlocking {
    startedBridge?.let {
      it.waitForAllExecuted()
      it.stop()
    }
    removeStoredValues()
  }

  /**
   * Returns the bridge, or `null` in a test that did not start the sync. The base class sets `bridge` only in
   * `initSettingsSync`, and a subclass cannot ask whether a `lateinit` property of its base class is set.
   */
  private val startedBridge: SettingsSyncBridge?
    get() = try {
      bridge
    }
    catch (_: UninitializedPropertyAccessException) {
      null
    }

  private suspend fun removeStoredValues() {
    val paths = listOf(ui, code, none, perOs, otherOs)
    port.update { layer -> paths.fold(layer) { result, path -> AppSettingsTransfer.withoutValue(result, path) } }
  }

  @Test
  fun `the provider of settings v2 is registered`() {
    val provider = SettingsProvider.SETTINGS_PROVIDER_EP.extensionList.find { it.id == SyncedAppSettings.PROVIDER_ID }

    assertNotNull(provider, "The module intellij.platform.settings.v2.settingsSync does not register its provider")
    assertEquals("app.settings.jsonl", provider!!.fileName)
  }

  @Test
  fun `the sync stores no state of settings v2 while no key with a category holds a value`() = timeoutRunBlockingAndStopBridge {
    noneKey[app] = "local"

    initSettingsSync()

    // With nothing to sync, the start of the sync pushes no snapshot at all, so the server can hold none.
    assertNull(serverSettings())
    assertTrue(!providerFile.exists()) { "The settings log has $providerFile" }
  }

  @Test
  fun `the start of the sync pushes the values of the keys with a category`() = timeoutRunBlockingAndStopBridge {
    uiKey[app] = "dark"
    codeKey[app] = 13
    noneKey[app] = "local"

    initSettingsSync()

    assertEquals(settings(ui to "\"dark\""), serverSettings())
    assertFileWithContent("""{"path":["${uiKey.identity}"],"value":"dark"}""" + "\n", providerFile)
  }

  @Test
  fun `a remote development host does not send local values of settings v2 keys`() = timeoutRunBlockingAndStopBridge {
    application.replaceService(IdeProductMode::class.java, object : IdeProductMode {
      override val currentMode: ProductMode = ProductMode.BACKEND
    }, disposable)
    uiKey[app] = "dark"

    initSettingsSync()
    bridge.waitForAllExecuted()

    assertNull(serverSettings())
    assertTrue(!providerFile.exists()) { "The settings log has $providerFile" }

    uiKey[app] = "light"
    delay(200.milliseconds)
    bridge.waitForAllExecuted()

    assertNull(serverSettings())
    assertTrue(!providerFile.exists()) { "The settings log has $providerFile" }
  }

  @Test
  fun `a local change after the start of the sync reaches the server`() = timeoutRunBlockingAndStopBridge {
    initSettingsSync()

    uiKey[app] = "dark"
    awaitServerSettings(settings(ui to "\"dark\""))

    codeKey[app] = 16
    awaitServerSettings(settings(ui to "\"dark\"", code to "16"))
  }

  @Test
  fun `a change of the categories leads to a report`() = timeoutRunBlockingAndStopBridge {
    val sync = separateSync()
    val reports = countReports()
    SettingsSyncSettings.getInstance().setCategoryEnabled(SettingsCategory.UI, false)

    sync.collect(settings(ui to "\"from the server\""))
    delay(200.milliseconds)
    assertEquals(0, reports.get())
    assertEquals("def", uiKey[app])

    SettingsSyncSettings.getInstance().setCategoryEnabled(SettingsCategory.UI, true)
    SettingsSyncEvents.getInstance().fireCategoriesChanged()
    waitUntil("Waiting for a report after the category change") { reports.get() > 0 }

    sync.collect(sync.knownSettings())
    assertEquals("from the server", uiKey[app])
  }

  @Test
  fun `the provider starts listening to the layer at the first collect`() = timeoutRunBlockingAndStopBridge {
    val sync = separateSync()
    val reports = countReports()

    uiKey[app] = "before the first collect"
    delay(200.milliseconds)
    assertEquals(0, reports.get())

    sync.collect(null)
    uiKey[app] = "after the first collect"
    waitUntil("Waiting for a report after the first collect") { reports.get() > 0 }
  }

  @Test
  fun `a reset to the default removes the entry on the server`() = timeoutRunBlockingAndStopBridge {
    uiKey[app] = "dark"
    codeKey[app] = 16
    initSettingsSync()
    assertEquals(settings(ui to "\"dark\"", code to "16"), serverSettings())

    uiKey[app] = "def"

    awaitServerSettings(settings(code to "16"))
  }

  @Test
  fun `a value of the server reaches the key, and a key with no category keeps its value`() = timeoutRunBlockingAndStopBridge {
    noneKey[app] = "local"
    prepareServerSettings(settings(ui to "\"of the server\"", code to "16", none to "\"of the server\""))

    initSettingsSync()
    syncSettingsAndWait()

    assertEquals(listOf("of the server", 16, "local"), listOf(uiKey[app], codeKey[app], noneKey[app]))
    assertEquals(StringValue("of the server"), port.read()[uiKey])
  }

  @Test
  fun `an apply writes this OS slot and keeps another OS slot`() = timeoutRunBlockingAndStopBridge {
    val incoming = settings(perOs to "\"this OS value\"", otherOs to "\"another OS value\"")
    prepareServerSettings(incoming)

    initSettingsSync()
    syncSettingsAndWait()

    assertEquals("this OS value", perOsKey[app])
    assertEquals(incoming, serverSettings())
  }

  @Test
  fun `an entry that the server lost removes the stored value`() = timeoutRunBlockingAndStopBridge {
    uiKey[app] = "dark"
    codeKey[app] = 16
    initSettingsSync()
    assertEquals(settings(ui to "\"dark\"", code to "16"), serverSettings())

    prepareServerSettings(settings(code to "18"))
    syncSettingsAndWait()

    assertEquals(listOf("def", 18), listOf(uiKey[app], codeKey[app]))
    assertNull(port.read()[uiKey])
    assertEquals(IntValue(18), port.read()[codeKey])
  }

  @Test
  fun `the changes of different keys on this device and on another one are both kept`() = timeoutRunBlockingAndStopBridge {
    uiKey[app] = "old"
    codeKey[app] = 16
    initSettingsSync()
    assertEquals(settings(ui to "\"old\"", code to "16"), serverSettings())

    prepareServerSettings(settings(ui to "\"old\"", code to "18"))
    uiKey[app] = "changed here"

    awaitServerSettings(settings(ui to "\"changed here\"", code to "18")) { syncSettingsAndWait() }
    assertEquals(listOf("changed here", 18), listOf(uiKey[app], codeKey[app]))
  }

  @Test
  fun `the changes of different keys are both kept when the bridge gets the local change first`() = timeoutRunBlockingAndStopBridge {
    uiKey[app] = "old"
    codeKey[app] = 16
    initSettingsSync()
    assertEquals(settings(ui to "\"old\"", code to "16"), serverSettings())

    prepareServerSettings(settings(ui to "\"old\"", code to "18"))
    uiKey[app] = "changed here"

    // No sync request here: the push of the local change is rejected, and then the bridge takes the server state and merges.
    awaitServerSettings(settings(ui to "\"changed here\"", code to "18"))
    assertEquals(listOf("changed here", 18), listOf(uiKey[app], codeKey[app]))
  }

  @Test
  fun `the change of this device wins when another device changed the same key`() = timeoutRunBlockingAndStopBridge {
    uiKey[app] = "old"
    initSettingsSync()
    assertEquals(settings(ui to "\"old\""), serverSettings())

    prepareServerSettings(settings(ui to "\"changed there\""))
    uiKey[app] = "changed here"

    // No sync request here: the push of the local change is rejected, and then the bridge takes the server state and merges.
    awaitServerSettings(settings(ui to "\"changed here\""))
    assertEquals("changed here", uiKey[app])
  }

  @Test
  fun `a key of a category that is off keeps its value, and the server keeps its entry`() = timeoutRunBlockingAndStopBridge {
    SettingsSyncSettings.getInstance().setCategoryEnabled(SettingsCategory.UI, false)
    uiKey[app] = "local"
    prepareServerSettings(settings(ui to "\"of the server\"", code to "16"))

    initSettingsSync()
    syncSettingsAndWait()
    assertEquals(listOf("local", 16), listOf(uiKey[app], codeKey[app]))

    codeKey[app] = 18

    awaitServerSettings(settings(ui to "\"of the server\"", code to "18"))
    assertEquals("local", uiKey[app])
  }

  @Test
  fun `a start of the sync with the settings of the server replaces the values of this device`() = timeoutRunBlockingAndStopBridge {
    uiKey[app] = "local"
    codeKey[app] = 16
    noneKey[app] = "local"
    val snapshot = settingsSnapshot { provided(SyncedAppSettings.PROVIDER_ID, settings(ui to "\"of the server\"")) }
    remoteCommunicator.prepareFileOnServer(snapshot)

    initSettingsSync(SettingsSyncBridge.InitMode.TakeFromServer(SyncSettingsEvent.CloudChange(snapshot, null)))

    assertEquals(listOf("of the server", 13, "local"), listOf(uiKey[app], codeKey[app], noneKey[app]))
    assertNull(port.read()[codeKey])
    syncSettingsAndWait()
    assertEquals(settings(ui to "\"of the server\""), serverSettings())
  }

  @Test
  fun `a start of the sync with the settings of a server that has no state of settings v2 keeps the values of this device`() = timeoutRunBlockingAndStopBridge {
    uiKey[app] = "local"
    codeKey[app] = 16
    // The snapshot of an older IDE version holds XML files only. No component of this IDE has this file.
    val snapshot = settingsSnapshot { fileState("options/test.settingsV2Sync.xml", "<application/>") }
    remoteCommunicator.prepareFileOnServer(snapshot)

    initSettingsSync(SettingsSyncBridge.InitMode.TakeFromServer(SyncSettingsEvent.CloudChange(snapshot, null)))

    assertEquals(listOf("local", 16), listOf(uiKey[app], codeKey[app]))

    codeKey[app] = 18

    awaitServerSettings(settings(ui to "\"local\"", code to "18")) { syncSettingsAndWait() }
  }

  private fun settings(vararg entries: Pair<SettingsValuePath, String>): SyncedAppSettings = SyncedAppSettings(TreeMap(entries.toMap()))

  private fun prepareServerSettings(settings: SyncedAppSettings) {
    remoteCommunicator.prepareFileOnServer(settingsSnapshot { provided(SyncedAppSettings.PROVIDER_ID, settings) })
  }

  private fun serverSettings(): SyncedAppSettings? =
    remoteCommunicator.getVersionOnServer()?.settingsFromProviders?.get(SyncedAppSettings.PROVIDER_ID) as SyncedAppSettings?

  /**
   * Waits until the server holds [expected]. The provider reports a local change after a delay, and the bridge then
   * handles the report in its queue, so the test polls.
   *
   * @param beforeCheck runs before each check, for example to ask for a sync
   */
  private suspend fun awaitServerSettings(expected: SyncedAppSettings, beforeCheck: suspend () -> Unit = {}) {
    waitUntil({ "The server holds ${serverSettings()}, and not $expected" }, 20.seconds) {
      beforeCheck()
      bridge.waitForAllExecuted()
      serverSettings() == expected
    }
  }

  private suspend fun syncSettingsAndWait() {
    SettingsSyncEvents.getInstance().fireSettingsChanged(SyncSettingsEvent.SyncRequest)
    bridge.waitForAllExecuted()
    waitUntil("Waiting for queue to finish processing") {
      bridge.queueSize == 0
    }
  }

  private suspend fun CoroutineScope.separateSync(): AppSettingsSync {
    val settings = SettingsSyncSettings.getInstance()
    settings.syncEnabled = false
    AppSettingsSync.getInstance().setReportDelayForTests(1.hours, disposable)
    delay(200.milliseconds)
    settings.syncEnabled = true

    val job = SupervisorJob()
    val sync = AppSettingsSync(CoroutineScope(coroutineContext + job))
    Disposer.register(disposable, sync)
    Disposer.register(sync) { job.cancel() }
    sync.setReportDelayForTests(50.milliseconds, disposable)
    return sync
  }

  private fun countReports(): AtomicInteger {
    val reports = AtomicInteger()
    SettingsSyncEvents.getInstance().addListener(object : SettingsSyncEventListener {
      override fun settingChanged(event: SyncSettingsEvent) {
        if (event is SyncSettingsEvent.ProviderChange && event.providerId == SyncedAppSettings.PROVIDER_ID) {
          reports.incrementAndGet()
        }
      }
    }, disposable)
    return reports
  }
}
