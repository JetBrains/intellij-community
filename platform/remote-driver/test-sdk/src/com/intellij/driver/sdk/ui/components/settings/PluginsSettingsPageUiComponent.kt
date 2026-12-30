package com.intellij.driver.sdk.ui.components.settings

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.sdk.CountIcon
import com.intellij.driver.sdk.PluginDescriptor
import com.intellij.driver.sdk.PluginId
import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.step
import com.intellij.driver.sdk.ui.Finder
import com.intellij.driver.sdk.ui.UiText.Companion.asString
import com.intellij.driver.sdk.ui.accessibleName
import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.components.UIComponentsList
import com.intellij.driver.sdk.ui.components.UIComponentsList.Companion.waitAny
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.UiComponent.Companion.waitFound
import com.intellij.driver.sdk.ui.components.common.IdeaFrameUI
import com.intellij.driver.sdk.ui.components.common.JBTabbedPaneUiComponent
import com.intellij.driver.sdk.ui.components.common.WelcomeScreenUI
import com.intellij.driver.sdk.ui.components.common.tabbedPane
import com.intellij.driver.sdk.ui.components.elements.DialogUiComponent
import com.intellij.driver.sdk.ui.components.elements.JButtonUiComponent
import com.intellij.driver.sdk.ui.components.elements.JCheckBoxUi
import com.intellij.driver.sdk.ui.components.elements.JLabelUiComponent
import com.intellij.driver.sdk.ui.components.elements.JListUiComponent
import com.intellij.driver.sdk.ui.components.elements.JTextComponentUI
import com.intellij.driver.sdk.ui.components.elements.JTextFieldUI
import com.intellij.driver.sdk.ui.components.elements.PopupUiComponent
import com.intellij.driver.sdk.ui.components.elements.accessibleList
import com.intellij.driver.sdk.ui.components.elements.button
import com.intellij.driver.sdk.ui.components.elements.checkBox
import com.intellij.driver.sdk.ui.components.elements.dialog
import com.intellij.driver.sdk.ui.components.elements.fileChooser
import com.intellij.driver.sdk.ui.components.elements.list
import com.intellij.driver.sdk.ui.components.elements.popup
import com.intellij.driver.sdk.ui.components.elements.scrollBars
import com.intellij.driver.sdk.ui.components.elements.table
import com.intellij.driver.sdk.ui.components.elements.textComponent
import com.intellij.driver.sdk.ui.components.elements.textField
import com.intellij.driver.sdk.ui.components.elements.waitSelected
import com.intellij.driver.sdk.ui.hasFocus
import com.intellij.driver.sdk.ui.should
import com.intellij.driver.sdk.ui.ui
import com.intellij.driver.sdk.ui.xQuery
import com.intellij.driver.sdk.waitFor
import com.intellij.openapi.util.SystemInfo
import java.awt.Point
import java.awt.event.KeyEvent
import java.nio.file.Path
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollBar
import javax.swing.JScrollPane
import javax.swing.JToggleButton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

fun IdeaFrameUI.pluginsSettingsPage(action: PluginsSettingsPageUiComponent.() -> Unit = {}): PluginsSettingsPageUiComponent =
  driver.ui.onPluginsPage(action = action)

// opens the Plugins page with the settings tree
fun SettingsDialogUiComponent.pluginsSettingsPage(action: PluginsSettingsPageUiComponent.() -> Unit = {}): PluginsSettingsPageUiComponent =
  driver.ui.onPluginsPage().apply(action)

fun WelcomeScreenUI.pluginsPage(action: PluginsSettingsPageUiComponent.() -> Unit = {}): PluginsSettingsPageUiComponent =
  driver.ui.onPluginsPage().apply(action)

fun Driver.openPluginsSettings() {
  step("Open the Plugin Manager by invoking the action") {
    invokeAction("ShowPlugins", now = false)
  }
}

fun Driver.openPluginsDialogAction() {
  step("Open the Plugins dialog") {
    invokeAction("ShowPlugins", now = false)
  }
}

// opens the non-modal Plugins dialog from any context (IdeaFrame or WelcomeScreen).
// use this when you don't need the settings tree visible on the left.
fun Driver.openPluginsDialog(action: PluginsSettingsPageUiComponent.() -> Unit = {}): PluginsSettingsPageUiComponent {
  openPluginsDialogAction()
  return ui.onPluginsPage {
    waitFound(10.seconds)
    action()
  }
}

// Convenience extension so tests inside ideFrame { } can call openPluginsDialog { } directly. will be removed after test stabilisation
fun IdeaFrameUI.openPluginsDialog(action: PluginsSettingsPageUiComponent.() -> Unit = {}): PluginsSettingsPageUiComponent =
  driver.openPluginsDialog(action)

// Convenience extension so tests inside welcomeScreen { } can call openPluginsDialog { } directly. will be removed after test stabilisation
fun WelcomeScreenUI.openPluginsDialog(action: PluginsSettingsPageUiComponent.() -> Unit = {}): PluginsSettingsPageUiComponent =
  driver.openPluginsDialog(action)

// opens the Plugins page from the Welcome Screen.will be removed after test stabilisation
// Uses [driver.ui] to search globally because the Plugins dialog is a separate window, not a child of the Welcome Screen.
fun WelcomeScreenUI.pluginsPageWS(action: PluginsSettingsPageUiComponent.() -> Unit = {}): PluginsSettingsPageUiComponent =
  driver.ui.onPluginsPage().apply(action)

fun Finder.onPluginsPage(action: PluginsSettingsPageUiComponent.() -> Unit = {}): PluginsSettingsPageUiComponent {
  val dialogPage = xQuery {
    componentWithChild(
      and(
        or(byType(JDialog::class.java), byType(JFrame::class.java), byType(JPanel::class.java)),
        or(byAccessibleName("Plugins"), byAccessibleName("Settings")),
      ),
      byAccessibleName("Search plugins"),
    )
  }
  val welcomeScreenPage = "//div[@class='FlatWelcomeFrame']//div[@accessiblename='Search plugins']" +
                          "/ancestor::div[.//div[@accessiblename='Plugins' and @class='OnePixelSplitter']][1]"
  return x("$dialogPage | $welcomeScreenPage", PluginsSettingsPageUiComponent::class.java).apply(action)
}

