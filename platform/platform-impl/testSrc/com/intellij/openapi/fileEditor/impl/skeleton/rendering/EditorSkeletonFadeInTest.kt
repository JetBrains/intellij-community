// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl.skeleton.rendering

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class EditorSkeletonFadeInTest {
  @Test
  fun `the time is zero before the first frame`() {
    assertThat(EditorSkeletonFadeIn(1500).lastFrameElapsedMs()).isZero()
  }

  @Test
  fun `the time is the time of the latest frame`() {
    val fadeIn = EditorSkeletonFadeIn(1500)
    fadeIn.recordFrame(40)
    fadeIn.recordFrame(120)
    assertThat(fadeIn.lastFrameElapsedMs()).isEqualTo(120)
  }

  @Test
  fun `an earlier frame does not move the time back`() {
    val fadeIn = EditorSkeletonFadeIn(1500)
    fadeIn.recordFrame(120)
    fadeIn.recordFrame(40)
    assertThat(fadeIn.lastFrameElapsedMs()).isEqualTo(120)
  }
}
