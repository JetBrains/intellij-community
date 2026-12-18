// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.references

import com.intellij.model.Symbol
import com.intellij.model.psi.PsiExternalReferenceHost
import com.intellij.util.messages.Topic

interface PsiPolySymbolReferenceProviderListener {

  fun beforeProvideReferences(referenceHost: PsiExternalReferenceHost, targetSymbol: Symbol?, addAfterAction: (Runnable) -> Unit) {
  }

  fun afterProvideReferences(referenceHost: PsiExternalReferenceHost, targetSymbol: Symbol?) {
  }

  companion object {
    /**
     * The topic delivers each call at once, in the frame of the publisher.
     * An after action can then undo the change of its listener in the reverse order.
     */
    @JvmField
    val TOPIC: Topic<PsiPolySymbolReferenceProviderListener> =
      Topic(PsiPolySymbolReferenceProviderListener::class.java, Topic.BroadcastDirection.TO_CHILDREN, true)
  }

}