//TODO remove ^^ onPluginsPage bc welcomeScreenPage isn't relevant. Uncomment this part of code instead
//fun Finder.onPluginsPage(action: PluginsSettingsPageUiComponent.() -> Unit = {}): PluginsSettingsPageUiComponent =
//  x(PluginsSettingsPageUiComponent::class.java) {
//    componentWithChild(
//      and(
//        or(byType(JDialog::class.java), byType(JFrame::class.java), byType(JPanel::class.java)),
//        or(byAccessibleName("Plugins"), byAccessibleName("Settings")),
//      ),
//      byAccessibleName("Search plugins"),
//    )
//  }.apply(action)


abstract class LoadablePluginsUiComponent(data: ComponentData) : SettingsDialogUiComponent(data) {
  val progressIcons: UIComponentsList<UiComponent> = xx { byType("com.intellij.util.ui.AsyncProcessIcon") }
  private val sectionLoadingLabels: UIComponentsList<UiComponent> = xx {
    and(byType(JLabel::class.java), contains(byAccessibleName("Loading ")))
  }


  fun waitLoaded(timeout: Duration = 40.seconds) {
    waitFor("Expected NO progress indicators on Plugins page", timeout) {
      progressIcons.list().isEmpty() && sectionLoadingLabels.list().isEmpty()
    }
  }
}

class PluginsSettingsPageUiComponent(data: ComponentData) : LoadablePluginsUiComponent(data) {

  private val unifiedPageRoot: UiComponent =
    x("Unified plugins page") { and(byType("com.intellij.ui.OnePixelSplitter"), byAccessibleName("Plugins")) }

  val isUnifiedPage: Boolean get() = unifiedPageRoot.present()
  val searchPluginTextField: JTextFieldUI = textField("Plugins search textfield") { byAccessibleName("Search plugins") }
  val unifiedFilterButton: JButtonUiComponent =
    button("Unified Plugins filter button") { byAccessibleName("Filter plugins") }
  private val installedTab: JLabelUiComponent =
    x(JLabelUiComponent::class.java, readableName = "Installed tab") { and(byType(JLabel::class.java), byAccessibleName("Installed")) }
  val marketplaceTab: UiComponent = x("Marketplace tab") { and(byType(JLabel::class.java), byAccessibleName("Marketplace")) }
  val gearButton: UiComponent = x("Gear button") { byAccessibleName("Manage Repositories, Configure Proxy or Install Plugin from Disk") }
  val searchOptionsButton: UiComponent = x("Search filters") { byAccessibleName("Search Options") }
  val updateAllButton: UiComponent = x("Update All link") { byAccessibleName("Update All") }
  val pluginsList: UIComponentsList<ListPluginComponent> get() = xx("//*[@javaclass='com.intellij.ide.plugins.newui.ListPluginComponent']", ListPluginComponent::class.java)
  val checkUpdatesProgress: UiComponent = x("Check for updates progress") { byAccessibleName("Checking for updates…") }

  /**
   * Waits until the loading indicators disappear when the page is found.
   * The [timeout] limits only the search for the page. The wait for the indicators uses its own default timeout.
   */
  override fun waitReady(timeout: Duration) {
    waitLoaded()
  }

  fun waitPluginsUpdatesLoaded(timeout: Duration = 60.seconds) {
    waitFor("Expected NO update checking indicator on Plugins page", timeout) {
      checkUpdatesProgress.notPresent()
    }
  }

  //todo change to open gear method in rd tests
  fun openSettingsPopup() {
    x("//div[@myicon='settings.svg']", readableName = "Settings (gear) icon").click()
  }

  fun installedTabWorkaroundApply() {
    // TODO workaround for bug https://youtrack.jetbrains.com/issue/IJPL-228318 - switch between tabs to refresh UI state
    openInstalledTab()
    openMarketplaceTab()
  }

  fun openInstalledTab(): PluginsSettingsPageUiComponent {
    if (isUnifiedPage) {
      step("Use the unified Plugins page instead of opening the Installed tab") {
        waitLoaded()
      }
      return this
    }
    step("Go to the Installed tab") {
      installedTab.click()
      waitLoaded()
    }
    return this
  }

  fun openMarketplaceTab(): PluginsSettingsPageUiComponent {
    if (isUnifiedPage) {
      step("Use the unified Plugins page instead of opening the Marketplace tab") {
        waitLoaded()
      }
      return this
    }
    step("Go to the Marketplace tab") {
      marketplaceTab.click()
    }
    waitLoaded()
    return this
  }

  fun Finder.openFilteringPopup(): PluginsFilteringPopup {
    step("Open filtering popup") {
      unifiedFilterButton.click()
    }
    return driver.ui.filteringPopup().waitFound()
  }

  fun openGearSettingsPopup(): GearSettingsPopup {
    step("Click on Gear icon and open settings popup") {
      gearButton.click()
    }
    return driver.ui.gearSettingsPopup().waitFound()
  }

  fun getUpdatesCountIndicator(): CountIcon? {
    if (isUnifiedPage) return null
    val icon = installedTab.getIcon() ?: return null
    return driver.cast(icon, CountIcon::class)
  }

  @Suppress("OPT_IN_USAGE")
  fun searchForPluginWithTyping(pluginName: String): PluginsSettingsPageUiComponent {
    step("Search for '$pluginName'") {
      searchPluginTextField.waitFound()
      if (isUnifiedPage) {
        searchPluginTextField.click()
        searchPluginTextField.keyboard {
          hotKeyWithDefaultModifierKey(KeyEvent.VK_A)
          typeText(pluginName)
        }
      }
      else {
        searchPluginTextField.text = pluginName
      }
    }
    waitLoaded()
    return this
  }

  //don't use real typing (real typing is check in PluginsSearchUiTest.kt)
  fun searchForPlugin(searchText: String): PluginsSettingsPageUiComponent {
    step("Search for '$searchText'") {
      searchPluginTextField.click()
      searchPluginTextField.text = searchText
    }
    waitLoaded()
    return this
  }

