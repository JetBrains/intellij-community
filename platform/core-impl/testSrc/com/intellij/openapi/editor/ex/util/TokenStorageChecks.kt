// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import org.assertj.core.api.Assertions.assertThat

/**
 * Checks that a [SegmentArrayWithData] on [storage] keeps each datum of [data] through `setElementAt`, `remove`, `insert`,
 * `replace` and `copy`. [data] holds 4 values.
 */
internal fun assertSegmentOperationsKeepData(storage: DataStorage, data: List<Long>) {
  val d0 = data[0]
  val d1 = data[1]
  val d2 = data[2]
  val d3 = data[3]
  val segments = segmentsOf(storage, d0, d1, d2, d3)
  assertThat(dataOf(segments)).containsExactly(d0, d1, d2, d3)

  segments.remove(1, 2)
  assertThat(dataOf(segments)).containsExactly(d0, d2, d3)

  segments.insert(segmentsOf(storage.createStorage(), d1), 1)
  assertThat(dataOf(segments)).containsExactly(d0, d1, d2, d3)

  segments.replace(0, 2, segmentsOf(storage.createStorage(), d3, d2, d1))
  assertThat(dataOf(segments)).containsExactly(d3, d2, d1, d2, d3)

  val copy = segments.copy()
  copy.setElementAt(0, 0, 1, d0)
  assertThat(dataOf(copy)).containsExactly(d0, d2, d1, d2, d3)
  assertThat(dataOf(segments)).containsExactly(d3, d2, d1, d2, d3)

  val grown = segmentsOf(storage.createStorage(), *LongArray(200) { data[it % data.size] })
  assertThat(dataOf(grown)).containsExactlyElementsOf(List(200) { data[it % data.size] })
}

/**
 * Checks a storage that keeps narrow data until the first datum that does not fit.
 * The data of [narrow] fit the narrow form, and [wide] does not fit it. [narrow] holds 3 values.
 * [isCompact] tells whether a storage keeps the narrow form.
 */
internal fun assertNarrowDataWidenOnce(storage: DataStorage, narrow: List<Long>, wide: Long, isCompact: (DataStorage) -> Boolean) {
  val n0 = narrow[0]
  val n1 = narrow[1]
  val n2 = narrow[2]
  val segments = segmentsOf(storage, n0, n1, n2)
  assertThat(isCompact(storage)).describedAs("narrow data").isTrue()
  assertSegmentOperationsKeepData(storage.createStorage(), listOf(n0, n1, n2, n0))

  segments.insert(segmentsOf(storage.createStorage(), wide), 1)
  assertThat(isCompact(storage)).describedAs("after the insertion of a wide datum").isFalse()
  assertThat(dataOf(segments)).containsExactly(n0, wide, n1, n2)

  segments.insert(segmentsOf(storage.createStorage(), n2, n1), 4)
  assertThat(dataOf(segments)).containsExactly(n0, wide, n1, n2, n2, n1)

  segments.replace(0, 2, segmentsOf(storage.createStorage(), n1, n0))
  assertThat(dataOf(segments)).containsExactly(n1, n0, n1, n2, n2, n1)

  val replaced = segmentsOf(storage.createStorage(), n0, n1, n2)
  replaced.replace(1, 2, segmentsOf(storage.createStorage(), wide))
  assertThat(dataOf(replaced)).containsExactly(n0, wide, n2)

  val set = segmentsOf(storage.createStorage(), n0, n1)
  set.setElementAt(2, 2, 3, wide)
  assertThat(dataOf(set)).containsExactly(n0, n1, wide)
}

private fun segmentsOf(storage: DataStorage, vararg data: Long): SegmentArrayWithData {
  val segments = SegmentArrayWithData(storage)
  for ((i, datum) in data.withIndex()) {
    segments.setElementAt(i, i, i + 1, datum)
  }
  return segments
}

private fun dataOf(segments: SegmentArrayWithData): List<Long> {
  return (0 until segments.segmentCount).map { segments.getSegmentTokenData(it) }
}
