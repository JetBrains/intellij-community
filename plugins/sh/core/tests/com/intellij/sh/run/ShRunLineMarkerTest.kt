package com.intellij.sh.run

import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class ShRunLineMarkerTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @Test
  fun testRunMarkerPresenceInSmartMode() {
    myFixture.addFileToProject("script.sh", "#!/usr/bin/env bash")
    assertThat(myFixture.findAllGutters("script.sh")).hasSize(1)
  }

  @Test
  fun testRunMarkerPresenceInDumbMode() {
    myFixture.addFileToProject("script.sh", "#!/usr/bin/env bash")
    CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, myFixture.testRootDisposable)
    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.project) {
      assertThat(myFixture.findAllGutters("script.sh")).hasSize(1)
    }
  }
}
