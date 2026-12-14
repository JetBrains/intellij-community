// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.impl

import com.intellij.openapi.application.UI
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.ex.FileChooserDialogImpl
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class LocalFileChooserFactoryTest {
  @Test
  @RegistryKey(key = "universal.file.chooser.is.enabled", value = "false")
  fun `the NIO file chooser is the classic file chooser when the native and universal file choosers are off`(): Unit = timeoutRunBlocking {
    val descriptor = FileChooserDescriptorFactory.singleFile().apply { isForcedToUseIdeaFileChooser = true }

    val chooserClass = withContext(Dispatchers.UI) {
      val chooser = FileChooserFactory.getInstance().createNioFileChooser(descriptor, null, null)
      (chooser as? DialogWrapper)?.let { Disposer.dispose(it.disposable) }
      chooser.javaClass
    }

    assertThat(chooserClass).isEqualTo(FileChooserDialogImpl::class.java)
  }
}
