// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block.completion.ml

import com.intellij.terminal.completion.ml.ShMLRankingProvider
import org.junit.jupiter.api.Test

internal class ShMLModelMetadataTest {
  @Test
  fun testModelMetadataConsistent() {
    ShMLRankingProvider().assertModelMetadataConsistent()
  }
}