  @Suppress("OPT_IN_USAGE")
  fun clearPluginsSearchField(): PluginsSettingsPageUiComponent {
    step("Click on 'Clear all' button") {
      if (isUnifiedPage) {
        searchPluginTextField.click()
        searchPluginTextField.keyboard {
          hotKeyWithDefaultModifierKey(KeyEvent.VK_A)
          key(KeyEvent.VK_BACK_SPACE)
        }
      }
      else searchPluginTextField.run {
        val bounds = getBounds()
        click(Point(bounds.width - 20, bounds.height / 2))
      }
    }
    waitLoaded()
    return this
  }

  fun getPluginsSearchPlaceholder(): String {
    return driver.cast(searchPluginTextField.component, JBTextFieldRef::class).getEmptyText().getText()
  }

  fun unifiedSortButton(sortOption: String): JButtonUiComponent =
    button("Unified Plugins sort button") { byAccessibleName("Sort Marketplace results: $sortOption") }

  fun unifiedSortButton(sort: PluginsSort): JButtonUiComponent =
    button("Unified Plugins sort button") { byAccessibleName("Sort Marketplace results: ${sort.title}") }

  fun openSortingPopup(currentSort: PluginsSort): PluginsSortingPopup {
    step("Open sorting popup") {
      unifiedSortButton(currentSort).click()
    }
    return driver.ui.sortingPopup().waitFound()
  }

  fun selectUnifiedFilter(filter: PluginsFilter): PluginsSettingsPageUiComponent {
    check(isUnifiedPage) { "Search filters are unavailable on the legacy Plugins page" }
    step("Select '${filter.title}' in the Plugins filter popup") {
      openFilteringPopup().clickFilter(filter).close()
    }
    waitLoaded()
    return this
  }

  fun selectUnifiedSort(currentSort: PluginsSort, newSort: PluginsSort): PluginsSettingsPageUiComponent {
    check(isUnifiedPage) { "Marketplace sorting is unavailable on the legacy Plugins page" }
    step("Change Marketplace sorting from '${currentSort.title}' to '${newSort.title}'") {
      openSortingPopup(currentSort).changeSort(newSort)
    }
    waitLoaded()
    return this
  }

  fun selectUnifiedFilter(filter: String): PluginsSettingsPageUiComponent {
    check(isUnifiedPage) { "Unified search filters are unavailable on the legacy Plugins page" }
    step("Select '$filter' in the unified Plugins filter popup") {
      unifiedFilterButton.click()
      driver.ui.popup().apply {
        list().clickItem(filter)
        close()
      }
    }
    waitLoaded()
    return this
  }

  fun selectUnifiedSort(currentSort: String, newSort: String): PluginsSettingsPageUiComponent {
    check(isUnifiedPage) { "Unified Marketplace sorting is unavailable on the legacy Plugins page" }
    step("Change unified Marketplace sorting from '$currentSort' to '$newSort'") {
      unifiedSortButton(currentSort).click()
      driver.ui.popup().apply {
        val actions = list()
        val targetIndex = actions.rawItems.indexOfFirst { it == newSort }
        check(targetIndex >= 0) { "Sort action '$newSort' not found; available actions: ${actions.rawItems}" }
        actions.clickItemAtIndex(targetIndex)
        close()
      }
    }
    waitLoaded()
    return this
  }

  fun waitForPluginsSearchQuery(query: String, timeout: Duration = 10.seconds) {
    waitFor("Plugins search query should become '$query'", timeout) {
      searchPluginTextField.text == query
    }
    waitLoaded()
  }

  fun waitForPluginInList(pluginName: String, timeout: Duration = 10.seconds): ListPluginComponent {
    return step("Wait for plugin '$pluginName' to appear in the list") {
      getPluginFromList(pluginName).waitFound(timeout)
    }
  }

  fun waitForPluginInUnifiedSection(
    sectionName: String,
    pluginName: String,
    timeout: Duration = 10.seconds,
  ): ListPluginComponent {
    check(isUnifiedPage) { "Unified sections are unavailable on the legacy Plugins page" }
    return step("Wait for plugin '$pluginName' to appear in the '$sectionName' section") {
      getPluginFromUnifiedSection(sectionName, pluginName).waitFound(timeout)
    }
  }

  fun getPluginsList(): List<ListPluginComponent> =
    pluginsList.list()

  fun getNewPluginsSection(): List<ListPluginComponent> =
    xx(
      "//*[@accessiblename='New and Updated']" +
      "/following-sibling::*[@javaclass='com.intellij.ide.plugins.newui.ListPluginComponent']",
      ListPluginComponent::class.java
    ).list()

  fun getUnifiedSection(sectionName: String): UnifiedPluginsSectionUiComponent =
    x(UnifiedPluginsSectionUiComponent::class.java, readableName = "'$sectionName' plugins section") {
      and(byType(JLabel::class.java), byAccessibleName(sectionName))
    }

  fun getPluginFromUnifiedSection(
    sectionName: String,
    pluginName: String,
    action: ListPluginComponent.() -> Unit = {},
  ): ListPluginComponent =
    x(
      xQuery { and(byType(JPanel::class.java), byAccessibleName(sectionName)) } +
      xQuery { and(byType("com.intellij.ide.plugins.newui.ListPluginComponent"), byAccessibleName(pluginName)) },
      ListPluginComponent::class.java,
      readableName = "Plugin '$pluginName' in the '$sectionName' section",
    ).apply(action)

  fun getInstalledPluginFromUnifiedSection(
    pluginName: String,
    action: ListPluginComponent.() -> Unit = {},
  ): ListPluginComponent = getPluginFromUnifiedSection("Installed", pluginName, action)

  fun getBundledPluginFromUnifiedSection(
    pluginName: String,
    action: ListPluginComponent.() -> Unit = {},
  ): ListPluginComponent = getPluginFromUnifiedSection("Bundled", pluginName, action)

  fun getMarketplacePluginFromUnifiedSection(
    pluginName: String,
    action: ListPluginComponent.() -> Unit = {},
  ): ListPluginComponent = getPluginFromUnifiedSection("Marketplace", pluginName, action)

  fun getSection(sectionName: PluginsSections): UnifiedPluginsSectionUiComponent =
    x(UnifiedPluginsSectionUiComponent::class.java, readableName = "'$sectionName' plugins section") {
      and(byType(JLabel::class.java), byAccessibleName(sectionName.title))
    }

