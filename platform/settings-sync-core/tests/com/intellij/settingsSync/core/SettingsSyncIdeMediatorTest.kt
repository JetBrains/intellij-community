package com.intellij.settingsSync.core

import com.intellij.configurationStore.ComponentStoreImpl
import com.intellij.configurationStore.StateStorageManager
import com.intellij.configurationStore.getFileRelativeToRootConfig
import com.intellij.configurationStore.getStateSpec
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.impl.stores.stateStore
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.registerComponentInstance
import com.intellij.testFramework.rules.InMemoryFsExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.pathString

@OptIn(ExperimentalCoroutinesApi::class)
@TestApplication
class SettingsSyncIdeMediatorTest {
  private lateinit var testScope: TestScope

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun setUp() {
    testScope = TestScope(StandardTestDispatcher(TestCoroutineScheduler()))
  }

  @JvmField @RegisterExtension
  val memoryFs = InMemoryFsExtension()

  @Test
  fun `process children with subfolders`() {
    val rootConfig = memoryFs.fs.getPath("/appConfig")
    val componentStore = object : ComponentStoreImpl() {
      override val storageManager: StateStorageManager
        get() = TODO("Not yet implemented")

      override fun setPath(path: Path) {
        TODO("Not yet implemented")
      }
    }
    val mediator = SettingsSyncIdeMediatorImpl(componentStore = componentStore, rootConfig = rootConfig, enabledCondition = { true })

    val fileTypes = rootConfig.resolve("filetypes")
    val code = fileTypes.resolve("code").createDirectories()
    code.resolve("myTemplate.kt").createFile()

    val visited = HashSet<String>()
    mediator.processChildren(
      path = fileTypes.pathString,
      roamingType = RoamingType.DEFAULT,
      filter = { true },
      processor = { name, _, _ ->
        visited += name
        true
      },
    )

    assertThat(visited).containsExactlyInAnyOrder("myTemplate.kt")
  }

  @Test
  fun `respect SettingSyncState`() {
    val rootConfig = memoryFs.fs.getPath("/appconfig")
    val componentStore = object : ComponentStoreImpl() {
      override val storageManager: StateStorageManager
        get() = ApplicationManager.getApplication().stateStore.storageManager

      override fun setPath(path: Path) {
        TODO("Not yet implemented")
      }
    }
    val mediator = SettingsSyncIdeMediatorImpl(componentStore, rootConfig, { true })
    val metaInfo = SettingsSnapshot.MetaInfo(Instant.now(), null)
    val settingsSyncXmlState = FileState.Modified("options/settingsSync.xml", """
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
  </component>
</application>      
    """.trimIndent().toByteArray())
    val snapshot = SettingsSnapshot(metaInfo, setOf(settingsSyncXmlState), null, emptyMap(), emptySet())
    val syncState = SettingsSyncStateHolder(SettingsSyncSettings.State())
    syncState.syncEnabled = true
    syncState.setCategoryEnabled(SettingsCategory.CODE, false)
    syncState.setSubcategoryEnabled(SettingsCategory.PLUGINS, "IdeaVIM", false)
    testScope.launch {
      mediator.applyToIde(snapshot, syncState)
    }
    testScope.runCurrent()
    Assertions.assertTrue(SettingsSyncSettings.getInstance().syncEnabled)
    Assertions.assertFalse(SettingsSyncSettings.getInstance().migrationFromOldStorageChecked)
    Assertions.assertFalse(SettingsSyncSettings.getInstance().isCategoryEnabled(SettingsCategory.CODE))
    Assertions.assertTrue(SettingsSyncSettings.getInstance().isCategoryEnabled(SettingsCategory.UI))
    Assertions.assertTrue(SettingsSyncSettings.getInstance().isCategoryEnabled(SettingsCategory.SYSTEM))

    Assertions.assertTrue(SettingsSyncSettings.getInstance().isSubcategoryEnabled(SettingsCategory.PLUGINS, "org.vlang"))
    Assertions.assertFalse(SettingsSyncSettings.getInstance().isSubcategoryEnabled(SettingsCategory.PLUGINS, "IdeaVIM"))
  }

