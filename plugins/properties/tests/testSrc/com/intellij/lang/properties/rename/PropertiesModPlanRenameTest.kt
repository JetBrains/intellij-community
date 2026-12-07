// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties.rename

import com.intellij.lang.properties.psi.PropertiesFile
import com.intellij.lang.properties.refactoring.rename.RenamePropertyProcessor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiElement
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class PropertiesModPlanRenameTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @Test
  fun `test key is renamed in every file of the bundle`(): Unit = timeoutRunBlocking {
    val base = addPropertiesFile("messages.properties", "greeting=Hello\nfarewell=Bye\n")
    val german = addPropertiesFile("messages_de.properties", "greeting=Hallo\nfarewell=Tschuess\n")
    val greeting = findProperty(base, "greeting")
    assertInstanceOf(RenamePropertyProcessor::class.java, readAction { RenamePsiElementProcessor.forElement(greeting) })

    withContext(Dispatchers.EDT) {
      ModPlanRenameTestSupport.renameOnModPlan(myFixture.project, greeting, "welcome", ModPlanOptionValues.EMPTY)
    }

    assertEquals("welcome=Hello\nfarewell=Bye\n", readAction { base.containingFile.text })
    assertEquals("welcome=Hallo\nfarewell=Tschuess\n", readAction { german.containingFile.text })
  }

  @Test
  fun `test key that another property of the bundle holds is a conflict`(): Unit = timeoutRunBlocking {
    val base = addPropertiesFile("messages.properties", "greeting=Hello\n")
    val german = addPropertiesFile("messages_de.properties", "greeting=Hallo\nwelcome=Willkommen\n")

    val plan = ModPlanRenameTestSupport.planOnModPlan(myFixture.project, findProperty(base, "greeting"), "welcome", ModPlanOptionValues.EMPTY)

    val accepted = assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan)
    assertTrue(accepted.conflicts.needsConfirmation(), "the plan must name the key that the bundle holds")
    assertEquals("greeting=Hello\n", readAction { base.containingFile.text })
    assertEquals("greeting=Hallo\nwelcome=Willkommen\n", readAction { german.containingFile.text })
  }

  private fun addPropertiesFile(name: String, text: String): PropertiesFile =
    myFixture.addFileToProject(name, text) as PropertiesFile

  private suspend fun findProperty(file: PropertiesFile, key: String): PsiElement =
    readAction { file.findPropertyByKey(key)?.psiElement } ?: error("no property $key in ${file.name}")
}
