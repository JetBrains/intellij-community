// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lets one freeze thread dump at a time build a coroutine dump.
 *
 * A coroutine dump walks every coroutine and formats its context, so it is the most expensive part of a freeze thread dump.
 * The processing of a dump continues after its freeze ends, so back-to-back freezes can process several dumps at once.
 * During a process stall, parallel coroutine dumps add allocations and slow the process further.
 *
 * A caller that does not get the slot goes on without a coroutine dump. No caller waits,
 * so a slow coroutine dump never delays another freeze.
 */
internal class CoroutineDumpGate {
  private val busy = AtomicBoolean()

  /** Runs [block] with `true` when the caller holds the slot for the time of [block], and with `false` otherwise. */
  fun <T> withSlot(block: (holdsSlot: Boolean) -> T): T {
    val holdsSlot = busy.compareAndSet(false, true)
    try {
      return block(holdsSlot)
    }
    finally {
      if (holdsSlot) {
        busy.set(false)
      }
    }
  }
}
