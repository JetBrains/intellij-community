// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.codeVision

import com.intellij.internal.statistic.FUCollectorTestCase
import com.intellij.internal.statistic.eventLog.events.FusHistogramBuilder
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.SystemProperty
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.editorFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import kotlinx.coroutines.CompletableDeferred
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class CodeVisionFusProviderStorageUnloadTest {
  private val disposable by disposableFixture()
  val projectFixture = projectFixture()
  val psiFileFixture = projectFixture.moduleFixture().sourceRootFixture().psiFileFixture("foo", "")
  val editor by psiFileFixture.editorFixture()

  @Test
  @SystemProperty(propertyKey = "idea.headless.enable.statistics", propertyValue = "true")
  fun `a group unload drops the provider storage of an open editor`() {
    val providerClass = javaClass
    CodeVisionHistogramReporter.reportCodeVisionProviderDuration(editor, PlainTextLanguage.INSTANCE, 50, providerClass)

    CodeVisionPluginListener().pluginsUnloaded()

    val durationAfterUnload = 150L
    CodeVisionHistogramReporter.reportCodeVisionProviderDuration(editor, PlainTextLanguage.INSTANCE, durationAfterUnload, providerClass)

    val reportedHistogram = CompletableDeferred<List<*>>()
    FUCollectorTestCase.listenForEvents("FUS", disposable, { event ->
      if (event.event.id == "code.vision.duration" && event.event.data["provider_class"] == providerClass.name) {
        reportedHistogram.complete(event.event.data["histogram"] as List<*>)
      }
    }) {
      CodeVisionHistogramReporter.submitToFus(editor)
      val expected = FusHistogramBuilder(CodeVisionFusCollector.HISTOGRAM_BUCKETS)
      expected.addValue(durationAfterUnload)
      assertEquals(expected.buckets.toList(), timeoutRunBlocking { reportedHistogram.await() })
    }
  }
}
