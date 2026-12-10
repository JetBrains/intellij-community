// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.rightTab

import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.ide.nonModalWelcomeScreen.DefaultFileDragAndDropHandler
import com.intellij.platform.ide.nonModalWelcomeScreen.FileDragAndDropHandler
import com.intellij.platform.project.projectId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.util.function.Supplier
import javax.swing.Icon

@ApiStatus.Internal
interface WelcomeRightTabContentProvider {
  val coroutineScope: CoroutineScope

  val fileTypeIcon: Icon
  val title: Supplier<@Nls String>
  val secondaryTitle: Supplier<@Nls String>

  val productIcon: Icon? get() = null

  val buttonsPerRow: Int
    get() = 3

  /**
   * Tells if the Theme control opens the theme chooser instead of a plain list.
   * The chooser previews the highlighted theme, and it has a Light/Dark switch. The default is `false`.
   */
  val isThemeChooserPopupEnabled: Boolean
    get() = false

  /** The code that the theme chooser shows beside the list, or `null` for no code. */
  fun getThemePreviewSample(): ThemePreviewSample? = null

  /**
   * The code of the theme chooser sample.
   *
   * @param fileName selects the highlighting only. No file exists.
   * @param highlightTags maps a `<tag>` in [text] to the external name of a color scheme key.
   * A lexer cannot know the roles of identifiers, so the tags state them. The editor does not get the tags.
   */
  class ThemePreviewSample(
    val fileName: String,
    val text: @NlsSafe String,
    val highlightTags: Map<String, String> = emptyMap(),
  )

  fun getFeatureButtonModels(project: Project): List<FeatureButtonModel>

  /**
   * The keys of the features whose section takes the place of the feature grid.
   *
   * While one of these features states a section, the tab shows no feature buttons. The buttons come back when the
   * feature states no section, for example while it is not available.
   */
  val featureKeysReplacingFeatureGrid: Set<String>
    get() = emptySet()

  /**
   * Tells if the footer shows its default controls: the Plugins button, the Theme control and the Keymap control.
   * The buttons of [getAdditionalInfoButtonModels] and the notice about error reports show in both cases. The default is `true`.
   */
  val hasDefaultFooterControls: Boolean
    get() = true

  fun getAdditionalInfoButtonModels(project: Project): List<InfoButtonModel> = emptyList()

  /**
   * Button model for additional buttons displayed at the bottom of the welcome screen.
   * These will be displayed after the default controls of the footer, see [hasDefaultFooterControls].
   */
  class InfoButtonModel(
    val text: String,
    val icon: Icon,
    val onClick: (Project, CoroutineScope) -> Unit,
  )

  /**
   * Components displayed below the feature grid (above the banner) on the welcome right tab.
   * The outer list is a list of rows stacked vertically; the inner list is the row's components
   * laid out left-to-right, so a component's position in the row defines its column.
   */
  fun getAdditionalComponents(project: Project): List<List<WelcomeContent>> = emptyList()

  fun getFileDragAndDropHandler(): FileDragAndDropHandler = DefaultFileDragAndDropHandler

  /**
   * Tells whether the tab is the empty state of the editors of [project], a project that is not the welcome project. The
   * welcome project always shows the tab. A product that changes the answer while the project is open rebuilds the
   * empty state, see `EditorsSplitters.rebuildEmptyStateComponent`.
   */
  @ApiStatus.Internal
  fun isShownIn(project: Project): Boolean = false

  /**
   * A single component placed in the additional-components area returned by [getAdditionalComponents].
   */
  sealed interface WelcomeContent {
    /** Non-interactive text label with an optional trailing [icon] (e.g. a Beta badge). */
    class Text(
      val text: @Nls String,
      val icon: Icon? = null,
    ) : WelcomeContent

    /** Clickable external link rendered with the standard trailing external-arrow icon. */
    class Link(
      val text: @Nls String,
      val onClick: (Project) -> Unit,
    ) : WelcomeContent
  }

  /**
   * Base feature button model. Use for a button that handles its click itself.
   * For a feature with a key, use [FeatureButtonModelWithBackend] and
   * register a [WelcomeScreenFeatureFrontend] or a `WelcomeScreenFeatureBackend` implementation.
   */
  open class FeatureButtonModel(
    @NlsSafe val text: String,
    val icon: Icon,
    val onClick: (Project, CoroutineScope) -> Unit,
    val background: java.awt.Color? = null,
  )

  /**
   * Feature button backed by a [WelcomeScreenFeatureFrontend] or a `WelcomeScreenFeatureBackend` implementation.
   * The tab shows the button only when one of them registers the [featureKey], unless [isAlwaysAvailable] is set.
   */
  class FeatureButtonModelWithBackend(
    val featureKey: String,
    val isAlwaysAvailable: Boolean = false,
    text: String,
    icon: Icon,
    val beforeOnClick: suspend (Project) -> Unit = {},
    background: java.awt.Color? = null,
  ) : FeatureButtonModel(text, icon, { project, coroutineScope ->
    coroutineScope.launch {
      beforeOnClick(project)
      WelcomeScreenFeatureApi.getInstance().onClick(project.projectId(), featureKey)
    }
  }, background)

  companion object {
    private val EP_NAME: ExtensionPointName<WelcomeRightTabContentProvider> = ExtensionPointName("com.intellij.platform.ide.welcomeScreenContentProvider")

    fun getSingleExtension(): WelcomeRightTabContentProvider? {
      val providers = EP_NAME.extensionList
      if (providers.isEmpty()) return null
      if (providers.size > 1) {
        thisLogger().warn("Multiple WelcomeRightTabContentProvider extensions")
        return null
      }
      return providers.first()
    }

    fun getPluginProvidedFeature(featureKey: String): WelcomeScreenFeatureUI? {
      val feature = WelcomeScreenFeatureUI.getForFeatureKey(featureKey)
      if (feature == null) {
        thisLogger().warn("Feature for the feature key $featureKey not found")
      }
      return feature
    }
  }
}