  /**
   * Returns the row of the plugin in the section
   * The row is not pinned to one component instance. Each search finds the row again,
   * so the row still works after a state change.
   */
  private fun pluginRowInSection(
    sectionTitle: String,
    pluginName: String,
    timeout: Duration?,
    action: ListPluginComponent.() -> Unit,
  ): ListPluginComponent {
    val row = x(
      xQuery { and(byType(JPanel::class.java), byAccessibleName(sectionTitle)) } +
      xQuery { and(byType("com.intellij.ide.plugins.newui.ListPluginComponent"), byAccessibleName(pluginName)) },
      ListPluginComponent::class.java,
      readableName = "Plugin '$pluginName' in the '$sectionTitle' section",
    )
    if (timeout != null) {
      step("Wait for plugin '$pluginName' in the '$sectionTitle' section") {
        row.waitFound(timeout)
      }
    }
    return row.apply(action)
  }

  /**
   * Scrolls the list of plugin sections to the top.
   * The list has a vertical scroll bar only when its content does not fit, so the function does nothing otherwise.
   */
  fun scrollPluginsListToTop() {
    step("Scroll the plugins list to the top") {
      x { componentWithChild(byType(JScrollPane::class.java), byAccessibleName(PluginsSections.INSTALLED.title)) }
        .scrollBars()
        .filter { it.getOrientation() == JScrollBar.VERTICAL }
        .forEach { it.scrollToMinimum() }
    }
  }

  /**
   * Waits until the section header has no "Loading <section title>" label. Other sections can still load.
   */
  fun waitSectionLoaded(section: PluginsSections, timeout: Duration = 40.seconds) {
    val loadingLabel = x("Loading label of the '${section.title}' section") {
      and(byType(JLabel::class.java), byAccessibleName("Loading ${section.title}"))
    }
    waitFor("Expected NO loading label in the '${section.title}' section", timeout) {
      !loadingLabel.present()
    }
  }

  /**
   * Returns the row of the plugin in the certain section.
   * The function waits until the section is loaded.
   * @param timeout the time to wait for the row.
   * Pass a value to wait now, and to wait longer. Use it after a slow action, such as an installation.
   */
  fun getPluginFromSection(
    section: PluginsSections,
    pluginName: String,
    timeout: Duration? = null,
    action: ListPluginComponent.() -> Unit = {},
  ): ListPluginComponent {
    waitSectionLoaded(section)
    return pluginRowInSection(section.title, pluginName, timeout, action)
  }

  //use pluginRowInSection directly bc every custom section has url in the title
  fun getPluginFromCustomRepositorySection(
    repositoryUrl: String,
    pluginName: String,
    timeout: Duration? = null,
    action: ListPluginComponent.() -> Unit = {},
  ): ListPluginComponent = pluginRowInSection(repositoryUrl, pluginName, timeout, action)

  fun getInstalledPluginFromSection(
    pluginName: String,
    timeout: Duration? = null,
    action: ListPluginComponent.() -> Unit = {},
  ): ListPluginComponent {
    scrollPluginsListToTop()
    return getPluginFromSection(PluginsSections.INSTALLED, pluginName, timeout, action)
  }


  fun getBundledPluginFromSection(
    pluginName: String,
    timeout: Duration? = null,
    action: ListPluginComponent.() -> Unit = {},
  ): ListPluginComponent = getPluginFromSection(PluginsSections.BUNDLED, pluginName, timeout, action)

  fun getSuggestedPluginFromSection(
    pluginName: String,
    timeout: Duration? = null,
    action: ListPluginComponent.() -> Unit = {},
  ): ListPluginComponent = getPluginFromSection(PluginsSections.SUGGESTED, pluginName, timeout, action)

  fun getMarketplacePluginFromSection(
    pluginName: String,
    timeout: Duration? = null,
    action: ListPluginComponent.() -> Unit = {},
  ): ListPluginComponent = getPluginFromSection(PluginsSections.MARKETPLACE, pluginName, timeout, action)

  fun getAllPluginsFromSection(sectionName: PluginsSections): List<ListPluginComponent> =
    xx(
      xQuery { and(byType(JPanel::class.java), byAccessibleName(sectionName.title)) } +
      xQuery { byType("com.intellij.ide.plugins.newui.ListPluginComponent") },
      ListPluginComponent::class.java
    ).list()

  /**
   * Returns the first row that shows the plugin [pluginName] in all sections.
   * The unified page can show one plugin in more than one section at the same time.
   */
  fun getPluginFromList(pluginName: String, action: ListPluginComponent.() -> Unit = {}): ListPluginComponent {
    val rowQuery = xQuery { and(byType("com.intellij.ide.plugins.newui.ListPluginComponent"), byAccessibleName(pluginName)) }
    return x("($rowQuery)[1]", ListPluginComponent::class.java, "Plugin '$pluginName' in a list").apply(action)
  }

  fun isPluginPresentInList(pluginName: String): Boolean =
    getPluginFromList(pluginName).present()

  fun isPluginPresentInInstalled(pluginName: String): Boolean =
    getInstalledPluginFromSection(pluginName).present()

  fun pluginDetailsPage(action: PluginDetailsPage.() -> Unit = {}): PluginDetailsPage =
    x(PluginDetailsPage::class.java, "Plugins description page") { byType("com.intellij.ide.plugins.newui.PluginDetailsPageComponent") }.apply(action)

  //TODO Dirty kostyl because our plugin manager can show this btn in one of these places or in both
  // and we cant predict it until full refactoring
  fun checkAnyRestartBtnForPlugin(plugin: ListPluginComponent) {
    showPluginDetailsAfterInstallation(plugin)
    step("Wait for restart button to appear either in list or in details") {
      waitFor(errorMessage = { "Restart button isn't present neither in plugins list nor in plugin description" }, timeout = 2.minutes) {
        plugin.restartIdeButton.present() ||
        pluginDetailsPage().restartButtonDesc.present()
      }
    }
  }

  //TODO Same kostyl as checkAnyRestartBtnForPlugin: the plugin manager can show this btn in one of these places or in both.
  // The details page can also show the state on the option button.
  fun checkAnyInstalledBtnForPlugin(pluginName: String, timeout: Duration = 2.minutes) {
    checkAnyInstalledBtnForPlugin(getPluginFromList(pluginName), timeout)
  }

