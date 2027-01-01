// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.composite
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.concurrency.annotations.RequiresEdt
import java.util.WeakHashMap

/**
 * The saved order of the tabs of one window, for the time in which a saved tab waits for the restore of its member.
 *
 * The live tabs of the window change in this time: a saved file is gone, or the user opens, closes or moves a tab. So a
 * pending tab has no fixed index among the live tabs. Its place is after the nearest saved tab before it. With no such
 * tab, its place is before the nearest saved tab after it.
 */
internal class SavedTabOrder {
  private val pending = ArrayList<PendingTabEntry>()

  /** The saved index of each live tab. It has an entry only while a tab is pending. */
  private val liveIndexes = WeakHashMap<EditorComposite, Int>()

  /** The pending tabs in their saved order. */
  val pendingTabs: List<PendingTabEntry>
    get() = pending

  /** Sets the order of a restored window: [pendingTabs], and the saved index of each live tab in [liveIndexes]. */
  @RequiresEdt
  fun restored(pendingTabs: List<PendingTabEntry>, liveIndexes: Map<EditorComposite, Int>) {
    clear()
    if (pendingTabs.isNotEmpty()) {
      pending.addAll(pendingTabs.sortedBy { it.index })
      this.liveIndexes.putAll(liveIndexes)
    }
  }

  /** The index at which the pending [tab] opens among [liveTabs], the tabs of the window. */
  @RequiresEdt
  fun liveIndexOf(tab: PendingTabEntry, liveTabs: List<TabInfo>): Int {
    return insertionIndex(tab.index, liveTabs.map { liveIndexes[it.composite] })
  }

  /** The pending [tab] is the live tab of [composite] now. `null`: the tab is gone. */
  @RequiresEdt
  fun opened(tab: PendingTabEntry, composite: EditorComposite?) {
    pending.remove(tab)
    if (pending.isEmpty()) {
      liveIndexes.clear()
    }
    else if (composite != null) {
      liveIndexes[composite] = tab.index
    }
  }

  /** All saved tabs of the window in their order: [liveTabs] in their current order, and each pending tab at its place. */
  @RequiresEdt
  fun places(liveTabs: List<TabInfo>): List<SavedTabPlace> {
    val places = liveTabs.mapTo(ArrayList<SavedTabPlace>(liveTabs.size + pending.size)) { SavedTabPlace.Live(it) }
    val indexes = liveTabs.mapTo(ArrayList<Int?>(places.size)) { liveIndexes[it.composite] }
    for (tab in pending) {
      val place = insertionIndex(tab.index, indexes)
      places.add(place, SavedTabPlace.Pending(tab))
      indexes.add(place, tab.index)
    }
    return places
  }

  /** Replaces the order with [places]. Each saved tab gets its index in [places]. */
  @RequiresEdt
  fun replace(places: List<SavedTabPlace>) {
    val newPending = ArrayList<PendingTabEntry>()
    val newLiveIndexes = HashMap<EditorComposite, Int>()
    for ((index, place) in places.withIndex()) {
      when (place) {
        is SavedTabPlace.Live -> newLiveIndexes[place.tab.composite] = index
        is SavedTabPlace.Pending -> {
          // a restore of the tab that runs now keeps its reference to the tab
          place.tab.index = index
          newPending.add(place.tab)
        }
      }
    }
    restored(newPending, newLiveIndexes)
  }

  @RequiresEdt
  fun clear() {
    pending.clear()
    liveIndexes.clear()
  }
}

/** One saved tab of a window in a [SavedTabOrder]. */
internal sealed interface SavedTabPlace {
  class Live(@JvmField val tab: TabInfo) : SavedTabPlace

  class Pending(@JvmField val tab: PendingTabEntry) : SavedTabPlace
}

/**
 * The place for the saved tab of [savedIndex] among the tabs with [savedIndexes]. `null` is a tab that is not in the saved
 * order. With no saved neighbour, the saved tab stands before the other tabs.
 */
private fun insertionIndex(savedIndex: Int, savedIndexes: List<Int?>): Int {
  var previous = -1
  var next = -1
  for ((place, index) in savedIndexes.withIndex()) {
    when {
      index == null -> {}
      index < savedIndex -> if (previous == -1 || index > savedIndexes[previous]!!) previous = place
      else -> if (next == -1 || index < savedIndexes[next]!!) next = place
    }
  }
  return if (previous == -1) maxOf(next, 0) else previous + 1
}
