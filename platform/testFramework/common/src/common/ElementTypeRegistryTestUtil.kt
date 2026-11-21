// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.common

import com.intellij.lang.Language
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.TestOnly

/**
 * The test seam of the [IElementType] registry.
 *
 * A window pushes a copy of the live registry, not an empty array.
 * `push(EMPTY_ARRAY)` alone gives the live indices to new test types again.
 * Then a static set such as `TokenSet.WHITE_SPACE` matches a test type.
 */
@TestOnly
object ElementTypeRegistryTestUtil {
  /**
   * Runs [body] on a copy of the registry, and puts the old registry back after it.
   * Keep each `TokenSet`, table, storage and identikit of [body] inside the window.
   * The test class carries `@TestApplication`, because the soft limit of the registry needs an application.
   *
   * The window holds the lock of the registry. So a type that another thread registers during [body] waits for the end of the window
   * and goes to the live registry. Without the lock, the type would go to the copy, and a later type would get its index again.
   * So [body] must not wait for another thread that registers a type.
   * A write action waits for the read actions of other threads, so [body] must not run a write action or wait for the EDT.
   */
  inline fun inRegistryWindow(crossinline body: () -> Unit) {
    IElementType.withRegistryLock {
      val old = IElementType.push(IElementType.EMPTY_ARRAY)
      IElementType.push(old.copyOf())
      try {
        body()
      }
      finally {
        IElementType.push(old)
      }
    }
  }

  /**
   * Registers probe types until a type gets the registry index [index], and returns that type.
   * Call it inside [inRegistryWindow].
   */
  fun registerUpTo(index: Int): IElementType {
    require(IElementType.getAllocatedTypesCount() <= index) {
      "The registry already holds ${IElementType.getAllocatedTypesCount()} types, so no new type gets the index $index"
    }
    var n = 0
    while (true) {
      val type = IElementType("probe ${n++}", Language.ANY)
      if (type.registryIndex == index) {
        return type
      }
    }
  }
}
