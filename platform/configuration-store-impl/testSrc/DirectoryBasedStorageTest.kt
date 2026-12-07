// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteActionListener
import com.intellij.openapi.application.ex.ApplicationEx
import com.intellij.openapi.components.MainConfigurationStateSplitter
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.platform.settings.SettingsController
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.LineSeparator
import kotlinx.coroutines.runBlocking
import org.jdom.Element
import org.junit.jupiter.api.Test
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

@TestApplication
class DirectoryBasedStorageTest {
  private val tempDirFixture = tempPathFixture()
  private val tempDir get() = tempDirFixture.get()

  @Test
  fun readEmptyFile() {
    val dir = tempDir.resolve("dir")
    dir.createDirectories().resolve("empty.xml").writeBytes(ByteArray(0))
    DirectoryBasedStorage(dir, TestStateSplitter()).loadData()
  }

  @Test
  fun saveThroughVfs(): Unit = runBlocking<Unit> {
    val dir = tempDir.resolve("dir")
    val storage = DirectoryBasedStorage(dir, TestStateSplitter())
    val componentName = "test"

    setStateAndSave(storage, componentName,"""<component name="${componentName}"><sub name="foo"/><sub name="bar"/></component>""")
    assertThat(dir).hasChildren("foo.xml", "bar.xml", "main.xml")
    assertThat(dir.resolve("foo.xml")).hasContent(generateData("foo"))
    assertThat(dir.resolve("bar.xml")).hasContent(generateData("bar"))
    assertThat(dir.resolve("main.xml")).hasContent(generateData("test"))
    val vDir = VirtualFileManager.getInstance().findFileByNioPath(dir)!!
    assertThat(vDir.findChild("foo.xml")!!.contentsToByteArray()).asString(Charsets.UTF_8).isEqualTo(generateData("foo"))

    setStateAndSave(storage, componentName, """<component name="${componentName}"><sub name="bar"/></component>""")
    assertThat(dir).hasChildren("main.xml", "bar.xml")
    assertThat(dir.resolve("bar.xml")).hasContent(generateData("bar"))
    assertThat(dir.resolve("main.xml")).hasContent(generateData("test"))
    assertThat(vDir.findChild("foo.xml")).isNull()
    assertThat(vDir.findChild("bar.xml")!!.contentsToByteArray()).asString(Charsets.UTF_8).isEqualTo(generateData("bar"))

    setStateAndSave(storage, componentName, """<component name="${componentName}"><sub name="bar" extra="."/></component>""")
    assertThat(dir.resolve("bar.xml")).hasContent(generateData("bar", " extra=\".\""))
    assertThat(vDir.findChild("bar.xml")!!.contentsToByteArray()).asString(Charsets.UTF_8).isEqualTo(generateData("bar", " extra=\".\""))

    setStateAndSave(storage = storage, componentName = componentName, state = null)
    assertThat(dir).doesNotExist()
    assertThat(vDir.isValid).isFalse()
  }

  @Test
  fun `file and directory storage share one VFS write action`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val dir = tempDir.resolve("settings")
    val directoryStorage = DirectoryBasedStorage(dir, TestStateSplitter())
    setStateAndSave(directoryStorage, "test", """<component name="test"><sub name="old"/></component>""")

    val serialized = AtomicBoolean()
    val moduleFile = dir.resolve("module.iml")
    val moduleStorage = object : FileBasedStorage(moduleFile, "module.iml", "module", roamingType = RoamingType.DISABLED) {
      override val controller: SettingsController? = null

      override fun createSaveSession(states: StateMap): FileSaveSessionProducer {
        return object : FileSaveSessionProducer(states, this) {
          override suspend fun saveLocally(dataWriter: DataWriter, fileWriter: StorageFileWriter) {
            val trackedWriter = object : DataWriter by dataWriter {
              override fun writeTo(output: OutputStream, lineSeparator: LineSeparator, filter: DataWriterFilter?) {
                assertThat(ApplicationManager.getApplication().isWriteAccessAllowed).isFalse()
                dataWriter.writeTo(output, lineSeparator, filter)
                serialized.set(true)
              }
            }
            super.saveLocally(trackedWriter, fileWriter)
          }
        }
      }
    }

