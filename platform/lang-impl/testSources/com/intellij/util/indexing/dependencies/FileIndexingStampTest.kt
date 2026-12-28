// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing.dependencies

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class FileIndexingStampTest {
  @Test
  fun `test WriteOnlyFileIndexingStampImpl is not equal to any other int`() {
    assertThat(WriteOnlyFileIndexingStampImpl(1).isFileChanged(1)).isEqualTo(IsFileChangedResult.UNKNOWN)
    assertThat(WriteOnlyFileIndexingStampImpl(1, true).isFileChanged(1)).isEqualTo(IsFileChangedResult.NO)
    assertThat(WriteOnlyFileIndexingStampImpl(1, true).isFileChanged(42)).isEqualTo(IsFileChangedResult.YES)
    assertThat(WriteOnlyFileIndexingStampImpl(42.withIndexingRequestId(1), true).isFileChanged(1.withIndexingRequestId(1))).isEqualTo(IsFileChangedResult.YES)
    assertThat(WriteOnlyFileIndexingStampImpl(1.withIndexingRequestId(42), true).isFileChanged(1.withIndexingRequestId(42))).isEqualTo(IsFileChangedResult.NO)

    Assertions.assertEquals(WriteOnlyFileIndexingStampImpl(1), WriteOnlyFileIndexingStampImpl(1))
    Assertions.assertEquals(WriteOnlyFileIndexingStampImpl(42), WriteOnlyFileIndexingStampImpl(42))
    Assertions.assertNotEquals(WriteOnlyFileIndexingStampImpl(41), WriteOnlyFileIndexingStampImpl(42))
  }

  @Test
  fun `test ReadWriteFileIndexingStampImpl`() {
    assertThat(ReadWriteFileIndexingStampImpl(1).isFileChanged(1)).isEqualTo(IsFileChangedResult.UNKNOWN)
    assertThat(ReadWriteFileIndexingStampImpl(1, true).isFileChanged(1)).isEqualTo(IsFileChangedResult.NO)
    assertThat(ReadWriteFileIndexingStampImpl(1, true).isFileChanged(42)).isEqualTo(IsFileChangedResult.YES)
    assertThat(ReadWriteFileIndexingStampImpl(42.withIndexingRequestId(1), true).isFileChanged(1.withIndexingRequestId(1))).isEqualTo(IsFileChangedResult.YES)
    assertThat(ReadWriteFileIndexingStampImpl(1.withIndexingRequestId(42), true).isFileChanged(1.withIndexingRequestId(42))).isEqualTo(IsFileChangedResult.NO)

    Assertions.assertEquals(ReadWriteFileIndexingStampImpl(1), ReadWriteFileIndexingStampImpl(1));
    Assertions.assertEquals(ReadWriteFileIndexingStampImpl(42), ReadWriteFileIndexingStampImpl(42))
    Assertions.assertNotEquals(ReadWriteFileIndexingStampImpl(41), ReadWriteFileIndexingStampImpl(42))
  }

  @Test
  fun `test NULL_STAMP is not equal to any other int, not even to NULL_INDEXING_STAMP`() {
    assertThat(ProjectIndexingDependenciesService.NULL_STAMP.isFileChanged(0)).isEqualTo(IsFileChangedResult.UNKNOWN)
    assertThat(ProjectIndexingDependenciesService.NULL_STAMP.isFileChanged(42)).isEqualTo(IsFileChangedResult.UNKNOWN)

    Assertions.assertNotEquals(ProjectIndexingDependenciesService.NULL_STAMP, ReadWriteFileIndexingStampImpl(0))
    Assertions.assertNotEquals(ProjectIndexingDependenciesService.NULL_STAMP, WriteOnlyFileIndexingStampImpl(0))
    Assertions.assertNotEquals(ReadWriteFileIndexingStampImpl(0), ProjectIndexingDependenciesService.NULL_STAMP)
    Assertions.assertNotEquals(WriteOnlyFileIndexingStampImpl(0), ProjectIndexingDependenciesService.NULL_STAMP)
    Assertions.assertNotEquals(ProjectIndexingDependenciesService.NULL_STAMP, ReadWriteFileIndexingStampImpl(42))
    Assertions.assertNotEquals(ReadWriteFileIndexingStampImpl(42), ProjectIndexingDependenciesService.NULL_STAMP)
    Assertions.assertNotEquals(WriteOnlyFileIndexingStampImpl(42), ProjectIndexingDependenciesService.NULL_STAMP)
  }

  @ParameterizedTest
  @CsvSource(
    "1, -1, 0x00000001FFFFFFFF",
    "-1, 1, 0xFFFFFFFF00000001",
  )
  fun `read-write and write-only stamps store the same value when one component is negative`(
    requestId: Int,
    fileModCount: Int,
    expectedStampHex: String,
  ) {
    val readWriteStamp = FileIndexingStampImpl.create(
      requestId, fileModCount, allowReadingExistingStamp = true, forceCheckingForOutdatedIndexesUsingFileModCount = true,
    )
    val writeOnlyStamp = FileIndexingStampImpl.create(
      requestId, fileModCount, allowReadingExistingStamp = false, forceCheckingForOutdatedIndexesUsingFileModCount = true,
    )
    val expectedStamp = expectedStampHex.removePrefix("0x").toULong(radix = 16)
    val storedStamps = mutableListOf<ULong>()
    readWriteStamp.store { storedStamps.add(it.toULong()) }
    writeOnlyStamp.store { storedStamps.add(it.toULong()) }
    assertThat(storedStamps).hasSize(2)
    assertThat(storedStamps).containsExactly(expectedStamp, expectedStamp)
    assertThat(storedStamps[0]).isEqualTo(storedStamps[1])
  }
}
