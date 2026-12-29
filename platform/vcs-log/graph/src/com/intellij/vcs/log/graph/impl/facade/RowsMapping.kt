// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.log.graph.impl.facade

import com.intellij.vcs.log.graph.impl.permanent.PermanentGraphBufferStorage
import com.intellij.vcs.log.graph.utils.TimestampGetter
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongList

internal class RowsMapping<CommitId> private constructor(
  private val commitIdMappingList: List<CommitId>,
  private val timestampsMapping: LongList,
) : TimestampGetter {
  @Suppress("UNCHECKED_CAST")
  constructor(size: Int, optimizeForInt: Boolean) :
    this(if (optimizeForInt) IntArrayList(size) as List<CommitId> else ArrayList<CommitId>(size), LongArrayList(size))

  val commitIdMapping: List<CommitId>
    get() = commitIdMappingList

  fun add(commitId: CommitId, timestamp: Long) {
    @Suppress("UNCHECKED_CAST")
    (commitIdMappingList as MutableList<CommitId>).add(commitId)
    (timestampsMapping as LongArrayList).add(timestamp)
  }

  /**
   * Moves the filled mapping into [bufferStorage]. Call [add] only before this.
   */
  fun freeze(bufferStorage: PermanentGraphBufferStorage): RowsMapping<CommitId> {
    @Suppress("UNCHECKED_CAST")
    val frozenIds = if (commitIdMappingList is IntArrayList) bufferStorage.freezeInts(commitIdMappingList) as List<CommitId>
    else commitIdMappingList
    val frozenTimestamps = bufferStorage.freezeLongs(timestampsMapping as LongArrayList)
    if (frozenIds === commitIdMappingList && frozenTimestamps === timestampsMapping) return this
    return RowsMapping(frozenIds, frozenTimestamps)
  }

  fun getCommitId(row: Int): CommitId = commitIdMappingList[row]
  override fun getTimestamp(row: Int): Long = timestampsMapping.getLong(row)
}
