// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing.dependencies

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

private const val STORED_NULL_STAMP = 0L

class FileIndexingStampTest {
  private val matchingStamp = 42.withIndexingRequestId(67)
  private val matchingStampWithZeroRequestId = 42.withIndexingRequestId(0)
  private val mismatchingStamps = listOf(
    41.withIndexingRequestId(66),
    42.withIndexingRequestId(66),
    43.withIndexingRequestId(66),
    41.withIndexingRequestId(67),
    43.withIndexingRequestId(67),
    41.withIndexingRequestId(68),
    42.withIndexingRequestId(68),
    43.withIndexingRequestId(68),
    41.withIndexingRequestId(0),
    43.withIndexingRequestId(0),
  )
  private val nullStamp = ProjectIndexingDependenciesService.NULL_STAMP

  @ParameterizedTest
  @CsvSource("true, true", "true, false", "false, true", "false, false")
  fun `isSame respects only the reading flag`(allowReading: Boolean, checkOutdated: Boolean) {
    val stamp = FileIndexingStampImpl(matchingStamp, allowReading, checkOutdated)
    val stampWithZeroRequestId = FileIndexingStampImpl(matchingStampWithZeroRequestId, allowReading, checkOutdated)

    assertThat(stamp.isSame(matchingStamp)).isEqualTo(allowReading)
    assertThat(stampWithZeroRequestId.isSame(matchingStampWithZeroRequestId)).isEqualTo(allowReading)
    assertThat(stamp.isSame(matchingStampWithZeroRequestId)).isFalse()
    assertThat(stampWithZeroRequestId.isSame(matchingStamp)).isFalse()
    assertThat(stamp.isSame(STORED_NULL_STAMP)).isFalse()
    assertThat(stampWithZeroRequestId.isSame(STORED_NULL_STAMP)).isFalse()

    mismatchingStamps.forEach { storedStamp ->
      assertThat(stamp.isSame(storedStamp))
        .describedAs("stamp = 0x%x, storedStamp = 0x%x", matchingStamp, storedStamp)
        .isFalse()
      assertThat(stampWithZeroRequestId.isSame(storedStamp))
        .describedAs("stamp = 0x%x, storedStamp = 0x%x", matchingStampWithZeroRequestId, storedStamp)
        .isFalse()
    }
  }

  @ParameterizedTest
  @CsvSource(
    "true,  true,  NO,      YES",
    "false, true,  NO,      YES",
    "true,  false, UNKNOWN, UNKNOWN",
    "false, false, UNKNOWN, UNKNOWN",
  )
  fun `isFileChanged respects only the outdated index check flag`(
    allowReading: Boolean,
    checkOutdated: Boolean,
    expectedMatch: IsFileChangedResult,
    expectedMismatch: IsFileChangedResult,
  ) {
    val stamp = FileIndexingStampImpl(matchingStamp, allowReading, checkOutdated)
    val stampWithZeroRequestId = FileIndexingStampImpl(matchingStampWithZeroRequestId, allowReading, checkOutdated)

    assertThat(stamp.isFileChanged(matchingStamp)).isEqualTo(expectedMatch)
    assertThat(stampWithZeroRequestId.isFileChanged(matchingStampWithZeroRequestId)).isEqualTo(expectedMatch)
    assertThat(stamp.isFileChanged(matchingStampWithZeroRequestId)).isEqualTo(expectedMismatch)
    assertThat(stampWithZeroRequestId.isFileChanged(matchingStamp)).isEqualTo(expectedMismatch)
    assertThat(stamp.isFileChanged(STORED_NULL_STAMP)).isEqualTo(IsFileChangedResult.UNKNOWN)
    assertThat(stampWithZeroRequestId.isFileChanged(STORED_NULL_STAMP)).isEqualTo(IsFileChangedResult.UNKNOWN)

    mismatchingStamps.forEach { storedStamp ->
      assertThat(stamp.isFileChanged(storedStamp))
        .describedAs("stamp = 0x%x, storedStamp = 0x%x", matchingStamp, storedStamp)
        .isEqualTo(expectedMismatch)
      assertThat(stampWithZeroRequestId.isFileChanged(storedStamp))
        .describedAs("stamp = 0x%x, storedStamp = 0x%x", matchingStampWithZeroRequestId, storedStamp)
        .isEqualTo(expectedMismatch)
    }
  }

  @ParameterizedTest
  @CsvSource(
    "0,  0, false, UNKNOWN",
    "0, 42, true,  NO",
    "1,  0, true,  NO",
  )
  fun `enabled checks treat a stamp as missing only when both components are zero`(
    requestId: Int,
    fileModCount: Int,
    expectedMatch: Boolean,
    expectedChange: IsFileChangedResult,
  ) {
    val storedStamp = fileModCount.withIndexingRequestId(requestId)
    val stamp = FileIndexingStampImpl.create(
      requestId, fileModCount, allowReadingExistingStamp = true, forceCheckingForOutdatedIndexesUsingFileModCount = true,
    )

    assertThat(stamp.isSame(storedStamp)).isEqualTo(expectedMatch)
    assertThat(stamp.isFileChanged(storedStamp)).isEqualTo(expectedChange)
  }

  @Test
  fun `a missing stamp stores zero`() {
    assertThat(nullStamp.storedValue()).isEqualTo(STORED_NULL_STAMP)
  }

  @ParameterizedTest
  @ValueSource(longs = [STORED_NULL_STAMP, 42L])
  fun `a missing stamp never matches`(storedStamp: Long) {
    assertThat(nullStamp.isSame(storedStamp)).isFalse()
  }

  @ParameterizedTest
  @ValueSource(longs = [STORED_NULL_STAMP, 42L])
  fun `a missing stamp always reports UNKNOWN for outdated index checks`(storedStamp: Long) {
    assertThat(nullStamp.isFileChanged(storedStamp)).isEqualTo(IsFileChangedResult.UNKNOWN)
  }

  @ParameterizedTest
  @ValueSource(booleans = [true, false])
  fun `test object equality`(allowReadingExistingStamp: Boolean) {
    val stamp = FileIndexingStampImpl(42, allowReadingExistingStamp)
    val zeroStamp = FileIndexingStampImpl(0, allowReadingExistingStamp)

    assertThat(zeroStamp).isEqualTo(FileIndexingStampImpl(0, allowReadingExistingStamp))
    assertThat(stamp).isEqualTo(FileIndexingStampImpl(42, allowReadingExistingStamp))
    assertThat(stamp).isNotEqualTo(FileIndexingStampImpl(41, allowReadingExistingStamp))
    assertThat(stamp).isNotEqualTo(nullStamp)
    assertThat(zeroStamp).isNotEqualTo(nullStamp)
    assertThat(nullStamp).isNotEqualTo(stamp)
    assertThat(nullStamp).isNotEqualTo(zeroStamp)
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

    assertThat(readWriteStamp.storedValue().toULong()).isEqualTo(expectedStamp)
    assertThat(writeOnlyStamp.storedValue().toULong()).isEqualTo(expectedStamp)
  }

  private fun FileIndexingStamp.storedValue(): Long {
    val values = mutableListOf<Long>()
    store { values.add(it) }
    return values.single()
  }
}
