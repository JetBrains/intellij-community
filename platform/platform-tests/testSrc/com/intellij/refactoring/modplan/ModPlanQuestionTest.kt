// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.codeInspection.options.OptCheckbox
import com.intellij.codeInspection.options.OptControl
import com.intellij.codeInspection.options.OptCustom
import com.intellij.codeInspection.options.OptDropdown
import com.intellij.codeInspection.options.OptGroup
import com.intellij.codeInspection.options.OptPane
import com.intellij.codeInspection.options.OptString
import com.intellij.codeInspection.options.OptionContainer
import com.intellij.codeInspection.ui.OptPaneUtils
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModChooseAction
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModCommandExecutor
import com.intellij.modcommand.ModEditOptions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail

@TestApplication
class ModPlanQuestionTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myFixture by modPlanFixture(projectFixture)

  private enum class Mode { FIRST, SECOND }

  private val flag = ModPlanOption.bool("flag", false) { "Flag" }
  private val mode = ModPlanOption.choice("mode", Mode::class.java, Mode.FIRST, { "Mode" }) { it.name.lowercase() }
  private val nested = ModPlanOption.bool("nested", true) { "Nested" }
  private val receivedValues = ArrayList<ModPlanOptionValues>()

  /** A group with a checkbox that enables [nested], and the dropdown of [mode]. */
  private fun form(storage: ModPlanQuestion.Storage? = null): ModPlanQuestion.Form = ModPlanQuestion.Form(
    OptPane.pane(OptPane.group("Group", OptPane.checkbox("flag", "Flag", OptPane.checkbox("nested", "Nested")), OptPane.dropdown("mode", "Mode", Mode::class.java) { it.name })),
    listOf(flag, nested, mode),
    storage,
  )

  private inner class StubQuestion : ModPlanQuestion.Custom {
    override fun options(): List<ModPlanOption<*>> = listOf(flag)

    override fun ask(project: Project, currentValues: ModPlanOptionValues): ModPlanOptionValues? {
      fail("A custom question must not be asked yet")
      return null
    }
  }

  private fun ask(question: ModPlanQuestion, initialValues: ModPlanOptionValues = ModPlanOptionValues.EMPTY): ModEditOptions<*> {
    return ModPlanQuestion.askCommand("Title", question, initialValues) { answers ->
      receivedValues.add(answers)
      ModCommand.nop()
    } as ModEditOptions<*>
  }

  /** Answers with [answers], as its UI would; null stands for the cancel of the UI. */
  private inner class AnsweringQuestion(private val answers: ModPlanOptionValues?) : ModPlanQuestion.Custom {
    override fun options(): List<ModPlanOption<*>> = listOf(flag)

    override fun ask(project: Project, currentValues: ModPlanOptionValues): ModPlanOptionValues? = answers
  }

  private class NoOptionsQuestion : ModPlanQuestion.Custom {
    override fun options(): List<ModPlanOption<*>> = emptyList()

    override fun ask(project: Project, currentValues: ModPlanOptionValues): ModPlanOptionValues = currentValues
  }

  @Test
  fun `test a form of one option is answered by an explicit value of its option`() {
    val answers = ModPlanOptionValues.EMPTY.with(flag, false)

    assertTrue(ModPlanQuestion.Form.of(listOf(flag), null).isAnswered(answers))
    assertFalse(ModPlanQuestion.Form.of(listOf(mode), null).isAnswered(answers))
  }

  @Test
  fun `test a custom question is answered when all its optionValues have explicit values`() {
    val customQuestion = StubQuestion()
    val noOptionsQuestion = NoOptionsQuestion()
    val answers = ModPlanOptionValues.EMPTY.with(flag, true)

    assertFalse(customQuestion.isAnswered(ModPlanOptionValues.EMPTY))
    assertTrue(customQuestion.isAnswered(answers))
    assertFalse(noOptionsQuestion.isAnswered(answers))
  }

  private fun chooser(): ModPlanQuestion.Chooser<Boolean> =
    ModPlanQuestion.Chooser.yesNo(flag, "Rename the flag too?", "Rename the flag", "Keep the flag")

  /** @return the answers of the [ModChooseAction] that [askCommand][ModPlanQuestion.askCommand] gives for [question], in their order */
  private fun chooseActions(question: ModPlanQuestion, initialValues: ModPlanOptionValues): ModChooseAction =
    ModPlanQuestion.askCommand("Title", question, initialValues) { answers ->
      receivedValues.add(answers)
      ModCommand.nop()
    } as ModChooseAction

  @Test
  fun `test a chooser is answered by an explicit value of its option`() {
    assertFalse(chooser().isAnswered(ModPlanOptionValues.EMPTY))
    assertTrue(chooser().isAnswered(ModPlanOptionValues.EMPTY.with(flag, true)))
  }

  @Test
  fun `test a chooser is asked with its whole question, and the answer of the current value comes first`() {
    val file = myFixture.addFileToProject("a.txt", "a")
    val context = ActionContext.from(null, file)

    val byDefault = chooseActions(chooser(), ModPlanOptionValues.EMPTY)
    val afterYes = chooseActions(chooser(), ModPlanOptionValues.EMPTY.with(flag, true))

    assertEquals("Rename the flag too?", byDefault.title())
    assertEquals(listOf("Keep the flag", "Rename the flag"), runReadActionBlocking { byDefault.actions().map { it.getPresentation(context)!!.name } })
    assertEquals(listOf("Rename the flag", "Keep the flag"), runReadActionBlocking { afterYes.actions().map { it.getPresentation(context)!!.name } })
  }

  @Test
  fun `test the action of an answer gives its value to the next command`() {
    val file = myFixture.addFileToProject("a.txt", "a")
    val context = ActionContext.from(null, file)
    val actions = chooseActions(chooser(), ModPlanOptionValues.EMPTY).actions()

    runReadActionBlocking { actions.forEach { it.perform(context) } }

    assertEquals(listOf(false, true), receivedValues.map { it.get(flag) })
  }

  @Test
  fun `test batch execution of a chooser keeps the current value`() {
    val file = myFixture.addFileToProject("a.txt", "a")

    ModCommandExecutor.getInstance().executeInBatch(ActionContext.from(null, file), chooseActions(chooser(), ModPlanOptionValues.EMPTY.with(flag, true)))

    assertTrue(receivedValues.single().get(flag))
  }

  @Test
  fun `test batch execution of the command uses the defaults`() {
    val file = myFixture.addFileToProject("a.txt", "a")

    ModCommandExecutor.getInstance().executeInBatch(ActionContext.from(null, file), ask(ModPlanQuestion.Form.of(listOf(flag, mode), null)))

    assertFalse(receivedValues.single().get(flag))
    assertEquals(Mode.FIRST, receivedValues.single().get(mode))
  }

  @Test
  fun `test answers become optionValues`() {
    ask(ModPlanQuestion.Form.of(listOf(flag, mode), null)).applyOptions(mapOf("flag" to true, "mode" to "SECOND"))

    assertTrue(receivedValues.single().get(flag))
    assertEquals(Mode.SECOND, receivedValues.single().get(mode))
  }

  @Test
  fun `test choice option is a dropdown and boolean a checkbox`() {
    val checkbox = (ask(ModPlanQuestion.Form.of(listOf(flag), null)).containerSupplier().get() as OptionContainer)
      .optionsPane.components().single() as OptCheckbox
    val dropdown = (ask(ModPlanQuestion.Form.of(listOf(mode), null)).containerSupplier().get() as OptionContainer)
      .optionsPane.components().single() as OptDropdown

    assertEquals("flag", checkbox.bindId())
    assertEquals("mode", dropdown.bindId())
    assertEquals(listOf("FIRST", "SECOND"), dropdown.options().map { it.key() })
  }

  @Test
  fun `test a custom question is a dialog with the UI of the question`() {
    val customQuestion = StubQuestion()
    val customCommand = ask(customQuestion, ModPlanOptionValues.EMPTY.with(mode, Mode.SECOND))

    val customContainer = customCommand.containerSupplier().get() as OptionContainer
    val customAnswers = customContainer.optionController.getOption(ModPlanQuestion.Custom.ANSWERS_BIND_ID) as ModPlanOptionValues
    customCommand.applyOptions(mapOf(ModPlanQuestion.Custom.ANSWERS_BIND_ID to customAnswers.with(flag, true)))

    assertEquals(ModPlanQuestion.Custom.COMPONENT_ID, (customContainer.optionsPane.components().single() as OptCustom).componentId())
    assertSame(customQuestion, customContainer.optionController.getOption(ModPlanQuestion.Custom.QUESTION_BIND_ID))
    assertEquals(Mode.SECOND, receivedValues.single().get(mode))
    assertTrue(receivedValues.single().get(flag))
  }

  @Test
  fun `test batch execution of a custom question keeps the initial values`() {
    val file = myFixture.addFileToProject("a.txt", "a")

    ModCommandExecutor.getInstance().executeInBatch(ActionContext.from(null, file), ask(StubQuestion(), ModPlanOptionValues.EMPTY.with(flag, true)))

    assertTrue(receivedValues.single().get(flag))
  }

  @Test
  fun `test the optionValues dialog of a custom question shows the UI of the question instead`(): Unit = timeoutRunBlocking {
    val answers = ModPlanOptionValues.EMPTY.with(flag, true)
    val container = ask(AnsweringQuestion(answers)).containerSupplier().get() as OptionContainer
    var accepted = false

    withContext(Dispatchers.EDT) {
      OptPaneUtils.editOptions(myFixture.project, container, "Title") { accepted = true }

      assertTrue(accepted)
      assertEquals(answers, container.optionController.getOption(ModPlanQuestion.Custom.ANSWERS_BIND_ID))
    }
  }

  @Test
  fun `test the cancel of the UI of a custom question cancels the step`(): Unit = timeoutRunBlocking {
    var accepted = false

    withContext(Dispatchers.EDT) {
      OptPaneUtils.editOptions(myFixture.project, ask(AnsweringQuestion(null)).containerSupplier().get() as OptionContainer, "Title") { accepted = true }

      assertFalse(accepted)
    }
  }

  @Test
  fun `test several optionValues make one form with their controls in order`() {
    val formQuestion = ModPlanQuestion.Form.of(listOf(flag, mode), null)

    val components = (ask(formQuestion).containerSupplier().get() as OptionContainer).optionsPane.components()

    assertEquals(listOf("flag", "mode"), components.map { (it as OptControl).bindId() })
    assertFalse(formQuestion.isAnswered(ModPlanOptionValues.EMPTY.with(flag, true)))
  }

  @Test
  fun `test a form shows its pane as it is`() {
    val layoutForm = form()

    val pane = (ask(layoutForm).containerSupplier().get() as OptionContainer).optionsPane

    assertSame(layoutForm.pane(), pane)
    val group = pane.components().single() as OptGroup
    val checkbox = group.children()[0] as OptCheckbox
    assertEquals("flag", checkbox.bindId())
    assertEquals("nested", (checkbox.children().single() as OptCheckbox).bindId())
    assertEquals("mode", (group.children()[1] as OptDropdown).bindId())
  }

  @Test
  fun `test the rows of a form stand in the groups of their files, each with its edit box under its checkbox`() {
    val renames = ModPlanOption.text("renames", "") { "Renames" }
    val rows = listOf(
      ModPlanQuestion.ValueRow("a", "foo (line 1)", "A.java"),
      ModPlanQuestion.ValueRow("b", "bar (line 2)", "B.java"),
      ModPlanQuestion.ValueRow("c", "fooList (line 3)", "A.java"),
      ModPlanQuestion.ValueRow("d", "baz", null),
    )

    val command = ask(ModPlanQuestion.Form.ofValueRows(renames, "Rename variables", "New name", rows, null))
    val group = (command.containerSupplier().get() as OptionContainer).optionsPane.components().single() as OptGroup
    command.applyOptions(mapOf("renames2Chosen" to true, "renames2Value" to "barList"))

    assertEquals("Rename variables", group.label().label())
    assertEquals(listOf("A.java", "B.java"), group.children().filterIsInstance<OptGroup>().map { it.label().label() })
    val fileA = group.children()[0] as OptGroup
    assertEquals(listOf("renames0Chosen", "renames2Chosen"), fileA.children().map { (it as OptCheckbox).bindId() })
    val row = fileA.children()[1] as OptCheckbox
    assertEquals("fooList (line 3)", row.label().label())
    val editBox = row.children().single() as OptString
    assertEquals("renames2Value", editBox.bindId())
    assertEquals("New name", editBox.splitLabel().label())
    assertEquals("renames3Chosen", (group.children()[2] as OptCheckbox).bindId())
    assertEquals("barList", receivedValues.single().valueOf(renames, "c"))
    assertTrue(receivedValues.single().isChosen(renames, "c"))
  }

  @Test
  fun `test a key checkbox chooses its key, and a key checkbox under it chooses the key in another option`() {
    val members = ModPlanOption.text("members", "") { "Members" }
    val abstractMembers = ModPlanOption.text("abstractMembers", "") { "Abstract members" }
    val keyCheckboxes = ArrayList<ModPlanQuestion.KeyCheckbox>()
    val abstractFoo = ModPlanQuestion.Form.keyCheckbox(keyCheckboxes, abstractMembers, "foo /A.java:1:5", "Make abstract")
    val foo = ModPlanQuestion.Form.keyCheckbox(keyCheckboxes, members, "foo /A.java:1:5", "foo()", abstractFoo)
    val bar = ModPlanQuestion.Form.keyCheckbox(keyCheckboxes, members, "bar /A.java:2:5", "bar()")
    val form = ModPlanQuestion.Form(OptPane.pane(OptPane.group("Members", foo, bar)), listOf(members, abstractMembers), null, keyCheckboxes)
    val initialValues = ModPlanOptionValues.EMPTY.with(members, "bar /A.java:2:5\nbaz /A.java:3:5")

    ask(form, initialValues).applyOptions(mapOf("members_1" to true, "abstractMembers_0" to true, "members_2" to false))

    assertEquals(listOf("abstractMembers_0", "members_1", "members_2"), keyCheckboxes.map { it.bindId() })
    assertEquals("members_1", foo.bindId())
    assertEquals("abstractMembers_0", (foo.children().single() as OptCheckbox).bindId())
    assertEquals(setOf("baz /A.java:3:5", "foo /A.java:1:5"), receivedValues.single().chosenKeys(members))
    assertEquals(setOf("foo /A.java:1:5"), receivedValues.single().chosenKeys(abstractMembers))
  }

  @Test
  fun `test a form refuses a key checkbox that it does not list`() {
    val members = ModPlanOption.text("members", "") { "Members" }
    val foo = ModPlanQuestion.Form.keyCheckbox(ArrayList(), members, "foo /A.java:1:5", "foo()")

    assertThrows(IllegalArgumentException::class.java) {
      ModPlanQuestion.Form(OptPane.pane(foo), listOf(members), null)
    }
  }

  @Test
  fun `test the answers of a form become optionValues`() {
    ask(form()).applyOptions(mapOf("flag" to true, "nested" to false, "mode" to "SECOND"))

    assertTrue(receivedValues.single().get(flag))
    assertFalse(receivedValues.single().get(nested))
    assertEquals(Mode.SECOND, receivedValues.single().get(mode))
  }

  @Test
  fun `test batch execution of a form takes the defaults`() {
    val file = myFixture.addFileToProject("a.txt", "a")

    ModCommandExecutor.getInstance().executeInBatch(ActionContext.from(null, file), ask(form()))

    assertFalse(receivedValues.single().get(flag))
    assertTrue(receivedValues.single().get(nested))
    assertEquals(Mode.FIRST, receivedValues.single().get(mode))
  }

  @Test
  fun `test a form is answered when all its optionValues have explicit values`() {
    val formQuestion = form()
    val partialValues = ModPlanOptionValues.EMPTY.with(flag, true).with(nested, false)

    assertFalse(formQuestion.isAnswered(partialValues))
    assertTrue(formQuestion.isAnswered(partialValues.with(mode, Mode.FIRST)))
  }

  @Test
  fun `test a form needs one control for each of its optionValues`() {
    assertThrows(IllegalArgumentException::class.java) {
      ModPlanQuestion.Form(OptPane.pane(OptPane.checkbox("flag", "Flag")), listOf(flag, mode), null)
    }
    assertThrows(IllegalArgumentException::class.java) {
      ModPlanQuestion.Form(OptPane.pane(OptPane.checkbox("nested", "Nested")), listOf(flag), null)
    }
  }

  @Test
  fun `test the validator of a form gives the error of the answers at its control`() {
    val validatedForm = form().withValidator(ModPlanQuestion.Validator("mode") { answers ->
      if (answers.get(flag) && answers.get(mode) == Mode.SECOND) {
        "The second mode takes no flag"
      }
      else {
        null
      }
    })
    val container = ask(validatedForm).containerSupplier().get() as OptionContainer

    container.optionController.setOption("flag", true)
    assertNull(container.findFormError())
    container.optionController.setOption("mode", "SECOND")
    assertEquals(OptionContainer.FormError("mode", "The second mode takes no flag"), container.findFormError())
  }

  @Test
  fun `test a form refuses a validator whose control is not in the pane`() {
    assertThrows(IllegalArgumentException::class.java) {
      form().withValidator(ModPlanQuestion.Validator("unknown") { null })
    }
  }

  @Test
  fun `test a form gives its storage and a custom question none`() {
    val storage = object : ModPlanQuestion.Storage {
      override fun load(optionValues: ModPlanOptionValues): ModPlanOptionValues = optionValues

      override fun store(answers: ModPlanOptionValues) {}
    }

    assertSame(storage, form(storage).storage())
    assertNull(StubQuestion().storage())
  }
}