    val paths = setOf(moduleFile, dir.resolve("new.xml"), dir.resolve("old.xml")).map { it.invariantSeparatorsPathString }.toSet()
    val events = CopyOnWriteArrayList<Pair<String, Int>>()
    val actionId = AtomicInteger()
    val actionDepth = AtomicInteger()
    val serializedBeforeChanges = AtomicBoolean(true)
    val app = ApplicationManager.getApplication() as ApplicationEx
    app.addWriteActionListener(object : WriteActionListener {
      override fun writeActionStarted(action: Class<*>) {
        if (actionDepth.getAndIncrement() == 0) {
          actionId.incrementAndGet()
        }
      }

      override fun writeActionFinished(action: Class<*>) {
        actionDepth.decrementAndGet()
      }
    }, disposable)
    app.messageBus.connect(disposable).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
      override fun before(eventsToApply: List<VFileEvent>) {
        for (event in eventsToApply) {
          if (event.path in paths) {
            events.add(event.path to if (actionDepth.get() == 0) 0 else actionId.get())
            if (!serialized.get()) {
              serializedBeforeChanges.set(false)
            }
          }
        }
      }
    })

    val manager = SaveSessionProducerManager()
    manager.getProducer(directoryStorage)!!.setState(null, "test", PluginManagerCore.CORE_ID,
                                                    JDOMUtil.load("""<component name="test"><sub name="new"/></component>"""))
    manager.getProducer(moduleStorage)!!.setState(null, "test", PluginManagerCore.CORE_ID, Element("state").setAttribute("value", "saved"))
    val result = SaveResult()
    manager.save(result, collectVfsEvents = true)
    result.rethrow()

    assertThat(events.map { it.first }.toSet()).isEqualTo(paths)
    assertThat(events.map { it.second }.toSet()).hasSize(1).doesNotContain(0)
    assertThat(serializedBeforeChanges.get()).isTrue()
    assertThat(dir).hasChildren("main.xml", "module.iml", "new.xml")
  }

  @Test
  fun deleteUnrefreshedDirectory(): Unit = timeoutRunBlocking {
    val root = tempDir.resolve("dir").createDirectories()
    val fileManager = VirtualFileManager.getInstance()
    assertThat(fileManager.refreshAndFindFileByNioPath(root)!!.children).isEmpty()
    val dir = root.resolve("settings").createDirectories()
    dir.resolve("main.xml").writeText(generateData("test"))
    assertThat(fileManager.findFileByNioPath(dir)).isNull()

    setStateAndSave(DirectoryBasedStorage(dir, TestStateSplitter()), componentName = "test", state = null)

    assertThat(dir).doesNotExist()
  }

  @Test
  fun deleteUnrefreshedChild(): Unit = timeoutRunBlocking {
    val dir = tempDir.resolve("dir").createDirectories()
    val fileManager = VirtualFileManager.getInstance()
    assertThat(fileManager.refreshAndFindFileByNioPath(dir)!!.children).isEmpty()
    dir.resolve("main.xml").writeText(generateData("test"))
    val removedFile = dir.resolve("foo.xml")
    removedFile.writeText(generateData("foo"))
    assertThat(fileManager.findFileByNioPath(removedFile)).isNull()

    setStateAndSave(DirectoryBasedStorage(dir, TestStateSplitter()), "test", """<component name="test"><component name="test"/></component>""")

    assertThat(dir).hasChildren("main.xml")
  }

  private suspend fun setStateAndSave(storage: StateStorageBase<*>, componentName: String, state: String?) {
    val sessionManager = SaveSessionProducerManager()
    val sessionProducer = sessionManager.getProducer(storage)!!
    val state = if (state == null) Element("state") else JDOMUtil.load(state)
    sessionProducer.setState(component = null, componentName, PluginManagerCore.CORE_ID, state)
    val result = SaveResult()
    sessionManager.save(result, collectVfsEvents = true)
    result.rethrow()
  }

  private fun generateData(name: String, extra: String = ""): String {
    return """
      <component name="test">
        <${if (name == "test") "component" else "sub"} name="${name}"${extra} />
      </component>""".trimIndent()
  }

  private class TestStateSplitter : MainConfigurationStateSplitter() {
    override fun getComponentStateFileName() = "main"

    override fun getSubStateTagName() = "sub"

    override fun getSubStateFileName(element: Element) = element.getAttributeValue("name")!!
  }
}
