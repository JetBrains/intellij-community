// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProviderDescriptor
import com.intellij.codeInsight.daemon.LineMarkerProviders
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.icons.EMPTY_ICON
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.function.Supplier

@TestApplication
class LineMarkerTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun testProvidersAreDescriptive() {
    val whiteList = setOf("com.intellij.html.HtmlLineMarkerProvider", "com.intellij.docker.dockerFile.DockerFileStageSeparatorProvider")
    LineMarkerProviders.EP_NAME.extensions.filter {
      it.implementationClass.startsWith("com.intellij") &&
      !it.implementationClass.startsWith("com.intellij.sql") &&
      !whiteList.contains(it.implementationClass)
    }.forEach {
      assertTrue(it.instance is LineMarkerProviderDescriptor, it.implementationClass)
    }
  }

  @Test
  fun testNullNavigation(): Unit = timeoutRunBlocking {
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText("foo.txt", PlainTextFileType.INSTANCE, "")
      val markerInfo = LineMarkerInfo(file, TextRange.EMPTY_RANGE, EMPTY_ICON, null, null, GutterIconRenderer.Alignment.CENTER,
                                      Supplier { "" })
      assertNull(markerInfo.createGutterRenderer().clickAction)
    }
  }
}