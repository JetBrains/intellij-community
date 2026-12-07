// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.encoding

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Document
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class DefaultEncodingListenerTest {
  private val projectFixture = projectFixture()
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private inner class EncodingChangeListener : EncodingManagerListener {
    var eventsFired: Int = 0

    override fun propertyChanged(document: Document?, propertyName: String, oldValue: Any?, newValue: Any?) {
      if (propertyName == EncodingManager.PROP_DEFAULT_FILES_ENCODING) {
        ++eventsFired
      }
    }
  }

  @Test
  fun testDefaultEncodingChangeFiresEvent(): Unit = timeoutRunBlocking {
    val encodingChangeListener = EncodingChangeListener()

    project.messageBus.connect(testRootDisposable).subscribe(EncodingManagerListener.ENCODING_MANAGER_CHANGES, encodingChangeListener)

    val encodingProjectManager = EncodingProjectManager.getInstance(project)
    withContext(Dispatchers.EDT) {
      encodingProjectManager.defaultCharsetName = "windows-1251"
    }

    assertEquals(1, encodingChangeListener.eventsFired, "Expected PROP_DEFAULT_FILES_ENCODING to be fired")

    withContext(Dispatchers.EDT) {
      encodingProjectManager.defaultCharsetName = "invalid-charset"
    }
    assertEquals(2, encodingChangeListener.eventsFired, "Expected PROP_DEFAULT_FILES_ENCODING to be fired")
  }

  @Test
  fun testSettingSameValueDoesNotFireEvent(): Unit = timeoutRunBlocking {
    val encodingChangeListener = EncodingChangeListener()

    project.messageBus.connect(testRootDisposable).subscribe(EncodingManagerListener.ENCODING_MANAGER_CHANGES, encodingChangeListener)

    val encodingProjectManager = EncodingProjectManager.getInstance(project)
    withContext(Dispatchers.EDT) {
      encodingProjectManager.defaultCharsetName = encodingProjectManager.defaultCharsetName
    }

    assertEquals(0, encodingChangeListener.eventsFired, "Setting the same value should not fire an event")
  }
}