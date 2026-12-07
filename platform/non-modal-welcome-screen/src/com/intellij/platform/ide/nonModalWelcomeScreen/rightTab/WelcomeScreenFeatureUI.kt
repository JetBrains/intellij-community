package com.intellij.platform.ide.nonModalWelcomeScreen.rightTab

import com.intellij.openapi.Disposable
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import javax.swing.Icon
import javax.swing.JComponent

/**
 * UI-part of `WelcomeScreenFeatureProvider`. Adds a button to the non-modal
 * Welcome Screen for each feature.
 *
 * Only one implementation of this interface should be registered per `featureKey`,
 * while multiple backends may be registered for the same feature.
 *
 * A feature states two presentations of itself. The button goes into the feature grid. The section goes under that
 * grid. Both answer to one [featureKey].
 */
@ApiStatus.Internal
abstract class WelcomeScreenFeatureUI {
  companion object {
    private val EP_NAME: ExtensionPointName<WelcomeScreenFeatureUI> =
      ExtensionPointName.create("com.intellij.platform.ide.welcomeScreenFeatureUi")

    fun getForFeatureKey(featureKey: String): WelcomeScreenFeatureUI? {
      return EP_NAME.lazySequence().firstOrNull { it.featureKey == featureKey }
    }

    internal fun features(): List<WelcomeScreenFeatureUI> = EP_NAME.extensionList
  }

  abstract val featureKey: String

  abstract val icon: Icon

  /**
   * The button label.
   *
   * A plugin overrides this to keep the label in its own message bundle. It stays `null` when the product's
   * [WelcomeRightTabContentProvider] supplies the label.
   */
  open val text: @Nls String? get() = null

  /** Sections read in this order under the feature grid. */
  open val contentOrder: Int get() = 0

  /**
   * States a feature that answers to no feature handler, so the tab asks it for its section unconditionally.
   *
   * A feature normally shows up only while a `WelcomeScreenFeatureFrontend` or a `WelcomeScreenFeatureBackend`
   * supplies its [featureKey]. A section that is decoration rather than an entry point - a banner, say - has no such
   * handler, and states this instead. Compare `WelcomeRightTabContentProvider.FeatureButtonModelWithBackend
   * .isAlwaysAvailable`, which says the same for a button.
   */
  open val isAlwaysAvailable: Boolean get() = false

  /**
   * Tells if this feature offers itself in [project] now.
   *
   * The tab asks this each time it fills its content. A feature that answers `false` gets no button and no section, as
   * if no handler registered its [featureKey]. This applies to an [isAlwaysAvailable] feature too. The tab does not
   * follow a later change of the answer.
   */
  open suspend fun isAvailable(project: Project): Boolean = true

  /**
   * The section this feature contributes under the feature grid, or `null` for a feature that states a button only.
   *
   * Called off the EDT. The tab waits for this call before it fills its body, and it fills its body in one EDT step.
   * An implementation prepares its section here, off the EDT. It gives its Swing construction to [Content.builtOnUiThread],
   * so the section is built in that step of the tab, and appears with the feature buttons at the size it states.
   */
  open suspend fun createContent(project: Project): Content? = null

  /**
   * One section of the welcome right tab, and what the tab needs to place, focus and release it.
   *
   * @param preferredFocusedComponent the supplier of the focus target. The tab asks it on the EDT each time it needs
   * the target, because a section can fill itself after the tab places it. So the supplier returns `null` while the
   * section has no target yet, and the live target after that. Stays `null` for a section that takes no focus.
   */
  class Content private constructor(
    private val createComponent: () -> JComponent,
    val preferredFocusedComponent: (() -> JComponent?)?,
    val disposable: Disposable?,
  ) {
    /** A section whose component exists already. */
    constructor(
      component: JComponent,
      preferredFocusedComponent: (() -> JComponent?)? = null,
      disposable: Disposable? = null,
    ) : this({ component }, preferredFocusedComponent, disposable)

    /** The component of the section. The first read builds it, in the EDT step that fills the body of the tab. */
    @get:RequiresEdt
    val component: JComponent by lazy(LazyThreadSafetyMode.NONE) { createComponent() }

    companion object {
      /**
       * A section that the tab builds with [createComponent] in the step that fills its body.
       *
       * That step runs on [com.intellij.openapi.application.UI], which forbids the write-intent lock and the read lock.
       * The section is not on screen yet, so [createComponent] only constructs Swing components. It creates no editor,
       * and it adds nothing to a component on screen. The mount of the tab creates the editors later, on the EDT. The
       * tab disposes [disposable] also when it never builds the section.
       */
      fun builtOnUiThread(
        createComponent: () -> JComponent,
        preferredFocusedComponent: (() -> JComponent?)? = null,
        disposable: Disposable? = null,
      ): Content = Content(createComponent, preferredFocusedComponent, disposable)
    }
  }
}
