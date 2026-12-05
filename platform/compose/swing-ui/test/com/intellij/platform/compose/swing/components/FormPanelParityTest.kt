// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components

import androidx.compose.runtime.Composable
import com.intellij.icons.AllIcons
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.BottomGap
import com.intellij.ui.dsl.builder.DEFAULT_COMMENT_WIDTH
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.CheckBox
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.components.style.icon
import org.jetbrains.compose.swing.components.text.TextArea
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.style.accessibleDescription
import org.jetbrains.compose.swing.style.accessibleName
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.test.screenshot.assertImagesPixelPerfect
import org.jetbrains.compose.swing.test.screenshot.captureToImage
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Dimension
import java.awt.image.BufferedImage
import javax.swing.Icon
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.border.Border
import javax.swing.text.JTextComponent
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Asserts that a form built with [FormPanel] is laid out exactly as the same form built with `panel {}`.
 *
 * The platform is its own reference. Both sides are laid out by the same
 * [com.intellij.ui.dsl.builder.impl.buildGridForm] and measured by the same grid, so nothing either of
 * them shares can break this test. What it reports is a form described wrongly: [FormGridLayout] reading a
 * row, a group or a comment off the children as something other than what the `panel {}` declaration beside
 * it says, which is the only thing the two sides still do separately.
 *
 * Each case is declared twice, once per DSL, with equivalent controls. Components are paired by type and
 * declaration order. Icon labels are paired regardless of the label subclass.
 */
@TestApplication
class FormPanelParityTest {

  @Test
  fun rowsWithLabels() = assertParity(
    dsl = {
      row("Name:") { cell(newTextField()) }
      row("A rather longer label:") { cell(newTextField()) }
      row { cell(newCheckBox("A row with no label at all")) }
    },
    form = {
      FormRow("Name:") { TextFieldControl() }
      FormRow("A rather longer label:") { TextFieldControl() }
      FormRow { CheckBoxControl("A row with no label at all") }
    },
  )

  @Test
  fun mnemonicLabelsAndCallerDescriptions() = assertParity(
    dsl = {
      row("&Name:") {
        cell(newTextField().apply { accessibleContext.accessibleDescription = "Caller description" }).comment("Form description")
      }
    },
    form = {
      FormRow("&Name:", comment = "Form description") {
        TextField(state = rememberDocumentState(""), columns = 20, style = { accessibleDescription("Caller description") })
      }
    },
  )

  @Test
  fun rowsWithUnevenControlCounts() = assertParity(
    dsl = {
      row("One:") { cell(newTextField()) }
      row("Three:") {
        cell(newTextField())
        cell(newLabel("of"))
        cell(newTextField())
      }
      row("Two:") {
        cell(newTextField())
        cell(newTextField())
      }
    },
    form = {
      FormRow("One:") { TextFieldControl() }
      FormRow("Three:") {
        TextFieldControl()
        LabelControl("of")
        TextFieldControl()
      }
      FormRow("Two:") {
        TextFieldControl()
        TextFieldControl()
      }
    },
  )

  @Test
  fun controlsThatFillTheWidthTheyAreGiven() = assertParity(
    dsl = {
      row("Filled:") { cell(newTextField()).align(AlignX.FILL) }
      row { cell(newTextField()).align(AlignX.FILL) }
      row("Filled, then not:") {
        cell(newTextField()).align(AlignX.FILL)
        cell(newLabel("after"))
      }
    },
    form = {
      FormRow("Filled:") { TextFieldControl(SwingModifier.align(FormAlignX.FILL)) }
      FormRow { TextFieldControl(SwingModifier.align(FormAlignX.FILL)) }
      FormRow("Filled, then not:") {
        TextFieldControl(SwingModifier.align(FormAlignX.FILL))
        LabelControl("after")
      }
    },
  )

  @Test
  fun widthGroupsAcrossRows() = assertParity(
    dsl = {
      row("Short:") { cell(newLabel("short")).widthGroup("fields") }
      row("Long:") { cell(newLabel("a much longer field")).widthGroup("fields") }
    },
    form = {
      FormRow("Short:") { LabelControl("short", SwingModifier.widthGroup("fields")) }
      FormRow("Long:") { LabelControl("a much longer field", SwingModifier.widthGroup("fields")) }
    },
  )

  @Test
  fun columnsThatUseTheSpareWidth() = assertParity(
    dsl = {
      row {
        cell(newTextField()).resizableColumn().align(AlignX.FILL)
        cell(newLabel("after"))
      }
    },
    form = {
      FormRow {
        TextFieldControl(SwingModifier.align(FormAlignX.FILL).resizableColumn())
        LabelControl("after")
      }
    },
  )

