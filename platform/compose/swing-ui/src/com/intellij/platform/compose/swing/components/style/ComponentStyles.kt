// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components.style

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.compose.swing.components.style.Buttons
import org.jetbrains.compose.swing.components.style.ButtonStyleScope
import org.jetbrains.compose.swing.components.style.ComboBoxStyleScope
import org.jetbrains.compose.swing.components.style.ComboBoxes
import org.jetbrains.compose.swing.components.style.EditorPanes
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.jetbrains.compose.swing.components.style.Labels
import org.jetbrains.compose.swing.components.style.Panels
import org.jetbrains.compose.swing.components.style.Separators
import org.jetbrains.compose.swing.components.style.TextStyleScope
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.style.ComponentStyleScope
import org.jetbrains.compose.swing.style.ContainerStyleScope
import org.jetbrains.compose.swing.style.NestedStyleKey
import org.jetbrains.compose.swing.style.NestedStyleProviderScope
import org.jetbrains.compose.swing.style.SwingComponentStyleScope
import org.jetbrains.compose.swing.style.SwingStyleKind
import org.jetbrains.compose.swing.style.nestingStyleKind
import org.jetbrains.compose.swing.style.stylePropertyOf
import java.awt.Color
import javax.swing.JComponent
import com.intellij.openapi.actionSystem.ActionToolbar as IdeaActionToolbar
import com.intellij.ui.SearchTextField as IdeaSearchTextField

/** Styles for every `OptionButton` below the provider. An option button also applies `Buttons`, before this key. */
@ApiStatus.Experimental
public val OptionButtons: NestedStyleKey<ButtonStyleScope> = NestedStyleKey("OptionButtons")

/** Styles for every `ThreeStateCheckBox` below the provider. */
@ApiStatus.Experimental
public val ThreeStateCheckBoxes: NestedStyleKey<ButtonStyleScope> = NestedStyleKey("ThreeStateCheckBoxes")

/** Styles for every `Comment` below the provider, `FormComment` and the comments of a `FormRow` included. */
@ApiStatus.Experimental
public val Comments: NestedStyleKey<TextStyleScope> = NestedStyleKey("Comments")

/** Styles for every `TitledSeparator` below the provider. A titled separator also applies `Separators`, before this key. */
@ApiStatus.Experimental
public val TitledSeparators: NestedStyleKey<SwingComponentStyleScope> = NestedStyleKey("TitledSeparators")

/** Styles for every `SearchTextField` below the provider. */
@ApiStatus.Experimental
public val SearchTextFields: NestedStyleKey<SwingComponentStyleScope> = NestedStyleKey("SearchTextFields")

/** Styles for every `SegmentedButton` below the provider, as a row of buttons or as the combo box it falls back to. */
@ApiStatus.Experimental
public val SegmentedButtons: NestedStyleKey<SwingComponentStyleScope> = NestedStyleKey("SegmentedButtons")

/** Styles for every `FormPanel` below the provider. A form panel also applies `Panels`, before this key. */
@ApiStatus.Experimental
public val FormPanels: NestedStyleKey<ContainerStyleScope> = NestedStyleKey("FormPanels")

/** Styles for every `ActionToolbar` below the provider. */
@ApiStatus.Experimental
public val ActionToolbars: NestedStyleKey<ActionToolbarStyleScope> = NestedStyleKey("ActionToolbars")

/** Styles for every `IconButton` below the provider. */
@ApiStatus.Experimental
public val IconButtons: NestedStyleKey<SwingComponentStyleScope> = NestedStyleKey("IconButtons")

/**
 * The style scope of a `SearchTextField`.
 *
 * The field is a panel that holds a text editor. The generic properties, such as `opaque` and `background`, style the panel.
 * The properties of this scope style the text editor inside it.
 */
@ApiStatus.Experimental
public interface SearchTextFieldStyleScope : SwingComponentStyleScope

/**
 * Sets whether the text editor inside the search field paints its background.
 *
 * @param opaque when `false`, the panel of the field shows through the text editor
 */
@ApiStatus.Experimental
public fun SearchTextFieldStyleScope.textEditorOpaque(opaque: Boolean): Unit = TextEditorOpaqueProperty.provide(opaque)

