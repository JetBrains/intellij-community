// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.images

class CommunityIconClassesTest : ImageResourcesTestBase() {
  companion object {
    @JvmStatic
    fun data(): Collection<Array<Any?>> {
      return collectNonRegeneratedIconClasses(TestRoot.COMMUNITY)
    }
  }
}