  @Test
  fun labelsAboveControls() = assertParity(
    dsl = {
      row { cell(newTextField()).label("Above:", LabelPosition.TOP).align(AlignX.FILL) }
    },
    form = {
      FormRow("Above:", labelPosition = FormLabelPosition.TOP) { TextFieldControl(SwingModifier.align(FormAlignX.FILL)) }
    },
  )

  @Test
  fun controlsThatFillBothAxes() = assertParity(
    dsl = {
      row { cell(newScrollPane()).resizableColumn().align(Align.FILL) }.resizableRow()
    },
    form = {
      FormRow(resizable = true) { ScrollPaneControl(SwingModifier.align(FormAlignX.FILL).align(FormAlignY.FILL).resizableColumn()) }
    },
  )

  @Test
  fun columnGaps() = assertParity(
    dsl = {
      row {
        cell(newTextField()).gap(RightGap.COLUMNS)
        cell(newLabel("after"))
      }
    },
    form = {
      FormRow {
        TextFieldControl(SwingModifier.gap(FormRightGap.COLUMNS))
        LabelControl("after")
      }
    },
  )

  @Test
  fun commentsWithCustomWrapWidths() = assertParity(
    dsl = {
      row("Output:") { cell(newTextField()).comment(LONG_COMMENT, 120) }
    },
    form = {
      FormRow("Output:", comment = LONG_COMMENT, commentMaxLineLength = 120) { TextFieldControl() }
    },
  )

  @Test
  fun comments() = assertParity(
    dsl = {
      row("Port:") { cell(newTextField()).comment("0 picks a free port") }
      row("Host:") { cell(newTextField()) }
      row { cell(newCheckBox("Use a proxy")).comment("A comment under a checkbox steps in past its box") }
      row { cell(newCheckBox("No comment here")) }
    },
    form = {
      FormRow("Port:", comment = "0 picks a free port") { TextFieldControl() }
      FormRow("Host:") { TextFieldControl() }
      FormRow(comment = "A comment under a checkbox steps in past its box") { CheckBoxControl("Use a proxy") }
      FormRow { CheckBoxControl("No comment here") }
    },
  )

  @Test
  fun labelGapDependsOnWhatFollowsIt() = assertParity(
    dsl = {
      row("Mode:") { cell(newCheckBox("Brave")) }
      row("Text:") { cell(newTextField()) }
      row("Nothing after me:") { }
    },
    form = {
      FormRow("Mode:") { CheckBoxControl("Brave") }
      FormRow("Text:") { TextFieldControl() }
      FormRow("Nothing after me:") { }
    },
  )

  @Test
  fun groupsAndSeparators() = assertParity(
    dsl = {
      row { cell(newCheckBox("Before the group")) }
      group("Proxy") {
        row("Host:") { cell(newTextField()) }
        row("Port:") { cell(newTextField()) }
      }
      separator()
      group("Not indented", indent = false) {
        row { cell(newCheckBox("Flush with the group title")) }
      }
      row { cell(newCheckBox("After the groups")) }
    },
    form = {
      FormRow { CheckBoxControl("Before the group") }
      FormGroup("Proxy") {
        FormRow("Host:") { TextFieldControl() }
        FormRow("Port:") { TextFieldControl() }
      }
      FormSeparator()
      FormGroup("Not indented", indent = false) {
        FormRow { CheckBoxControl("Flush with the group title") }
      }
      FormRow { CheckBoxControl("After the groups") }
    },
  )

  @Test
  fun nestedGroups() = assertParity(
    dsl = {
      group("Outer") {
        row("Outer field:") { cell(newTextField()) }
        group("Inner") {
          row("Inner field:") { cell(newTextField()) }
        }
      }
    },
    form = {
      FormGroup("Outer") {
        FormRow("Outer field:") { TextFieldControl() }
        FormGroup("Inner") {
          FormRow("Inner field:") { TextFieldControl() }
        }
      }
    },
  )

  @Test
  fun indentedRows() = assertParity(
    dsl = {
      row { cell(newCheckBox("Enable")) }
      indent {
        row("Under the indent:") { cell(newTextField()) }
        row { cell(newCheckBox("Also indented")) }
        indent {
          row { cell(newCheckBox("Twice indented")) }
        }
      }
    },
    form = {
      FormRow { CheckBoxControl("Enable") }
      FormIndent {
        FormRow("Under the indent:") { TextFieldControl() }
        FormRow { CheckBoxControl("Also indented") }
        FormIndent {
          FormRow { CheckBoxControl("Twice indented") }
        }
      }
    },
  )

