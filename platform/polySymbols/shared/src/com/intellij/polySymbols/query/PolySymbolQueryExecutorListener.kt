// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.query

import com.intellij.util.messages.Topic

interface PolySymbolQueryExecutorListener {

  fun beforeQuery(queryParams: PolySymbolQueryParams, addAfterQueryAction: (Runnable) -> Unit) {
  }

  fun afterQuery(queryParams: PolySymbolQueryParams) {
  }

  companion object {
    /**
     * The topic delivers each call at once, in the frame of the publisher.
     * An after action can then undo the change of its listener in the reverse order.
     */
    @JvmField
    val TOPIC: Topic<PolySymbolQueryExecutorListener> =
      Topic(PolySymbolQueryExecutorListener::class.java, Topic.BroadcastDirection.TO_CHILDREN, true)
  }

}