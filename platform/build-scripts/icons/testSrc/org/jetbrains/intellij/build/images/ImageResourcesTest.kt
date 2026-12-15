// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.images

import org.junit.jupiter.api.Disabled

class CommunityImageResourcesOptimumSizeTest : ImageResourcesTestBase() {
  companion object {
    @JvmStatic
    fun data(): Collection<Array<Any?>> {
      return collectIconsWithNonOptimumSize(TestRoot.COMMUNITY)
    }
  }
}

@Disabled
class AllImageResourcesSanityTest : ImageResourcesTestBase() {
  companion object {
    @JvmStatic
    fun data(): Collection<Array<Any?>> {
      return collectBadIcons(TestRoot.ALL, true)
    }
  }
}

@Disabled
class AllImageResourcesOptimumSizeTest : ImageResourcesTestBase() {
  companion object {
    @JvmStatic
    fun data(): Collection<Array<Any?>> {
      return collectIconsWithNonOptimumSize(TestRoot.ALL, false, true)
    }
  }
}

@Disabled
class AllIconClassesTest : ImageResourcesTestBase() {
  companion object {
    @JvmStatic
    fun data(): Collection<Array<Any?>> {
      return collectNonRegeneratedIconClasses(TestRoot.ALL)
    }
  }
}
