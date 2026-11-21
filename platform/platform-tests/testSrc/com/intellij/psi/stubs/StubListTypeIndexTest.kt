// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.stubs

import com.intellij.testFramework.common.ElementTypeRegistryTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Checks that [StubList] keeps an element type index that does not fit 16 bits.
 */
@Suppress("SuspiciousPackagePrivateAccess")
@TestApplication
class StubListTypeIndexTest {
  @Test
  fun stubListKeepsAnIndexAbove65535() {
    val list = MaterialStubList(2)
    list.addStub(0, -1, 70_000)
    assertThat(list.getStubTypeIndex(0)).isEqualTo(70_000)
  }

  @Test
  fun stubListResolvesAnIndexAbove65535() {
    ElementTypeRegistryTestUtil.inRegistryWindow {
      val type = ElementTypeRegistryTestUtil.registerUpTo(70_000)
      val list = MaterialStubList(2)
      list.addStub(0, -1, type.registryIndex)
      assertThat(list.getStubElementType(0)).isSameAs(type)
      assertThat(list.getStubTypeIndex(0)).isEqualTo(70_000)
    }
  }

  @Test
  fun mostlyUShortIntListRoundTrips() {
    val values = intArrayOf(65_534, 65_535, 70_000, -1)
    val list = MostlyUShortIntList(4)
    for (value in values) {
      list.add(value)
    }
    for ((i, value) in values.withIndex()) {
      assertThat(list.get(i)).isEqualTo(value)
    }
  }
}
