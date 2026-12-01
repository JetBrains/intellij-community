// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.intelliLang

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.junit5.SystemPropertyClassLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@SystemPropertyClassLevel(TrustedProjects.TRUST_HEADLESS_DISABLED_PROPERTY, "false")
class ProjectInjectionTrustTest {
  private val project by projectFixture()

  @Test
  fun `project injections apply only in a trusted project`() {
    TrustedProjects.setProjectTrusted(project, false)
    val configuration = Configuration.getProjectInstance(project) as Configuration.Prj
    configuration.loadState(JDOMUtil.load("""
      <component name="${Configuration.COMPONENT_NAME}">
        <injection language="RegExp" injector-id="$INJECTOR_ID">
          <display-name>untrusted</display-name>
          <place><![CDATA[psiElement().withText("x")]]></place>
        </injection>
      </component>
    """.trimIndent()))
    assertEquals(1, configuration.getOwnInjections(INJECTOR_ID).size)
    assertTrue(configuration.getInjections(INJECTOR_ID).none { it.displayName == "untrusted" })
    assertTrue(configuration.getInjectionsByLanguageId("RegExp").none { it.displayName == "untrusted" })

    val countBeforeTrust = configuration.modificationCount
    TrustedProjects.setProjectTrusted(project, true)

    assertTrue(configuration.modificationCount > countBeforeTrust)
    assertTrue(configuration.getInjections(INJECTOR_ID).any { it.displayName == "untrusted" })
  }

  private companion object {
    const val INJECTOR_ID = "xml"
  }
}