  @Test
  fun commentOnARowOfItsOwn() = assertParity(
    dsl = {
      row { cell(newCheckBox("Enable")) }
      row { comment("A comment on a row of its own, wrapped to the width of the form") }
      row("After:") { cell(newTextField()) }
    },
    form = {
      FormRow { CheckBoxControl("Enable") }
      FormComment("A comment on a row of its own, wrapped to the width of the form")
      FormRow("After:") { TextFieldControl() }
    },
  )

  /**
   * A comment beside a control takes the width it asks for, and the controls before it stand where they would
   * without it.
   *
   * `panel {}` gives such a comment the width the row has left, which is not reproduced: a row here holds only
   * the controls it was written with, where the row it replaces holds one comment per state and hides all but
   * one, so a comment that fills a middle column there fills to the end of the row here - and a row whose last
   * cell claims the rest of the width stands 3px narrower and shorter than the rows around it. A row that
   * wants the width says `align(FormAlignX.FILL)`.
   *
   * Which is why only the `panel {}` side names a line length: it fills whenever the length is
   * [com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP], so it has to be told not to. `Comment` keeps that
   * as its default and fills nothing, so there is nothing to opt out of on this side.
   */
  @Test
  fun commentsBesideAControl() = assertParity(
    dsl = {
      row {
        cell(newCheckBox("Enable"))
        comment("Short enough to leave room", maxLineLength = DEFAULT_COMMENT_WIDTH)
      }
      row { cell(newTextField()) }
    },
    form = {
      FormRow {
        CheckBoxControl("Enable")
        Comment("Short enough to leave room")
      }
      FormRow { TextFieldControl() }
    },
  )

  /** A wrapping comment with an explicit alignment other than FILL is no longer held to the width it is given. */
  @Test
  fun wrappingCommentAlignedRight() = assertParity(
    dsl = {
      row { comment(LONG_COMMENT).align(AlignX.RIGHT) }
      row("After:") { cell(newTextField()) }
    },
    form = {
      FormRow { Comment(LONG_COMMENT, SwingModifier.align(FormAlignX.RIGHT)) }
      FormRow("After:") { TextFieldControl() }
    },
  )

  @Test
  fun wrappingCommentAlignedCenter() = assertParity(
    dsl = {
      row { comment(LONG_COMMENT).align(AlignX.CENTER) }
      row("After:") { cell(newTextField()) }
    },
    form = {
      FormRow { Comment(LONG_COMMENT, SwingModifier.align(FormAlignX.CENTER)) }
      FormRow("After:") { TextFieldControl() }
    },
  )

  /** An icon before the text it belongs to keeps a small gap, not the gap between two unrelated controls. */
  @Test
  fun aControlThatKeepsASmallGapFromTheNextOne() = assertParity(
    dsl = {
      row {
        cell(newTextField())
        icon(AllIcons.General.Error).gap(RightGap.SMALL).component.accessibleContext.accessibleName = "Error"
        comment("Something is wrong with it", maxLineLength = DEFAULT_COMMENT_WIDTH)
      }
      row {
        cell(newTextField())
        icon(AllIcons.General.Error).component.accessibleContext.accessibleName = "Error"
        cell(newLabel("a whole gap away"))
      }
    },
    form = {
      FormRow {
        TextFieldControl()
        IconControl(SwingModifier.gap(FormRightGap.SMALL))
        Comment("Something is wrong with it")
      }
      FormRow {
        TextFieldControl()
        IconControl()
        LabelControl("a whole gap away")
      }
    },
  )

  @Test
  fun rowsThatKeepTheirDistance() = assertParity(
    dsl = {
      row { cell(newCheckBox("Enable")) }.bottomGap(BottomGap.SMALL)
      row { cell(newLabel("First client")) }.topGap(TopGap.SMALL)
      row { cell(newTextField()) }
      row { cell(newLabel("Second client")) }.topGap(TopGap.SMALL)
      row { cell(newTextField()) }
      row { cell(newLabel("Set apart further")) }.topGap(TopGap.MEDIUM)
      row { cell(newTextField()) }
    },
    form = {
      FormRow(bottomGap = FormGap.SMALL) { CheckBoxControl("Enable") }
      FormRow(topGap = FormGap.SMALL) { LabelControl("First client") }
      FormRow { TextFieldControl() }
      FormRow(topGap = FormGap.SMALL) { LabelControl("Second client") }
      FormRow { TextFieldControl() }
      FormRow(topGap = FormGap.MEDIUM) { LabelControl("Set apart further") }
      FormRow { TextFieldControl() }
    },
  )

