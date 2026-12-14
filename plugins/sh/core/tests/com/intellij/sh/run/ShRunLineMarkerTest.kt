package com.intellij.sh.run

import com.intellij.openapi.actionSystem.ActionWithDelegate
import com.intellij.openapi.editor.markup.GutterIconRenderer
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
  fun testRunMarkerClickOpensPopupWithRunAndModifyRunConfiguration() {
    myFixture.addFileToProject("popup.sh", "#!/usr/bin/env bash")
    val renderer = myFixture.findAllGutters("popup.sh").single() as GutterIconRenderer

    assertThat(renderer.clickAction).isNull()
    assertThat(renderer.popupMenuActions!!.getChildren(null).map { (it as ActionWithDelegate<*>).delegate })
      .hasExactlyElementsOfTypes(ShRunFileAction::class.java, ShModifyRunConfigurationAction::class.java)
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
