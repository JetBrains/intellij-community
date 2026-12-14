// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

/**
 * Returns the index of the last item of the list that starts at or before [offset], or 0.
 * The items must be sorted by [startOf].
 */
internal inline fun <T> List<T>.lastIndexStartingAtOrBefore(offset: Int, startOf: (T) -> Int): Int {
  var low = 0
  var high = size - 1
  while (low < high) {
    val middle = (low + high + 1) ushr 1
    if (startOf(this[middle]) <= offset) low = middle else high = middle - 1
  }
  return low
}

/**
 * Returns the index of the first item of the list that starts at or after [offset], or the list size.
 * The items must be sorted by [startOf].
 */
internal inline fun <T> List<T>.firstIndexStartingAtOrAfter(offset: Int, startOf: (T) -> Int): Int {
  var low = 0
  var high = size
  while (low < high) {
    val middle = (low + high) ushr 1
    if (startOf(this[middle]) < offset) low = middle + 1 else high = middle
  }
  return low
}