  @Test
  fun aGapAskedForOnBothSidesOfTheSameSeamIsTakenOnce() = assertParity(
    dsl = {
      row { cell(newCheckBox("Above")) }.bottomGap(BottomGap.SMALL)
      row { cell(newCheckBox("Below")) }.topGap(TopGap.SMALL)
      row("Nothing asked for here:") { cell(newTextField()) }
    },
    form = {
      FormRow(bottomGap = FormGap.SMALL) { CheckBoxControl("Above") }
      FormRow(topGap = FormGap.SMALL) { CheckBoxControl("Below") }
      FormRow("Nothing asked for here:") { TextFieldControl() }
    },
  )

  @Test
  fun rowsThatGiveUpTheDistanceTheyWouldOtherwiseKeep() = assertParity(
    dsl = {
      group("Group") {
        row { cell(newCheckBox("In the group")) }
      }
      row { cell(newCheckBox("Right under it")) }.topGap(TopGap.NONE)
    },
    form = {
      FormGroup("Group") {
        FormRow { CheckBoxControl("In the group") }
      }
      FormRow(topGap = FormGap.NONE) { CheckBoxControl("Right under it") }
    },
  )

  /**
   * The page margins go on the component that owns the grid, and a form given them is laid out exactly as
   * `panel {}` given the same ones - including the few pixels a row starting with a check box steps out to
   * the left, which is what the margins leave it room for.
   */
  @Test
  fun aFormGivenThePageMarginsStandsWhereTheDslDoes() = assertParity(
    margins = JBUI.Borders.empty(5, 16, 10, 16),
    dsl = {
      row { cell(newCheckBox("Enable")) }
      group("Clients", indent = false) {
        row { comment("Set up the clients that were detected") }
        indent {
          row { cell(newLabel("A client")) }
          row { cell(newTextField()) }
        }
      }
    },
    form = {
      FormRow { CheckBoxControl("Enable") }
      FormGroup("Clients", indent = false) {
        FormComment("Set up the clients that were detected")
        FormIndent {
          FormRow { LabelControl("A client") }
          FormRow { TextFieldControl() }
        }
      }
    },
  )

  @Test
  fun scrollPaneInAResizableRow() = assertParity(
    dsl = {
      row("Log:") { cell(newScrollPane()).align(AlignX.FILL) }.resizableRow()
      row("After:") { cell(newTextField()) }
    },
    form = {
      FormRow("Log:", resizable = true) { ScrollPaneControl(SwingModifier.align(FormAlignX.FILL)) }
      FormRow("After:") { TextFieldControl() }
    },
  )

  // --- The comparison ---------------------------------------------------------------------------

  /**
   * [margins] go on both panels, which is where the Settings dialog puts a page's: on the component that
   * owns the grid, so the grid can step out into them.
   */
  private fun assertParity(
    dsl: Panel.() -> Unit,
    form: @Composable FormScope.() -> Unit,
    margins: Border? = null,
  ) = runComposeSwingTest {
    setContent {
      FormPanel(modifier = SwingModifier.testTag(FORM_TAG), content = form)
    }

    val formPanel = onNodeWithTag(FORM_TAG).fetch<JComponent>()
    // The stand-in peer a lightweight component gets, as the harness gives its own root one, so the reference
    // is validated the way the form is.
    val dslPanel = panel(dsl).apply { addNotify() }

    formPanel.border = margins
    dslPanel.border = margins

    layOut(dslPanel)
    layOut(formPanel)

    assertEquals(dslPanel.preferredSize, formPanel.preferredSize, "preferred size")
    assertEquals(dslPanel.minimumSize, formPanel.minimumSize, "minimum size")
    assertBoundsMatch(dslPanel, formPanel)

    val reference = dslPanel.captureToImage()
    assertWasDrawn(reference)
    assertImagesPixelPerfect(reference, formPanel.captureToImage())
    dslPanel.removeNotify()
    assertAccessibilityMatches(dslPanel, formPanel)
  }

  /**
   * Asserts something was actually painted, so that comparing the two images means something: two blank
   * images are pixel-perfect against each other.
   */
  private fun assertWasDrawn(image: BufferedImage) {
    val first = image.getRGB(0, 0)
    val drawn = (0 until image.width).any { x -> (0 until image.height).any { y -> image.getRGB(x, y) != first } }
    assertTrue(drawn, "nothing was painted, so this comparison would pass whatever the form looked like")
  }