  @TestFor(issues = ["IDEA-324914"])
  @Test
  fun `process files2apply last`() {
    val componentManager = ApplicationManager.getApplication()
    val rootConfig = memoryFs.fs.getPath("/IDEA-324914/appConfig")
    val componentStore = object : ComponentStoreImpl() {
      override val storageManager: StateStorageManager
        get() = ApplicationManager.getApplication().stateStore.storageManager

      override fun setPath(path: Path) {
        TODO("Not yet implemented")
      }
    }
    val callbackCalls = mutableListOf<String>()
    val firstComponent = FirstComponent({ callbackCalls.add("First") })
    componentManager.registerComponentInstance(FirstComponent::class.java, firstComponent, disposable)
    runBlocking(Dispatchers.Default) {
      componentStore.initComponent(firstComponent, null, PluginManagerCore.CORE_ID)
    }
    componentStore.storageManager.getStateStorage(getStateSpec(FirstComponent::class.java)!!.storages[0]).createSaveSessionProducer()

    val secondComponent = SecondComponent({ callbackCalls.add("Second") })
    componentManager.registerComponentInstance(SecondComponent::class.java, secondComponent, disposable)
    runBlocking(Dispatchers.Default) {
      componentStore.initComponent(secondComponent, null, PluginManagerCore.CORE_ID)
    }
    componentStore.storageManager.getStateStorage(getStateSpec(SecondComponent::class.java)!!.storages[0]).createSaveSessionProducer()

    val mediator = SettingsSyncIdeMediatorImpl(componentStore = componentStore, rootConfig = rootConfig) { true }
    val metaInfo = SettingsSnapshot.MetaInfo(Instant.now(), null)
    val snapshot = SettingsSnapshot(metaInfo, setOf(FileState.Modified("options/first.xml", """
      <application>
  <component name="FirstComponent">
    <option name="strg" value="aaa" />
  </component>
  </application>
    """.trimIndent().toByteArray()), FileState.Modified("options/second.xml", """
      <application>
  <component name="SecondComponent">
    <option name="intt" value="1" />
  </component>
  </application>
    """.trimIndent().toByteArray())), null, emptyMap(), emptySet())
    val syncState = SettingsSyncStateHolder(SettingsSyncSettings.State())
    syncState.syncEnabled = true
    try {
      mediator.activateStreamProvider()
      testScope.launch {
        mediator.applyToIde(snapshot, syncState)
      }
      testScope.runCurrent()
      Assertions.assertEquals(2, callbackCalls.size)
      Assertions.assertEquals("First", callbackCalls[0])
      Assertions.assertEquals("Second", callbackCalls[1])
      callbackCalls.clear()
      mediator.files2applyLast.add("first.xml")
      val newSnapshot = SettingsSnapshot(metaInfo, setOf(FileState.Modified("options/first.xml", """
      <application>
  <component name="FirstComponent">
    <option name="strg" value="bbb" />
  </component>
  </application>
    """.trimIndent().toByteArray()), FileState.Modified("options/second.xml", """
      <application>
  <component name="SecondComponent">
    <option name="intt" value="2" />
  </component>
  </application>
    """.trimIndent().toByteArray())), null, emptyMap(), emptySet())
      testScope.launch {
        mediator.applyToIde(newSnapshot, syncState)
      }
      testScope.runCurrent()
      Assertions.assertEquals(2, callbackCalls.size)
      Assertions.assertEquals("Second", callbackCalls[0])
      Assertions.assertEquals("First", callbackCalls[1])
    } finally {
      mediator.files2applyLast.remove("first.xml")
      mediator.removeStreamProvider()
    }
  }


  @State(
    name = "FirstComponent",
    storages = [Storage("first.xml")],
    category = SettingsCategory.SYSTEM
  )
  internal class FirstComponent(private val loadStateCallback: ()->Unit) : PersistentStateComponent<FirstComponent.FirstState>{

    var internalState = FirstState()
    data class FirstState(
      @JvmField
      var strg: String = ""
    )

    override fun getState(): FirstState {
      return internalState
    }

    override fun loadState(state: FirstState) {
      this.internalState = state
      if (loadStateCallback != null){
        loadStateCallback()
      }
    }
  }

  @TestFor(issues = ["IJPL-222935"])
  @Test
  fun `getFileRelativeToRootConfig prepends options for environment-specific file specs`() {
    // Plain option files (no slash) → options/ prefix added
    assertThat(getFileRelativeToRootConfig("jdk.table.xml")).isEqualTo("options/jdk.table.xml")
    assertThat(getFileRelativeToRootConfig("applicationLibraries.xml")).isEqualTo("options/applicationLibraries.xml")
    assertThat(getFileRelativeToRootConfig("editor.xml")).isEqualTo("options/editor.xml")

    // Environment-specific subdirectory prefix → options/ prefix must be added too
    assertThat(getFileRelativeToRootConfig("WSL-Ubuntu/jdk.table.xml")).isEqualTo("options/WSL-Ubuntu/jdk.table.xml")
    assertThat(getFileRelativeToRootConfig("WSL-Ubuntu/applicationLibraries.xml")).isEqualTo("options/WSL-Ubuntu/applicationLibraries.xml")

    // Schema paths (folder/file that is not an env-specific options file) → returned as-is
    assertThat(getFileRelativeToRootConfig("keymaps/my_keymap.xml")).isEqualTo("keymaps/my_keymap.xml")
  }

  @State(
    name = "SecondComponent",
    storages = [Storage("second.xml")],
    category = SettingsCategory.SYSTEM
  )
  internal class SecondComponent(private val loadStateCallback: ()->Unit) : PersistentStateComponent<SecondComponent.SecondState>{

    var internalState = SecondState()
    data class SecondState(
      @JvmField
      var intt: Int = 0
    )

    override fun getState(): SecondState {
      return internalState
    }

    override fun loadState(state: SecondState) {
      this.internalState = state
      if (loadStateCallback != null){
        loadStateCallback()
      }
    }
  }
}
