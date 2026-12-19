// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Checks that [SegmentArrayWithData] reports a [DataStorage] that implements neither method of a codec pair.
 */
@TestApplication
internal class DataStorageCodecCheckTest {
  @Test
  fun `a storage without a codec logs one error that names each missing pair`() {
    val error = LoggedErrorProcessor.executeAndReturnLoggedError {
      SegmentArrayWithData(NoCodecStorage())
    }
    assertThat(error).hasMessageContaining(NoCodecStorage::class.java.name)
    for (pair in listOf("setData/setTokenData", "getData/getTokenData", "packData/packTokenData",
                        "unpackStateFromData/unpackState", "unpackTokenFromData/unpackToken")) {
      assertThat(error).hasMessageContaining(pair)
    }
  }

  @Test
  fun `a storage of each codec set logs no error`() {
    SegmentArrayWithData(PlainTokenStorage())
    SegmentArrayWithData(StatefulTokenStorage())
    @Suppress("DEPRECATION")
    SegmentArrayWithData(ShortBasedStorage())
  }

  /**
   * Implements only the methods of [DataStorage] without a default, so each codec pair falls back on its defaults.
   */
  private class NoCodecStorage : DataStorage {
    override fun remove(startIndex: Int, endIndex: Int, mySegmentCount: Int) {}

    override fun replace(storage: DataStorage, startOffset: Int, len: Int) {}

    override fun insert(storageToInsert: DataStorage, startIndex: Int, segmentCountToInsert: Int, segmentCount: Int) {}

    override fun copy(): DataStorage = NoCodecStorage()

    override fun createStorage(): DataStorage = NoCodecStorage()
  }
}