/**
 * Sets the background of the text editor inside the search field.
 *
 * The text editor paints the background only when it is opaque. See [textEditorOpaque].
 *
 * @param color the background color, or `null` for the background of the look and feel
 */
@ApiStatus.Experimental
public fun SearchTextFieldStyleScope.textEditorBackground(color: Color?): Unit = TextEditorBackgroundProperty.provide(color)

/**
 * The style scope of an `ActionToolbar`.
 *
 * The generic properties, such as `border` and `opaque`, style the toolbar component.
 */
@ApiStatus.Experimental
public interface ActionToolbarStyleScope : SwingComponentStyleScope

/**
 * Sets whether the toolbar keeps room for the icon of its automatic popup when all actions fit.
 *
 * @param reserve when `false`, the toolbar takes only the room of its buttons
 * @see com.intellij.openapi.actionSystem.ActionToolbar.setReservePlaceAutoPopupIcon
 */
@ApiStatus.Experimental
public fun ActionToolbarStyleScope.reservePlaceAutoPopupIcon(reserve: Boolean): Unit = ReservePlaceAutoPopupIconProperty.provide(reserve)

private val ReservePlaceAutoPopupIconProperty = stylePropertyOf(
  ComponentPropertyDescriptor<JComponent, Boolean>(
    name = "reservePlaceAutoPopupIcon",
    read = { (it as IdeaActionToolbar).isReservePlaceAutoPopupIcon },
    write = { toolbar, value -> (toolbar as IdeaActionToolbar).setReservePlaceAutoPopupIcon(value) },
  )
)

private val TextEditorOpaqueProperty = stylePropertyOf(
  ComponentPropertyDescriptor<IdeaSearchTextField, Boolean>(
    name = "textEditor.opaque",
    read = { it.textEditor.isOpaque },
    write = { field, value -> field.textEditor.isOpaque = value },
  )
)

private val TextEditorBackgroundProperty = stylePropertyOf(
  ComponentPropertyDescriptor<IdeaSearchTextField, Color?>(
    name = "textEditor.background",
    read = { it.textEditor.background },
    write = { field, value -> field.textEditor.background = value },
  )
)

internal val OptionButtonKind: SwingStyleKind<ButtonStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : ButtonStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(Buttons)
    applyNestedStyle(OptionButtons)
  }

internal val ThreeStateCheckBoxKind: SwingStyleKind<ButtonStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : ButtonStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(ThreeStateCheckBoxes)
  }

internal val ComboBoxKind: SwingStyleKind<ComboBoxStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : ComboBoxStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(ComboBoxes)
  }

internal val CommentKind: SwingStyleKind<TextStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : TextStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(Comments)
  }

internal val TitledSeparatorKind: SwingStyleKind<SwingComponentStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : SwingComponentStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(Separators)
    applyNestedStyle(TitledSeparators)
  }

internal val SearchTextFieldKind: SwingStyleKind<SearchTextFieldStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : SearchTextFieldStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(SearchTextFields)
  }

internal val SegmentedButtonKind: SwingStyleKind<SwingComponentStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : SwingComponentStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(SegmentedButtons)
  }

/** The label that opens a form row. */
internal val FormLabelKind: SwingStyleKind<LabelStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : LabelStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(Labels)
  }

/** The separator of `FormSeparator`. */
internal val SeparatorKind: SwingStyleKind<SwingComponentStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : SwingComponentStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(Separators)
  }

internal val FormPanelKind: SwingStyleKind<ContainerStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : ContainerStyleScope, NestedStyleProviderScope by base {} }) {
    applyNestedStyle(Panels)
    applyNestedStyle(FormPanels)
  }

internal val ActionToolbarKind: SwingStyleKind<ActionToolbarStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : ActionToolbarStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(ActionToolbars)
  }

internal val IconButtonKind: SwingStyleKind<SwingComponentStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : SwingComponentStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(IconButtons)
  }

internal val EditorPaneKind: SwingStyleKind<TextStyleScope, Unit> =
  nestingStyleKind({ base, _ -> object : TextStyleScope, ComponentStyleScope by base {} }) {
    applyNestedStyle(EditorPanes)
  }