  /** Does the check of the other overload for the row [plugin], as [checkAnyRestartBtnForPlugin] does. */
  fun checkAnyInstalledBtnForPlugin(plugin: ListPluginComponent, timeout: Duration = 2.minutes) {
    step("Wait for installed button to appear either in list or in details") {
      showPluginDetailsAfterInstallation(plugin)
      waitFor(errorMessage = { "Installed button isn't present neither in plugins list nor in plugin description" }, timeout = timeout) {
        plugin.installedButton.present() ||
        pluginDetailsPage().installedButton.present() ||
        pluginDetailsPage().optionButton.let { it.present() && it.hasSubtext("Installed") }
      }
    }
  }


  /**
   * Clicks the row of [plugin], waits until the details page shows this plugin, and runs [action] on the page.
   *
   * The step finds the page by its accessible name, which has the plugin name. So the page of another plugin does not pass.
   */
  fun openPluginDetails(plugin: ListPluginComponent, action: PluginDetailsPage.() -> Unit = {}): PluginDetailsPage {
    val pluginName = checkNotNull(plugin.name) { "The plugin row has no name" }
    step("Open the details page of plugin '$pluginName'") {
      plugin.click()
      val details = pluginDetailsPageOf(pluginName)

      details.waitAnyTexts(pluginName)
    }
    return pluginDetailsPage(action)
  }

  /**
   * Opens the details page of [plugin] only when the page does not show this plugin yet.
   *
   * After an installation, the list can add a section above the row, and a click at that moment can hit the section header.
   */
  private fun showPluginDetailsAfterInstallation(plugin: ListPluginComponent) {
    val pluginName = checkNotNull(plugin.name) { "The plugin row has no name" }
    if (!pluginDetailsPageOf(pluginName).present()) {
      openPluginDetails(plugin)
    }
  }

  /**
   * Finds the details page that shows the plugin.
   */
  private fun pluginDetailsPageOf(pluginName: String): UiComponent =
    x("Details page of plugin '$pluginName'") {
      and(byType("com.intellij.ide.plugins.newui.PluginDetailsPageComponent"), byAccessibleName("$pluginName details"))
    }

  class ListPluginComponent(data: ComponentData) : UiComponent(
    data.copy(readableName = data.readableName ?: "Element in a list of plugins")) {
    private val listPluginComponent get() = driver.cast(component, ListPluginComponentRef::class)

    val name: String? get() = accessibleName
    val installButton: JButtonUiComponent =
      button("'Install' button") { and(byType(JButton::class.java), byAccessibleName("Install")) }
    val installedButton: UiComponent =
      x("Installed button") { and(byType(JButton::class.java), byAccessibleName("Installed")) }
    val uninstalledButton: UiComponent =
      x("Uninstalled button") { and(byType(JButton::class.java), byAccessibleName("Uninstalled")) }
    val enabledCheckBox: JCheckBoxUi = checkBox("State checkbox") { and(byType(JCheckBox::class.java), byAccessibleName("Enabled")) }
    val enabledControl: EnabledControlUiComponent =
      x(EnabledControlUiComponent::class.java, readableName = "Plugin state control") {
        (byType(JCheckBox::class.java) or byType("com.intellij.ui.components.OnOffButton")) and
          byAccessibleName("Enabled")
      }
    val enabledToggler: JCheckBoxUi = checkBox("State toggler") { and(byType(JToggleButton::class.java), byAccessibleName("Enabled")) }
    val ultimateTagLabel: UiComponent = x("'Ultimate'/'Pro' label") {
      (byType("com.intellij.ide.plugins.newui.TagComponent") or byType("com.intellij.ide.plugins.newui.LinkComponent")) and
        (byAccessibleName("Ultimate") or byAccessibleName("Pro"))
    }
    val proTagLabel: UiComponent = x("'Pro' label") { and(byType("com.intellij.ui.components.labels.LinkLabel"), byAccessibleName("Pro")) }
    val errorNotice: JTextComponentUI = textComponent("Error notice") { byType("com.intellij.ide.plugins.newui.ErrorComponent") }
    val unknownUpdateSourceWarning: UiComponent = x("Unknown update source warning") { byType("com.intellij.ui.components.JBTextArea") }
    val updatePluginButton: UiComponent = x("Update button") { byAccessibleName("Update") }
    val restartIdeButton: UiComponent = x("Restart button") { byAccessibleName("Restart IDE") }

    fun getPluginDescriptor(): PluginDescriptor =
      checkNotNull(listPluginComponent.getPluginModel().getDescriptor()) { "Plugin $name not found" }

    fun getPluginId(): String =
      getPluginDescriptor().getPluginId().getIdString()

    fun installPlugin(): ListPluginComponent {
      step("Wait for Install btn and click") {
        installButton.click()
      }
      return this
    }

    fun updatePlugin(): ListPluginComponent {
      step("Wait for update plugin btn and click") {
        updatePluginButton.click()
      }
      return this
    }

    fun checkInstalledBtn(): ListPluginComponent {
      step("Wait for the Installed btn appearance") {
        installedButton.waitFound()
      }
      return this
    }

    fun checkUninstalledBtn(): ListPluginComponent {
      step("Wait for the Uninstalled btn appearance") {
        uninstalledButton.waitFound()
      }
      return this
    }

    //TODO remove in the next iteration
    fun checkRestartBtnInPluginsList(timeout: Duration = 20.seconds): ListPluginComponent {
      step("Wait for the Restart IDE btn appearance in the plugins list") {
        restartIdeButton.waitFound(timeout)
      }
      return this
    }

    fun checkUiElementsForEnabledPlugin(): ListPluginComponent {
      step("Check UI elements for enabled plugin") {
        enabledCheckBox.waitSelected(true)
      }
      return this
    }

    fun checkPluginStateInUI(enabled: Boolean, timeout: Duration = 15.seconds) {
      step("Check the plugin state in the UI") {
        enabledControl.waitSelected(enabled, timeout)
      }
    }

    fun checkErrorContainsText(errorText: String): ListPluginComponent {
      step("[Check] The error  notice in the Plugins list contains text '$errorText'") {
        errorNotice.waitContainsText(errorText)
      }
      return this
    }

    fun clickEnableRequiredPluginLink(): ListPluginComponent {
      step("Click the Enable required plugin link in the plugin error notice") {
        waitFor(timeout = 30.seconds) {
          errorNotice.text.contains("Enable required plugin")
        }
        errorNotice.clickText("Enable required plugin")
      }
      return this
    }

    fun uninstallPluginByHotkey(): ListPluginComponent {
      step("Press hotkey to uninstall plugin") {
        keyboard { key(if (SystemInfo.isMac) KeyEvent.VK_BACK_SPACE else KeyEvent.VK_DELETE) }
      }
      step("Confirm plugin uninstallation in the dialog") {
        driver.ui.dialog(title = "Uninstall Plugin?") {
          button("Yes").click()
        }
      }
      return this
    }

    fun pluginDescription(): PluginDetailsPage {
      step("Open the plugin description page") {
        this.click()
      }
      return driver.ui.x(PluginDetailsPage::class.java) { byType("com.intellij.ide.plugins.newui.PluginDetailsPageComponent") }
    }
  }

