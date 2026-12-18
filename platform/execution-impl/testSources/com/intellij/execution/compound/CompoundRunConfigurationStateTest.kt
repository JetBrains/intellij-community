// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.compound

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A save that checks the modification count must see each edit, so the setter must update the options at once. */
@TestApplication
class CompoundRunConfigurationStateTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @Test
  fun `setConfigurationsWithTargets bumps the options modification count`() {
    val project = projectFixture.get()
    val compound = CompoundRunConfiguration("compound", project)
    val member = CompoundRunConfiguration("member", project)
    val options = compound.state!!
    val countBeforeEdit = options.modificationCount

    compound.setConfigurationsWithoutTargets(listOf(member))

    assertThat(options.modificationCount).isGreaterThan(countBeforeEdit)
    assertThat(options.configurations.map { it.type to it.name }).containsExactly(member.type.id to "member")
  }
}
