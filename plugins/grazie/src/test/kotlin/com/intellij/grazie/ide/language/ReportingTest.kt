package com.intellij.grazie.ide.language

import ai.grazie.nlp.langs.Language
import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.daemon.impl.actions.IntentionActionWithFixAllOption
import com.intellij.codeInsight.intention.CustomizableIntentionAction
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.IntentionActionBean
import com.intellij.codeInsight.intention.impl.config.IntentionManagerImpl
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.grazie.GrazieBundle
import com.intellij.grazie.GrazieTestFixture
import com.intellij.grazie.ide.TextProblemSeverities
import com.intellij.grazie.ide.inspection.grammar.GrazieInspection
import com.intellij.grazie.ide.inspection.grammar.quickfix.GrazieReplaceTypoQuickFix
import com.intellij.grazie.spellcheck.TypoProblem
import com.intellij.grazie.text.CheckerRunner
import com.intellij.grazie.text.Rule
import com.intellij.grazie.text.TextChecker
import com.intellij.grazie.text.TextContent
import com.intellij.grazie.text.TextExtractor
import com.intellij.grazie.text.TextProblem
import com.intellij.lang.ASTNode
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.MockProblemDescriptor
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.text.StringOperation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Locale

@TestApplication
class ReportingTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    GrazieTestFixture.maskSaxParserFactory(myFixture.testRootDisposable)
  }

  @Test
  fun `test local syntax checks articles and commas by default`() {
    myFixture.enableInspections(GrazieInspection(), GrazieInspection.Grammar())
    myFixture.configureByText("a.txt", "This is an mistake. If it does not rain tomorrow we will stay home.")
    val descriptions = myFixture.doHighlighting().mapNotNull { it.description }
    assertThat(descriptions).contains("Grazie.RuleEngine.En.Grammar.ARTICLE_FORM", "Grazie.RuleEngine.En.Punctuation.SUBORDINATION_COMMA")
  }

  @Test
  fun `test tooltip and description texts in inspection`() {
    val inspection = GrazieInspection()
    myFixture.enableInspections(inspection, GrazieInspection.Grammar())
    myFixture.configureByText("a.txt", "Hello there! You are best person!")
    val highlightings = myFixture.doHighlighting().filter { it.inspectionToolId == inspection.id }
    val info = assertThat(highlightings).singleElement().actual()
    assertEquals(TextProblemSeverities.GRAMMAR_ERROR_ATTRIBUTES, info.type.attributesKey)
    val message = "A determiner may be missing."
    assertEquals(message, info.description)
    assertTrue(info.toolTip!!.matches(Regex(".*" + Regex.escape(message) + ".*Powered by LanguageTool.*")), info.toolTip)
  }

  @Test
  fun `test tooltip and description texts in commit annotator`() {
    configureCommit(myFixture, "Hello there! You are best person!")
    val info = assertThat(myFixture.doHighlighting().filter { it.description.contains("determiner") }).singleElement().actual()
    val message = "A determiner may be missing."
    assertEquals(message, info.description)
    assertTrue(info.toolTip!!.matches(Regex(".*" + Regex.escape(message) + ".*Powered by LanguageTool.*")), info.toolTip)
  }

  @Test
  fun `test changed range highlighting`() {
    myFixture.enableInspections(GrazieInspection::class.java, GrazieInspection.Grammar::class.java)
    myFixture.configureByText("a.txt", "Hello there! You <GRAMMAR_ERROR>are <caret>best</GRAMMAR_ERROR> person!")
    myFixture.checkHighlighting()

    val editor = myFixture.editor

    val intention = myFixture.findSingleIntention("are the best")
    val highlighted = assertThat((intention as CustomizableIntentionAction).getRangesToHighlight(editor, myFixture.file)).singleElement().actual()

    val text = editor.document.text
    assertEquals(TextRange(text.indexOf("are"), text.indexOf(" person")), highlighted.rangeInFile)
  }

  @Test
  fun `test quick fix presentation`() {
    myFixture.configureByText("a.txt", "Some text")
    val text = runReadAction { TextExtractor.findTextAt(myFixture.file, 0, TextContent.TextDomain.ALL)!! }
    val problem = mockProblem(text, TextRange(0, 1), listOf(
      " ", // should be visible
      "another suggestion", // plain normal suggestion
      "" // should not be rendered as an empty string
    ), emptyList())
    assertEquals(listOf("Fix 'this problem'", "' '", "another suggestion", "Remove"),
                 runReadAction { GrazieReplaceTypoQuickFix.getReplacementFixes(problem, emptyList()) }.map { it.name })
  }

  @Test
  fun `test batch quick fix presence`() {
    myFixture.configureByText("a.txt", "Some text")
    val range = TextRange(0, 1)
    val text = runReadAction { TextExtractor.findTextAt(myFixture.file, 0, TextContent.TextDomain.ALL)!! }
    val problem = mockProblemWithSuggestions(text, range, listOf(
      object: TextProblem.Suggestion {
        override fun getChanges(): List<StringOperation> = listOf(StringOperation.replace(range, "x"))
        override fun getPresentableText() = "x"
        override fun getBatchId() = "batchX"
      },
      object: TextProblem.Suggestion {
        override fun getChanges(): List<StringOperation> = listOf(StringOperation.replace(range, "y"))
        override fun getPresentableText() = "y"
      }
    ), emptyList())
    val fixes = runReadAction { GrazieReplaceTypoQuickFix.getReplacementFixes(problem, emptyList()) }
    assertEquals(listOf("Fix 'this problem'", "x", "y"), fixes.map { it.name })

    assertTrue((fixes[1] as CustomizableIntentionAction).isShowSubmenu)
    assertFalse((fixes[2] as CustomizableIntentionAction).isShowSubmenu)

    val applyBatch = assertThat((fixes[1] as IntentionActionWithFixAllOption).options).singleElement().actual()
    assertEquals(GrazieBundle.message("grazie.grammar.quickfix.apply.batch.text"), applyBatch.text)

    assertThat((fixes[2] as IntentionActionWithFixAllOption).options).isEmpty()
  }

  @Test
  fun `test quick fix sorting`() {
    myFixture.enableInspections(GrazieInspection(), GrazieInspection.Grammar())

    val testChecker = object: TextChecker() {
      override fun getRules(locale: Locale) = emptyList<Rule>()
      override fun check(extracted: TextContent): Collection<TextProblem> {
        val fixes = listOf(
          object : LocalQuickFix {
            override fun getFamilyName() = "z fix"
            override fun applyFix(project: Project, descriptor: ProblemDescriptor) {}
          },
          object : LocalQuickFix {
            override fun getFamilyName() = "a fix"
            override fun applyFix(project: Project, descriptor: ProblemDescriptor) {}
          },
          MockIntentionAndFix()
        )
        return listOf(mockProblem(extracted, TextRange(0, 1), listOf("first", "second", "last"), fixes))
      }
    }
    ExtensionTestUtil.maskExtensions(ExtensionPointName("com.intellij.grazie.textChecker"), listOf(testChecker), myFixture.testRootDisposable)

    ExtensionTestUtil.maskExtensions(
      IntentionManagerImpl.EP_INTENTION_ACTIONS, listOf(intentionBean<MockIntention>(), intentionBean<MockIntentionAndFix>()),
      myFixture.testRootDisposable
    )

    myFixture.configureByText("a.txt", "Some text")
    myFixture.doHighlighting()
    assertThat(myFixture.availableIntentions.map { it.text }.filter { !isAuxiliaryIntention(it) }).containsExactly(
      "this problem",
      "first", "second", "last", // first suggestions go in the specified order
      "z fix", "a fix", // then custom fixes, in the specified order
      "mock intention and fix", // if a custom fix overrides an intention, it's raised in the list
      "Ignore 'S' in this sentence", // then the built-in general context action
      "Configure rule 'something'…",
      "Accept all writing suggestions…",
      "mock intention", // normal intentions are at the bottom
    )
  }

  @Test
  fun `test YouTrack report action does not retain psi elements`() {
    myFixture.configureByText("a.txt", "mispelled")
    val range = TextRange(0, 9)
    val text = runReadAction { TextExtractor.findTextAt(myFixture.file, 0, TextContent.TextDomain.ALL)!! }
    val problem = TypoProblem(text, range, "mispelled", false) { setOf("misspelled") }

    val descriptor = runReadAction { MockProblemDescriptor(myFixture.file, "", ProblemHighlightType.GENERIC_ERROR_OR_WARNING) }
    val action = assertThat(runReadAction { CheckerRunner.toFixes(problem, descriptor) }.filter {
      it.familyName == GrazieBundle.message("grazie.report.bug.action.name")
    }).singleElement().actual()
    LeakHunter.checkLeak(action, ASTNode::class.java)
  }

  private inline fun <reified T> intentionBean() = IntentionActionBean().also {
    it.className = T::class.java.name
    it.pluginDescriptor = DefaultPluginDescriptor("grazie test")
  }

  private open class MockIntention: IntentionAction {
    override fun getText() = "mock intention"
    override fun getFamilyName() = text
    override fun isAvailable(project: Project, editor: Editor?, psiFile: PsiFile?) = true
    override fun invoke(project: Project, editor: Editor?, psiFile: PsiFile?) {}
    override fun startInWriteAction() = false
  }

  private class MockIntentionAndFix: MockIntention(), LocalQuickFix {
    override fun getText() = "mock intention and fix"
    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {}
  }

  private fun isAuxiliaryIntention(text: String) =
    text.contains("Edit inspection")
    || text.contains("Run inspection")
    || text.contains("Disable inspection")
    || text.contains("Disable highlighting, keep fix")
    || text.contains("Fix all")
    || text == CodeInsightBundle.message("assign.intention.shortcut")
    || text == CodeInsightBundle.message("edit.intention.shortcut")
    || text == CodeInsightBundle.message("remove.intention.shortcut")

  private fun mockProblem(text: TextContent, range: TextRange, corrections: List<String>, customFixes: List<LocalQuickFix>): TextProblem {
    return mockProblemWithSuggestions(text, range, corrections.map { TextProblem.Suggestion.replace(range, it) }, customFixes)
  }

  private fun mockProblemWithSuggestions(text: TextContent,
                                         range: TextRange,
                                         suggestions: List<TextProblem.Suggestion>,
                                         customFixes: List<LocalQuickFix>): TextProblem {
    val rule = object : Rule("something.something", Language.UNKNOWN, "something", "something") {
      override fun getDescription() = "something"
    }
    return object : TextProblem(rule, text, range) {
      override fun getShortMessage() = "this problem"
      override fun getDescriptionTemplate(isOnTheFly: Boolean) = "something"
      override fun getSuggestions() = suggestions
      override fun getCustomFixes() = customFixes
    }
  }
}