  class EnabledControlUiComponent(data: ComponentData) : UiComponent(data) {
    private val abstractButton get() = driver.cast(component, AbstractButtonRef::class)

    fun isSelected(): Boolean = abstractButton.isSelected()

    fun check() {
      if (!isSelected()) click()
    }

    fun uncheck() {
      if (isSelected()) click()
    }

    fun waitSelected(selected: Boolean, timeout: Duration = 5.seconds) {
      waitFor("Plugin state control should be ${if (selected) "selected" else "not selected"}", timeout) {
        isSelected() == selected
      }
    }
  }

  class UnifiedPluginsSectionUiComponent(data: ComponentData) : UiComponent(data)
}

@Remote("com.intellij.ide.plugins.newui.ListPluginComponent")
interface ListPluginComponentRef {
  fun getPluginModel(): PluginUiModel
}

@Remote("javax.swing.AbstractButton")
interface AbstractButtonRef {
  fun isSelected(): Boolean
}

@Remote("com.intellij.ide.plugins.newui.PluginUiModel")
interface PluginUiModel {
  val pluginId: PluginId
  fun getDescriptor(): PluginDescriptor
}

@Remote("com.intellij.ui.components.JBTextField")
interface JBTextFieldRef {
  fun getEmptyText(): StatusTextRef
}

@Remote("com.intellij.util.ui.StatusText")
interface StatusTextRef {
  fun getText(): String
}

class PluginDetailsPage(data: ComponentData) : LoadablePluginsUiComponent(data) {
  val optionButton: OptionButtonUiComponent =
    x(OptionButtonUiComponent::class.java) { byType("com.intellij.ide.plugins.newui.buttons.OptionButton") }
  val installButton: UiComponent = x("Install button") { and(byType(JButton::class.java), byAccessibleName("Install")) }
  val installOptionButton: UiComponent =
    x("Install btn in plugin description") { byType("com.intellij.ide.plugins.newui.buttons.InstallOptionButton") }
  val uninstalledOptionButton: UiComponent = x("Uninstalled btn in plugin description") {
    and(byType("com.intellij.ide.plugins.newui.buttons.InstallOptionButton"),
        byAccessibleName("Uninstalled"))
  }
  val restartButtonDesc: UiComponent = x("Restart btn in plugin description") { byType("com.intellij.ide.plugins.newui.RestartButton") }
  val uninstallButton: UiComponent =
    x("Uninstall btn in plugin description") { and(byType(JButton::class.java), byAccessibleName("Uninstall")) }
  /**
   * The Installed button of the details page. An [optionButton] that shows "Installed" also holds an inner JButton with
   * the same name, so the locator skips the buttons inside an option button.
   */
  val installedButton: UiComponent = x("Installed btn in plugin description") {
    and(byType(JButton::class.java),
        byAccessibleName("Installed"),
        not("ancestor::div[${byType("com.intellij.ide.plugins.newui.buttons.OptionButton")}]"))
  }
  val disableButton: UiComponent =
    x("Disable btn in plugin description") { and(or(byClass("JButton"), byClass("MainButton")), byAccessibleName("Disable")) }
  val enableButton: UiComponent =
    x("Enable btn in plugin description") { and(or(byType(JButton::class.java), byClass("MainButton")), byAccessibleName("Enable")) }
  val updateButton: UiComponent =
    x("Update btn in plugin description") { and(or(byType(JButton::class.java), byClass("MainButton")), byAccessibleName("Update")) }
  val arrowButton: UiComponent =
    x("Uninstall dropdown") { byType($$"com.intellij.ui.components.BasicOptionButtonUI$ArrowButton") }
  val restartIdeButton: UiComponent = x("Restart button") { byAccessibleName("Restart IDE") }

  //val tabbedPane: JBTabbedPaneUiComponent
  //  get() = this@PluginDetailsPage.tabbedPane()
  val detailsTabs: PluginDetailsTabs = PluginDetailsTabs(this)
  val overviewTab: UiComponent = detailsTabs.tab("Overview")
  val whatsNewTab: UiComponent = detailsTabs.tab("What's New")
  val reviewsTab: UiComponent = detailsTabs.tab("Reviews")
  val additionalInfoTab: UiComponent = detailsTabs.tab("Additional Info")
  val updateSourceValue: UiComponent =
    x("${xQuery { and(byType(JLabel::class.java), byText("Updates from:")) }}/following-sibling::div[1]")
  val updateSourceBanners: UIComponentsList<UpdateSourceBannerUiComponent> =
    xx(UpdateSourceBannerUiComponent::class.java) { byType("com.intellij.ide.plugins.newui.UpdateSourceBanner") }
  val versionPanel: UiComponent = x { byType("com.intellij.ide.plugins.newui.VersionPanel") }
  val pluginHomepage: UiComponent = x("Plugin homepage link") { byAccessibleName("Plugin homepage") }
  val updateModeButton: UiComponent = x("Update mode button") { and(byType(JButton::class.java), byAccessibleName("Update mode")) }