  /**
   * Gives [panel] the width a settings page would give it and more height than it asks for, so a resizable
   * row has space to take, then validates it as Swing validates a page.
   */
  private fun layOut(panel: JComponent) {
    panel.size = Dimension(WIDTH, panel.preferredSize.height + SPARE_HEIGHT)
    panel.validate()
  }

  /**
   * Compares the bounds of every component of the two panels, pairing them by kind and by the order they
   * were declared in.
   */
  private fun assertBoundsMatch(dslPanel: JComponent, formPanel: JComponent) {
    forEachPair(dslPanel, formPanel) { expected, actual, name ->
      assertEquals(expected.bounds, actual.bounds, "bounds of $name")
    }
  }

  /**
   * Compares what every component of the two panels answers assistive technology with: a labeled control is
   * named by its label, and a commented one is described by its comment.
   */
  private fun assertAccessibilityMatches(dslPanel: JComponent, formPanel: JComponent) {
    forEachPair(dslPanel, formPanel) { expected, actual, name ->
      assertEquals(expected.accessibleContext?.accessibleName, actual.accessibleContext?.accessibleName, "accessible name of $name")
      assertEquals(
        expected.accessibleContext?.accessibleDescription,
        actual.accessibleContext?.accessibleDescription,
        "accessible description of $name",
      )
    }
  }

  /** Pairs the components of the two panels by kind and by the order they were declared in. */
  private fun forEachPair(dslPanel: JComponent, formPanel: JComponent, check: (Component, Component, String) -> Unit) {
    val expected = dslPanel.components.groupBy(::kindOf)
    val actual = formPanel.components.groupBy(::kindOf)

    assertEquals(expected.keys, actual.keys, "the two forms hold different kinds of component")
    for ((kind, expectedOfKind) in expected) {
      val actualOfKind = actual.getValue(kind)
      assertEquals(expectedOfKind.size, actualOfKind.size, "number of ${kind.simpleName}s")
      for ((index, component) in expectedOfKind.withIndex()) {
        check(component, actualOfKind[index], "${kind.simpleName} #$index (${describe(component)})")
      }
    }
  }

  /**
   * What a component counts as for pairing. `panel {}` builds its titled separator as an anonymous
   * subclass, so the class a component was declared with is the first one that has a name.
   */
  private fun kindOf(component: Component): Class<*> {
    if (component is JLabel && component.icon != null) return Icon::class.java
    var kind: Class<*> = component.javaClass
    while (kind.isAnonymousClass) kind = kind.superclass
    return kind
  }

  /** A component carrying no text of its own - an icon - is named by its type. */
  private fun describe(component: Component): String =
    when (component) {
      is JLabel -> component.text
      is JCheckBox -> component.text
      is JTextComponent -> component.text
      else -> null
    } ?: component.javaClass.simpleName

  // --- The components both sides are built out of -----------------------------------------------

  private fun newTextField(): JTextField = JTextField(20)

  private fun newCheckBox(text: String): JCheckBox = JCheckBox(text)

  private fun newLabel(text: String): JLabel = JLabel(text)

  private fun newScrollPane(): JScrollPane = JScrollPane(JTextArea(4, 20))

  @Composable
  private fun TextFieldControl(modifier: SwingModifier = SwingModifier) =
    TextField(state = rememberDocumentState(""), modifier = modifier, columns = 20)

  @Composable
  private fun CheckBoxControl(text: String, modifier: SwingModifier = SwingModifier) =
    CheckBox(text, false, {}, modifier = modifier)

  @Composable
  private fun LabelControl(text: String, modifier: SwingModifier = SwingModifier) =
    Label(text, modifier = modifier)

  @Composable
  private fun ScrollPaneControl(modifier: SwingModifier = SwingModifier) =
    ScrollPane(modifier = modifier) {
      Viewport { TextArea(state = rememberDocumentState(""), rows = 4, columns = 20) }
    }

  @Composable
  private fun IconControl(modifier: SwingModifier = SwingModifier) =
    Label("", modifier = modifier, style = {
      icon(AllIcons.General.Error)
      accessibleName("Error")
    })
}

private const val FORM_TAG = "form-under-test"

/** Longer than the default wrap width of 70 characters and shorter than 120, so only the explicit width keeps it on one line. */
private const val LONG_COMMENT = "A comment with the page's explicit wrap width, which is wider than the default one is"

/** The width a settings page gives its content; wide enough for a filled cell to have room to fill. */
private const val WIDTH = 500

/** Height beyond what a form asks for, so a resizable row has something to take. */
private const val SPARE_HEIGHT = 60
