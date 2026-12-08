// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.components.MainConfigurationStateSplitter
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.runBlocking
import org.jdom.Element
import org.junit.jupiter.api.Test
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes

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
  fun saveNIO(): Unit = runBlocking<Unit> {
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

  private suspend fun setStateAndSave(storage: StateStorageBase<*>, componentName: String, state: String?) {
    val sessionManager = SaveSessionProducerManager()
    val sessionProducer = sessionManager.getProducer(storage)!!
    val state = if (state == null) Element("state") else JDOMUtil.load(state)
    sessionProducer.setState(component = null, componentName, PluginManagerCore.CORE_ID, state)
    sessionManager.save(SaveResult(), collectVfsEvents = true)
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
