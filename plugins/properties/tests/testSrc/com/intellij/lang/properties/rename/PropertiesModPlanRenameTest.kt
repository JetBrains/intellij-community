// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties.rename

import com.intellij.lang.properties.psi.PropertiesFile
import com.intellij.lang.properties.refactoring.rename.RenamePropertyProcessor
import com.intellij.psi.PsiElement
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class PropertiesModPlanRenameTest : BasePlatformTestCase() {
  fun `test key is renamed in every file of the bundle`() {
    val base = addPropertiesFile("messages.properties", "greeting=Hello\nfarewell=Bye\n")
    val german = addPropertiesFile("messages_de.properties", "greeting=Hallo\nfarewell=Tschuess\n")
    val greeting = findProperty(base, "greeting")
    assertInstanceOf(RenamePsiElementProcessor.forElement(greeting), RenamePropertyProcessor::class.java)

    ModPlanRenameTestSupport.renameOnModPlan(project, greeting, "welcome", ModPlanOptionValues.EMPTY)

    assertEquals("welcome=Hello\nfarewell=Bye\n", base.containingFile.text)
    assertEquals("welcome=Hallo\nfarewell=Tschuess\n", german.containingFile.text)
  }

  fun `test key that another property of the bundle holds is a conflict`() {
    val base = addPropertiesFile("messages.properties", "greeting=Hello\n")
    val german = addPropertiesFile("messages_de.properties", "greeting=Hallo\nwelcome=Willkommen\n")

    val plan = ModPlanRenameTestSupport.planOnModPlan(project, findProperty(base, "greeting"), "welcome", ModPlanOptionValues.EMPTY)

    val accepted = assertInstanceOf(plan, ModPlan.AcceptedPlan::class.java)
    assertTrue("the plan must name the key that the bundle holds", accepted.conflicts.needsConfirmation())
    assertEquals("greeting=Hello\n", base.containingFile.text)
    assertEquals("greeting=Hallo\nwelcome=Willkommen\n", german.containingFile.text)
  }

  private fun addPropertiesFile(name: String, text: String): PropertiesFile =
    myFixture.addFileToProject(name, text) as PropertiesFile

  private fun findProperty(file: PropertiesFile, key: String): PsiElement =
    file.findPropertyByKey(key)?.psiElement ?: error("no property $key in ${file.name}")
}