  fun hasUnknownUpdateSourceWarningBanner(): Boolean = updateSourceBanners.list().any { it.isWarning() }
  fun hasUpdateSourceSetBanner(): Boolean = updateSourceBanners.list().any { it.isSuccess() }

  fun additionalText(text: String): UiComponent = x { and(byType(JLabel::class.java), byText(text)) }

  fun chooseUpdateSourceFromWarningBanner(updateSource: String): PluginDetailsPage {
    step("Choose '$updateSource' update source from warning banner") {
      updateSourceBanners.list().first { it.isWarning() }.chooseUpdateSourceAction.click()
      driver.ui.popup().list().clickItem(updateSource)
    }
    return this
  }

  fun chooseUpdateSourceFromDescription(updateSource: String): PluginDetailsPage {
    step("Choose '$updateSource' update source from `Update from` description") {
      check(detailsTabs.selectedTabName == additionalInfoTab.accessibleName) {
        "Tab \'${additionalInfoTab.accessibleName}\' is not selected; selected tab\'${detailsTabs.selectedTabName}\'"
      }
      updateSourceValue.click()
      driver.ui.popup().list().clickItem(updateSource)
    }
    return this
  }

  class PluginDetailsTabs(private val detailsPage: PluginDetailsPage) {
    private val intellijTabs: UIComponentsList<UiComponent> =
      detailsPage.xx { byType("com.intellij.ui.tabs.impl.JBTabsImpl") }
    private val swingTabs: JBTabbedPaneUiComponent by lazy { detailsPage.tabbedPane() }

    private fun waitForTabs() {
      detailsPage.waitAny {
        or(byType("com.intellij.ui.tabs.impl.JBTabsImpl"), byType("javax.swing.JTabbedPane"))
      }
    }

    val selectedTabName: String?
      get() {
        waitForTabs()
        return intellijTabs.list().singleOrNull()?.accessibleName ?: swingTabs.selectedTabName
      }

    fun tab(name: String): UiComponent {
      waitForTabs()
      return intellijTabs.list().singleOrNull()?.x {
        and(byType("com.intellij.ui.tabs.impl.TabLabel"), byAccessibleName(name))
      } ?: swingTabs.tab(name)
    }
  }

  fun installPlugin(): PluginDetailsPage {
    step("Click on 'Install' button in the plugin description") {
      installOptionButton.click()
    }
    waitLoaded(100.seconds)
    return this
  }

  fun updatePlugin(): PluginDetailsPage {
    step("Click on 'Update' button in the plugin description") {
      updateButton.click()
    }
    waitLoaded(40.seconds)
    return this
  }


  /**
   * Selects Uninstall in the dropdown and confirms the "Uninstall Plugin?" dialog with Yes.
   * When [expectedDialogSubText] is not null, the dialog text must contain it.
   * When [dialogTextMatches] is not null, the joined text of the dialog must satisfy it.
   */
  fun uninstallPlugin(expectedDialogSubText: String? = null, dialogTextMatches: ((String) -> Boolean)? = null): PluginDetailsPage =
    uninstallFromDropdown(itemText = "Uninstall", dialogTitle = "Uninstall Plugin?", expectedDialogSubText, dialogTextMatches)

  /** Selects Uninstall update in the dropdown of an updated bundled plugin and confirms the "Uninstall Plugin Update?" dialog with Yes. */
  fun uninstallBundledPluginUpdate(): PluginDetailsPage =
    uninstallFromDropdown(itemText = "Uninstall update", dialogTitle = "Uninstall Plugin Update?", expectedDialogSubText = null, dialogTextMatches = null)

  private fun uninstallFromDropdown(
    itemText: String,
    dialogTitle: String,
    expectedDialogSubText: String?,
    dialogTextMatches: ((String) -> Boolean)?,
  ): PluginDetailsPage {
    step("Click on dropdown and select '$itemText'") {
      arrowButton.click()
      driver.ui.popup().accessibleList().clickItem(itemText)
    }
    step("Confirm the '$dialogTitle' dialog") {
      driver.ui.dialog(title = dialogTitle) {
        if (expectedDialogSubText != null) waitContainsText(expectedDialogSubText)
        if (dialogTextMatches != null) {
          waitFor("The text of the '$dialogTitle' dialog matches the expected text", getter = { getAllTexts().asString() }, checker = dialogTextMatches)
        }
        button("Yes").click()
      }
    }
    return this
  }

  class OptionButtonUiComponent(data: ComponentData) : UiComponent(data) {
    val disableButton: UiComponent = x { and(or(byType(JButton::class.java), byClass("MainButton")), byAccessibleName("Disable")) }
    val enableButton: UiComponent = x { and(or(byType(JButton::class.java), byClass("MainButton")), byAccessibleName("Enable")) }
  }

  class UpdateSourceBannerUiComponent(data: ComponentData) : UiComponent(data) {
    private val banner get() = driver.cast(component, UpdateSourceBannerRef::class)

    val chooseUpdateSourceAction: UiComponent = x(xQuery { byVisibleText("Choose where to get updates") })

    fun isWarning(): Boolean = banner.getStatus().name() == "Warning"
    fun isSuccess(): Boolean = banner.getStatus().name() == "Success"
  }

  @Remote("com.intellij.ide.plugins.newui.UpdateSourceBanner")
  interface UpdateSourceBannerRef {
    fun getStatus(): EditorNotificationPanelStatusRef
  }

  @Remote($$"com.intellij.ui.EditorNotificationPanel$Status")
  interface EditorNotificationPanelStatusRef {
    fun name(): String
  }
}

//TODO made extension from WindowUiComponent on fixing remDev tests
fun IdeaFrameUI.shutdownDialog(accessibleName: String, action: RemDevShutdownDialog.() -> Unit = {}): RemDevShutdownDialog =
  x(RemDevShutdownDialog::class.java) { and(byType(JDialog::class.java), byAccessibleName(accessibleName)) }.apply(action)

class RemDevShutdownDialog(data: ComponentData) : DialogUiComponent(data) {
  val postponeButton: UiComponent = x("Postpone restart button") { and(byType(JButton::class.java), byText("Cancel")) }
  val shutdownButton: UiComponent = x("Shutdown button") { and(byType(JButton::class.java), byAccessibleName("Shutdown")) }
}

