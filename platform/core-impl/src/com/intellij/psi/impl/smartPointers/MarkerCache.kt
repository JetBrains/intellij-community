// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.smartPointers

import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.impl.FrozenDocument
import com.intellij.openapi.editor.impl.ManualRangeMarker
import com.intellij.openapi.editor.impl.event.DocumentEventImpl
import com.intellij.openapi.util.Segment
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.UnfairTextRange
import com.intellij.psi.impl.source.tree.mvcc.VersionedPsiReference

/**
 * A utility class responsible for caching and updating text ranges in response to document changes.
 * Is NOT synchronized.
 */
internal class MarkerCache(
  private val myPointers: SmartPointerTracker,
) {

  /**
   * temporary cache of ranges that is recreated and dropped on each document commit.
   * The cache is versioned, because a forked timeline has its own committed ranges and events.
   */
  private val myMarkerRanges = VersionedPsiReference<MarkerRanges>()

  private fun getUpdatedMarkers(frozen: FrozenDocument, events: List<DocumentEventImpl>): MarkerRanges {
    val eventCount = events.size
    assert(eventCount > 0)

    val cache = myMarkerRanges.get()
    val validCache = cache != null && cache.myInitialFrozen === frozen
    if (validCache && cache.myEventCount == eventCount) return cache

    val answer = if (validCache && cache.myEventCount < eventCount) {
      // apply only the new events
      cache.applyEvents(events.subList(cache.myEventCount, eventCount))
    }
    else {
      // cache is missing, built for a different baseline, or ahead of eventCount.
      // apply all events from scratch.
      val infos = myPointers.getSortedInfos()
      val states = Array(infos.size) { infos[it].currentState() }
      val markers = createMarkers(infos, states)
      val initial = MarkerRanges(0, frozen, frozen, infos, states, markers)
      initial.applyEvents(events)
    }

    myMarkerRanges.set(answer)
    return answer
  }

  fun updateMarkers(frozen: FrozenDocument, events: List<DocumentEvent>): Boolean {
    @Suppress("UNCHECKED_CAST")
    val updated = getUpdatedMarkers(frozen, events as List<DocumentEventImpl>)

    var sorted = true
    for (i in updated.myMarkers.indices) {
      val info = updated.mySortedInfos[i]
      info.setRange(updated.myMarkers[i])
      if (sorted && i > 0 && INFO_COMPARATOR.compare(updated.mySortedInfos[i - 1], info) > 0) {
        sorted = false
      }
    }

    myMarkerRanges.set(null)
    return sorted
  }

  /**
   * infers the up-to-date range for the given segment in the given containingFile, and the frozen document after applying the given events.
   */
  fun getUpdatedRange(info: SelfElementInfo, state: SelfElementState, frozen: FrozenDocument, events: List<DocumentEvent>): TextRange? {
    @Suppress("UNCHECKED_CAST")
    val struct = getUpdatedMarkers(frozen, events as List<DocumentEventImpl>)
    val updated = struct.findManualMarker(info, state) ?: return null
    return UnfairTextRange(updated.startOffset, updated.endOffset)
  }

  fun rangeChanged() {
    myMarkerRanges.set(null)
  }

  /**
   * An immutable cache of document state and marker ranges after applying a sequence of events.
   */
  private class MarkerRanges(
    /**
     * Number of events that have been applied to the document to get this state.
     * Zero corresponds to the currently committed document.
     */
    val myEventCount: Int,
    /**
     * The initial committed document baseline from which [myResultDocument] was computed.
     */
    val myInitialFrozen: FrozenDocument,
    /**
     * The document state after applying [myEventCount] events.
     */
    val myResultDocument: FrozenDocument,
    /**
     * Sorted list of [SelfElementInfo] instances stored for this file.
     * Their state corresponds to the last committed document state, i.e., it is NOT in sync with [myResultDocument].
     * The list is sorted by [SelfElementInfoComparator].
     */
    val mySortedInfos: List<SelfElementInfo>,
    /** The states of [mySortedInfos] that the sort and [myMarkers] are based on. */
    val myStates: Array<SelfElementState?>,
    /**
     * Manual markers for [mySortedInfos].
     * Their state is updated by applying [myEventCount] events.
     */
    val myMarkers: Array<ManualRangeMarker?>,
  ) {
    /**
     * Applies the given events to the document state and updates the marker ranges.
     *
     * @return the updated cache after applying the given events.
     */
    fun applyEvents(events: List<DocumentEventImpl>): MarkerRanges {
      var frozen = myResultDocument
      val resultMarkers = myMarkers.clone()
      for (event in events) {
        val before = frozen
        frozen = frozen.applyEvent(event)
        val correctedEvent = withFrozenDocument(event, frozen)

        var i = 0
        while (i < resultMarkers.size) {
          val currentRange = resultMarkers[i]

          var sameMarkersEnd = i + 1
          while (sameMarkersEnd < resultMarkers.size && resultMarkers[sameMarkersEnd] === currentRange) {
            sameMarkersEnd++
          }

          val updatedRange = currentRange?.getUpdatedRange(correctedEvent, before)
          while (i < sameMarkersEnd) {
            resultMarkers[i] = updatedRange
            i++
          }
        }
      }
      return MarkerRanges(myEventCount + events.size, myInitialFrozen, frozen, mySortedInfos, myStates, resultMarkers)
    }

    /**
     * Finds the manual marker for [info], whose current state is [state].
     */
    fun findManualMarker(info: SelfElementInfo, state: SelfElementState): ManualRangeMarker? {
      var low = 0
      var high = mySortedInfos.size - 1
      while (low <= high) {
        val mid = (low + high) ushr 1
        val cmp = compareStates(mySortedInfos[mid], myStates[mid], info, state)
        when {
          cmp < 0 -> low = mid + 1
          cmp > 0 -> high = mid - 1
          else -> return myMarkers[mid]
        }
      }
      return null
    }
  }

  /**
   * Orders [SelfElementInfo] instances for deterministic range-marker processing:
   *
   *  1. Entries with a valid range (non-negative start offset) before entries without a range;
   *  2. Ascending start offset;
   *  3. Ascending end offset when starts are equal;
   *  4. Non-greedy before greedy when ranges are identical.
   *
   */
  private class SelfElementInfoComparator : Comparator<SelfElementInfo> {
    override fun compare(info1: SelfElementInfo, info2: SelfElementInfo): Int {
      return compareStates(info1, info1.currentState(), info2, info2.currentState())
    }
  }

  companion object {
    val INFO_COMPARATOR: Comparator<SelfElementInfo> = SelfElementInfoComparator()

    /** Compares two infos as [INFO_COMPARATOR] does, by the given states of the infos. */
    fun compareStates(info1: SelfElementInfo, state1: SelfElementState?, info2: SelfElementInfo, state2: SelfElementState?): Int {
      val start1 = state1?.startOffset ?: -1
      val start2 = state2?.startOffset ?: -1
      if (start1 < 0 || start2 < 0) return if (start1 >= 0) -1 else if (start2 >= 0) 1 else 0 // infos without range go after infos with range

      if (start1 != start2) return if (start1 > start2) 1 else -1

      val end1 = state1!!.endOffset
      val end2 = state2!!.endOffset
      if (end1 != end2) return if (end1 > end2) 1 else -1

      return (if (info1.isGreedy(state1)) 1 else 0) - (if (info2.isGreedy(state2)) 1 else 0)
    }

    private fun createMarkers(infos: List<SelfElementInfo>, states: Array<SelfElementState?>): Array<ManualRangeMarker?> {
      val markers = arrayOfNulls<ManualRangeMarker>(infos.size)
      var i = 0
      while (i < markers.size) {
        val info = infos[i]
        val state = states[i]
        val greedy = info.isGreedy(state)
        val start = state?.startOffset ?: -1
        val end = state?.endOffset ?: -1
        markers[i] = ManualRangeMarker(start, end, greedy, greedy, !greedy, null)

        i++
        while (i < markers.size && rangeEquals(infos[i], states[i], start, end, greedy)) {
          markers[i] = markers[i - 1]
          i++
        }
      }
      return markers
    }

    private fun rangeEquals(info: SelfElementInfo, state: SelfElementState?, start: Int, end: Int, greedy: Boolean): Boolean {
      return start == (state?.startOffset ?: -1) && end == (state?.endOffset ?: -1) && greedy == info.isGreedy(state)
    }

    /**
     * infers the up-to-date range for the given segment in the given containingFile, and the frozen document after applying the given events.
     */
    fun getUpdatedRange(
      segment: Segment,
      isSegmentGreedy: Boolean,
      frozen: FrozenDocument,
      events: List<DocumentEvent>,
    ): Segment? {
      @Suppress("UNCHECKED_CAST")
      events as List<DocumentEventImpl>

      // NB: convert events from completion to whole doc change event to more precise translation
      val newEvents = events.map { event ->
        if (isWholeDocumentReplace(frozen, event)) {
          withWholeTextReplaced(event)
        }
        else {
          event
        }
      }

      var marker: ManualRangeMarker? = ManualRangeMarker(
        segment.startOffset,
        segment.endOffset,
        isSegmentGreedy,
        isSegmentGreedy,
        events.any { isWholeDocumentReplace(frozen, it) },
        null,
      )

      var document = frozen
      for (event in newEvents) {
        val before = document
        document = document.applyEvent(event)
        marker = marker?.getUpdatedRange(withFrozenDocument(event, document), before)
      }
      return marker
    }

    private fun isWholeDocumentReplace(frozen: FrozenDocument, event: DocumentEventImpl): Boolean {
      return event.initialStartOffset == 0 && event.initialOldLength == frozen.textLength
    }

    private fun withWholeTextReplaced(event: DocumentEventImpl): DocumentEventImpl {
      return DocumentEventImpl(
        event.document,
        event.offset,
        event.oldFragment,
        event.newFragment,
        event.oldTimeStamp,
        true,
        event.initialStartOffset,
        event.initialOldLength,
        event.moveOffset,
        event.document.textLength,
      )
    }

    private fun withFrozenDocument(event: DocumentEventImpl, frozen: FrozenDocument): DocumentEventImpl {
      return DocumentEventImpl(
        frozen,
        event.offset,
        event.oldFragment,
        event.newFragment,
        event.oldTimeStamp,
        event.isWholeTextReplaced,
        event.initialStartOffset,
        event.initialOldLength,
        event.moveOffset,
        frozen.textLength,
      )
    }
  }
}
