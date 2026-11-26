// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.ide.util.gotoByName

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.RegistryTextOptionDescriptor
import com.intellij.ide.ui.search.OptionDescription
import com.intellij.lang.LangBundle
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.codeStyle.MinusculeMatcher
import com.intellij.psi.codeStyle.NameUtil
import com.intellij.psi.codeStyle.PlatformKeyboardLayoutConverter
import com.intellij.psi.codeStyle.WordPrefixMatcher
import com.intellij.util.DefaultBundleService
import com.intellij.util.gotoByName.FindActionSearchableOptionsFilter
import com.intellij.util.text.Matcher
import com.intellij.util.text.matching.MatchingMode
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.NotNull
import javax.swing.Icon
import kotlin.math.max

private const val BONUS_FOR_SPACE_IN_PATTERN = 100
private const val SETTINGS_PENALTY = 100
private const val SHORTCUT_BONUS = 100

@ApiStatus.Internal
fun getGroupName(@NotNull description: OptionDescription): @Nls @NotNull String {
  if (description is RegistryTextOptionDescriptor) return LangBundle.message("group.registry")
  val groupName: String? = description.groupName
  val settings: String = LangBundle.message("group.settings")
  return if (groupName == null || groupName == description.hit) settings else "$settings > $groupName"
}

/**
 * Returns the filter of the [com.intellij.ide.ui.search.SearchableOptionsRegistrar] options that the action search shows.
 *
 * The filter drops the actions of the keymap page and the options that a [FindActionSearchableOptionsFilter] hides.
 * It also drops the inspections while the `go.to.action.filter.out.inspections` registry key is on.
 */
@ApiStatus.Internal
fun createFindActionOptionsFilter(): (OptionDescription) -> Boolean {
  val filterOutInspections = Registry.`is`("go.to.action.filter.out.inspections", true)
  val filters = FindActionSearchableOptionsFilter.EP_NAME.extensionList
  return { description ->
    @Suppress("HardCodedStringLiteral")
    val isHiddenByPage = description.path == "ActionManager" || filterOutInspections && description.groupName == "Inspections"
    !isHiddenByPage && filters.all { it.isAvailable(description) }
  }
}

/**
 * Returns the icon for a [SettingsPageOptionDescription], and `null` for all other options.
 */
@ApiStatus.Internal
fun getOptionDescriptionIcon(description: OptionDescription): Icon? =
  if (description is SettingsPageOptionDescription) AllIcons.Actions.Properties else null

/**
 * An option that opens a settings page or a settings group by its display name.
 */
internal class SettingsPageOptionDescription(configurableId: @NonNls String, displayName: @NlsContexts.ConfigurableName String)
  : OptionDescription(_option = null, configurableId = configurableId, hit = displayName, path = null, groupName = displayName)

fun getActionText(value: Any?): @Nls String? {
  if (value is OptionDescription) return value.hit
  if (value is AnAction) return getAnActionText(value)
  if (value is GotoActionModel.ActionWrapper) return getAnActionText(value.action)
  return null
}

fun getAnActionText(value: AnAction): @Nls String? {
  val presentation = value.templatePresentation.clone()
  value.applyTextOverride(ActionPlaces.ACTION_SEARCH, presentation)
  return presentation.text
}

fun buildMatcher(pattern: String): Matcher {
  return if (pattern.contains(" ")) WordPrefixMatcher(pattern, PlatformKeyboardLayoutConverter)
  else NameUtil.buildMatcher("*$pattern", MatchingMode.IGNORE_CASE)
}

/**
 * Builds the matcher that gives the weight of a result of the actions search, see [calcElementWeight].
 */
@ApiStatus.Internal
fun buildWeightMatcher(pattern: String): MinusculeMatcher {
  return NameUtil.buildMatcher("*$pattern")
    .withMatchingMode(MatchingMode.IGNORE_CASE)
    .preferringStartMatches()
    .build()
}

fun calcElementWeight(element: Any, pattern: String, matcher: MinusculeMatcher): Int? {
  val actionText = getActionText(element)?.trim { !it.isLetterOrDigit() }
  var degree = calculateDegree(matcher, actionText)
  if (degree == null) return null

  if (degree == 0) {
    degree = calculateDegree(matcher, DefaultBundleService.getInstance().compute {
      getAnActionOriginalText(getAction(element))
    })
    if (degree == null) return null
  }

  if (pattern.trim { it <= ' ' }.contains(" ")) degree += BONUS_FOR_SPACE_IN_PATTERN
  if (element is OptionDescription && degree > 0) degree -= SETTINGS_PENALTY

  if (Registry.`is`("search.everywhere.prioritise.actions.with.shortcuts", false) &&
      degree > 0 &&
      actionText?.startsWith(pattern, true) == true &&
      getAction(element)?.shortcutSet?.shortcuts?.isNotEmpty() == true) {
    degree += SHORTCUT_BONUS
  }

  return max(degree, 0)
}

fun calculateDegree(matcher: MinusculeMatcher, text: String?): Int? {
  if (text == null) return null
  return matcher.matchingDegree(text)
}

private fun getAnActionOriginalText(value: AnAction?): String? {
  if (value == null) return null
  val presentation = value.templatePresentation.clone()
  value.applyTextOverride(ActionPlaces.ACTION_SEARCH, presentation)
  val mnemonic = presentation.textWithPossibleMnemonic.get()
  if (mnemonic == null) return null

  return mnemonic.text
}

private fun getAction(value: Any): AnAction? = when (value) {
  is AnAction -> value
  is GotoActionModel.ActionWrapper -> value.action
  else -> null
}