fun IdeaFrameUI.restartDialog(action: RestartDialog.() -> Unit = {}): RestartDialog =
  x(RestartDialog::class.java) { and(byType(JDialog::class.java), byAccessibleName("IntelliJ IDEA and Plugin Updates")) }


class RestartDialog(data: ComponentData) : DialogUiComponent(data) {
  val restartIdeButton: UiComponent =
    x("Restart button") { and(byType(JButton::class.java), or(byText("Restart"), byText("Shutdown"))) }
  val postponeButton: UiComponent = x("Not Now button") { and(byType(JButton::class.java), byText("Not Now")) }

  fun postponeRestart() {
    step("Click Not now button in Restart IDE dialog") {
      postponeButton.click()
    }
  }

  fun restart() {
    step("Click Restart IDE button in Restart IDE dialog") {
      restartIdeButton.click()
    }
  }
}

fun PluginsSettingsPageUiComponent.installationErrorDialog(action: DialogUiComponent.() -> Unit = {}): DialogUiComponent =
  x(DialogUiComponent::class.java, readableName = "Installation error dialog") {
    contains(byAccessibleName("download or installation failed"))
  }.apply(action)

enum class PluginsSections(val title: String) {
  SUGGESTED("Suggested"),
  BUNDLED("Bundled"),
  MARKETPLACE("Marketplace"),
  INSTALLED("Installed"),
  INSTALLING("Installing")
}

enum class PluginsFilter(val title: String, val query: String) {
  UPDATE_AVAILABLE("Update available", "/outdated"),
  ENABLED("Enabled", "/enabled"),
  DISABLED("Disabled", "/disabled"),
  INVALID("Invalid", "/invalid"),
  UPDATED_BUNDLED("Updated bundled", "/updatedBundled"),
}

//this popup is a separate component, not a part of settings window
fun Finder.filteringPopup(action: PluginsFilteringPopup.() -> Unit = {}): PluginsFilteringPopup =
  x(PluginsFilteringPopup::class.java, readableName = "Plugin filtering popup") {
    componentWithChild(byClass("HeavyWeightWindow"), byType(JList::class.java))
  }.apply(action)

class PluginsFilteringPopup(data: ComponentData) : PopupUiComponent(data) {
  val actions: JListUiComponent = list()

  fun clickFilter(filter: PluginsFilter): PluginsFilteringPopup {
    step("Click filter ${filter.title}") {
      actions.clickItem(filter.title)
    }
    return this
  }
}

//this popup is a separate component, not a part of settings window
fun Finder.sortingPopup(action: PluginsSortingPopup.() -> Unit = {}): PluginsSortingPopup =
  x(PluginsSortingPopup::class.java, readableName = "Plugins sorting popup") {
    componentWithChild(byClass("HeavyWeightWindow"), byType(JList::class.java))
  }.apply(action)


enum class PluginsSort(val title: String, val query: String) {
  RELEVANCE("Relevance", ""),
  DOWNLOADS("Downloads", "/sortBy:downloads"),
  NAME("Name", "/sortBy:name"),
  UPDATED("Updated", "/sortBy:updated")
}

class PluginsSortingPopup(data: ComponentData) : PopupUiComponent(data) {
  val actions: JListUiComponent = list()

  /** Returns the index in the popup, or fails if the popup does not show it. */
  fun indexOf(sort: PluginsSort): Int {
    val index = actions.rawItems.indexOf(sort.title)
    check(index >= 0) { "Sort action '${sort.title}' not found; available actions: ${actions.rawItems}" }
    return index
  }

  fun clickOnSort(sort: PluginsSort): PluginsSortingPopup {
    val index = indexOf(sort)
    step("Click the '${sort.title}' sort item at index $index") {
      actions.clickItemAtIndex(index)
    }
    return this
  }

  fun changeSort(newSort: PluginsSort) {
    actions.clickItemAtIndex(indexOf(newSort))
    close()
  }
}


//this dialog is a separate component, not a part of settings window
fun Finder.customRepositoriesDialog(action: CustomPluginsRepositoryListDialog.() -> Unit = {}): CustomPluginsRepositoryListDialog =
  x(CustomPluginsRepositoryListDialog::class.java, readableName = "Custom repositories list dialog") {
    byTitle("Custom Plugin Repositories")
  }.apply(action)

//this popup is a separate component, not a part of settings window
fun Finder.gearSettingsPopup(action: GearSettingsPopup.() -> Unit = {}): GearSettingsPopup =
  x(GearSettingsPopup::class.java, readableName = "Plugins gear settings popup") {
    componentWithChild(byType(javax.swing.JWindow::class.java), byType(com.intellij.ui.components.JBList::class.java))
  }.apply(action)


class GearSettingsPopup(data: ComponentData) : PopupUiComponent(data) {

  fun addCustomPluginRepo(repositoryUrl: String) {
    step("Click on 'Manage Plugin Repositories' item") {
      accessibleList().clickItem("Manage Plugin Repositories…")
    }
    driver.ui.customRepositoriesDialog().addCustomRepository(repositoryUrl)
  }

  fun installPluginFromDisk(pluginZipPath: Path) {
    step("Click on 'Install Plugin from Disk' item") {
      accessibleList().clickItem("Install Plugin from Disk")
    }
    step("Choose plugin zip file in the File Chooser") {
      driver.ui.fileChooser({ byAccessibleName("Choose Plugin File") }).openPath(pluginZipPath)
    }
  }
}

class CustomPluginsRepositoryListDialog(data: ComponentData) : DialogUiComponent(data) {
  val addRepoBtn: UiComponent = x("Add custom repository button") { byAccessibleName("Add") }

  // 'Add' inserts an empty row and starts its cell editor, which is an ExtendableTextField focused asynchronously
  private val repoUrlField: JTextFieldUI =
    textField("Custom repository url field") { byType("com.intellij.ui.components.fields.ExtendableTextField") }

  fun addCustomRepository(repoUrl: String) {
    step("Add custom plugin repository '$repoUrl'") {
      addRepoBtn.click()
      table().should("cell editor of the table with custom repos should be focused") { driver.hasFocus(this) }
      repoUrlField.text = repoUrl
      okButton.click()
    }
  }
}
