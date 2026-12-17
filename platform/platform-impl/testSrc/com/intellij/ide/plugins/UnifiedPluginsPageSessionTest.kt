// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.icons.AllIcons
import com.intellij.ide.CopyPasteManagerEx
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.api.PluginDto
import com.intellij.ide.plugins.marketplace.BundlePlugin
import com.intellij.ide.plugins.marketplace.BundleSearchResult
import com.intellij.ide.plugins.marketplace.statistics.UnifiedPluginSearchStatistics
import com.intellij.ide.plugins.marketplace.statistics.enums.PluginManagerOpenSourceEnum
import com.intellij.ide.plugins.marketplace.statistics.enums.UnifiedPluginSearchFilterKind
import com.intellij.ide.plugins.marketplace.statistics.enums.UnifiedPluginSearchQueryShape
import com.intellij.ide.plugins.marketplace.statistics.enums.UnifiedPluginSearchSection
import com.intellij.ide.plugins.marketplace.statistics.enums.UnifiedPluginSearchSourceKind
import com.intellij.ide.plugins.marketplace.utils.MarketplaceCustomizationService
import com.intellij.ide.plugins.newui.CustomPluginRepository
import com.intellij.ide.plugins.newui.CustomPluginRepositoryLoadResult
import com.intellij.ide.plugins.newui.DefaultUiPluginManagerController
import com.intellij.ide.plugins.newui.EventHandler.SelectionType
import com.intellij.ide.plugins.newui.LegacyPluginUiHost
import com.intellij.ide.plugins.newui.ListPluginComponent
import com.intellij.ide.plugins.newui.PluginDetailsPageComponent
import com.intellij.ide.plugins.newui.PluginInstallationState
import com.intellij.ide.plugins.newui.PluginManagerSession
import com.intellij.ide.plugins.newui.PluginManagerSessionService
import com.intellij.ide.plugins.newui.PluginOperationContext
import com.intellij.ide.plugins.newui.PluginOperationKind
import com.intellij.ide.plugins.newui.PluginOperationTerminalResult
import com.intellij.ide.plugins.newui.PluginSource
import com.intellij.ide.plugins.newui.PluginStatus
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.ide.plugins.newui.PluginUpdateSourceState
import com.intellij.ide.plugins.newui.PluginUpdatesEvent
import com.intellij.ide.plugins.newui.UiPluginManagerController
import com.intellij.ide.plugins.newui.UpdateButton
import com.intellij.ide.plugins.unified.DefaultUnifiedPluginRepositoryDataProvider
import com.intellij.ide.plugins.unified.PluginItemState
import com.intellij.ide.plugins.unified.UnifiedPluginInternalGroup
import com.intellij.ide.plugins.unified.UnifiedPluginInventory
import com.intellij.ide.plugins.unified.UnifiedPluginInventoryItem
import com.intellij.ide.plugins.unified.UnifiedPluginLocalDataProvider
import com.intellij.ide.plugins.unified.UnifiedPluginLocalSnapshot
import com.intellij.ide.plugins.unified.UnifiedPluginMarketplaceDataProvider
import com.intellij.ide.plugins.unified.UnifiedPluginMarketplaceFetchResult
import com.intellij.ide.plugins.unified.UnifiedPluginMarketplaceSnapshot
import com.intellij.ide.plugins.unified.UnifiedPluginRepositoryCatalogResult
import com.intellij.ide.plugins.unified.UnifiedPluginRepositoryContent
import com.intellij.ide.plugins.unified.UnifiedPluginRepositoryDataProvider
import com.intellij.ide.plugins.unified.UnifiedPluginUpdateAllCallback
import com.intellij.ide.plugins.unified.UnifiedPluginUpdateAllExecutor
import com.intellij.ide.plugins.unified.UnifiedPluginUpdateAllRequest
import com.intellij.ide.plugins.unified.UnifiedPluginsPageActions
import com.intellij.ide.plugins.unified.buildLocalSnapshot
import com.intellij.ide.plugins.unified.buildMarketplaceSnapshot
import com.intellij.ide.ui.LafManager
import com.intellij.internal.statistic.FUCollectorTestCase
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataMap
import com.intellij.openapi.actionSystem.DataProvider
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DataSnapshotProvider
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.application.ApplicationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.impl.ApplicationInfoImpl.DEFAULT_PLUGINS_HOST
import com.intellij.openapi.components.service
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.newEditor.SpotlightPainter
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.updateSettings.impl.PluginUpdateSourceService
import com.intellij.openapi.updateSettings.impl.PluginUpdateSourceServiceImpl
import com.intellij.openapi.util.ActionCallback
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ExpirableRunnable
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.IdeFrame
import com.intellij.platform.testFramework.plugins.buildZip
import com.intellij.platform.testFramework.plugins.depends
import com.intellij.platform.testFramework.plugins.plugin
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import com.intellij.ui.ComponentUtil
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.SearchFieldWithExtension
import com.intellij.ui.hover.HoverListener
import com.intellij.ui.popup.list.SelectablePanel
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.withForcedRespectIsShowingClientProperty
import com.intellij.util.ui.withShowingChanged
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Point
import java.awt.Window
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.event.FocusEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JToggleButton
import javax.swing.SwingUtilities
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@TestApplication
@Timeout(30)
@RegistryKey(key = "platform.limit.plugin.update.source.by.configured.one", value = "false")
internal class UnifiedPluginsPageSessionTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun beforeAll() {
      LafManager.getInstance()
    }
  }

  @Test
  fun `session renders the unified shell and supports compatibility search`(): Unit =
    uiTest {
      val session = createSession("initial query")
      try {
        val content = session.getComponent()
        val center = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
        val searchField = componentsOfType(center, SearchTextField::class.java).single()

        assertThat(session.getComponent()).isSameAs(content)
        assertThat(session.getCenterComponent(Configurable.TopComponentController.EMPTY)).isSameAs(center)
        assertThat(componentsOfType(content, SearchTextField::class.java)).isEmpty()
        assertThat(searchField.text).isEqualTo("initial query")
        assertThat(session.getPreferredFocusedComponent()).isSameAs(searchField.textEditor)
        assertThat(searchField.textEditor.actionListeners).isNotEmpty()

        session.enableSearch("enabled query")!!.run()
        assertThat(searchField.text).isEqualTo("enabled query")
        session.openMarketplaceTab("marketplace query")
        assertThat(searchField.text).isEqualTo("marketplace query")
        session.openInstalledTab("installed query")
        assertThat(searchField.text).isEqualTo("installed query")

        val centerData = snapshot(center)
        val contentData = snapshot(content)
        assertThat(centerData[PluginManagerConfigurable.PLUGIN_INSTALL_CALLBACK_DATA_KEY]).isNotNull()
        assertThat(contentData[PlatformDataKeys.COPY_PROVIDER]).isNotNull()
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `settings menu offers Check for Updates after automatic updates`(@TestDisposable disposable: Disposable): Unit = uiTest {
    val policy = object : PluginManagementPolicy by PluginManagementPolicy.getInstance() {
      override fun isAvailable(): Boolean = true
      override fun isPluginAutoUpdateAllowed(): Boolean = true
    }
    ExtensionTestUtil.maskExtensions(PluginManagementPolicy.EP, listOf(policy), disposable)
    val host = LegacyPluginUiHost(parentScope = this, operationScope = this)
    try {
      var checks = 0
      val actions = UnifiedPluginsPageActions(
        parentComponent = JPanel(),
        pageScope = this,
        host = host,
        customizer = null,
        onRefreshRequested = { error("Unexpected page refresh") },
        onCheckForUpdatesRequested = { checks++ },
        installedPlugins = { emptyList() },
        onPluginInstalledFromDisk = { error("Unexpected disk installation") },
      )
      val children = actions.group.getChildren(null)
      val automaticUpdates = children.indexOfFirst {
        it.templatePresentation.text == IdeBundle.message("updates.plugins.autoupdate.settings.action")
      }
      assertThat(automaticUpdates).isZero()
      val check = children[automaticUpdates + 1]
      assertThat(check.templatePresentation.text).isEqualTo(IdeBundle.message("plugins.configurable.check.for.updates.action"))
      check.actionPerformed(TestActionEvent.createTestEvent(check))
      assertThat(checks).isEqualTo(1)
    }
    finally {
      host.dispose(closeSession = true)
    }
  }

  @Test
  fun `disk install selects the new plugin before Apply`() = uiTest {
    assertDiskInstallRevealsPlugin(searchQuery = null, pluginId = "disk.install.selection")
  }

  @Test
  fun `disk install clears the search and selects the new plugin`() = uiTest {
    assertDiskInstallRevealsPlugin(searchQuery = "Existing", pluginId = "disk.install.search")
  }

  @Test
  fun `Copy includes the name ID and version of every selected plugin`(@TestDisposable disposable: Disposable): Unit =
    uiTest {
      var copiedText: Any? = null
      val clipboard = object : CopyPasteManagerEx() {
        override fun setContents(content: Transferable) {
          copiedText = content.getTransferData(DataFlavor.stringFlavor)
        }
      }
      ApplicationManager.getApplication().replaceService(CopyPasteManager::class.java, clipboard, disposable)

      val installed = inventoryItem("installed.plugin", "Installed Plugin", version = "1.2")
      val bundled = inventoryItem("bundled.plugin", "Bundled Plugin", bundled = true, version = "3.4")
      val provider = FixedLocalDataProvider(UnifiedPluginInventory(listOf(installed), listOf(bundled)))
      val session = createSession(null, provider)
      try {
        val content = session.getComponent()
        val pluginIds = listOf(installed.model.pluginId, bundled.model.pluginId)
        session.select(pluginIds)
        waitForSelectedPluginIds(content, pluginIds.map { it.idString }.toSet())

        val copyProvider = checkNotNull(snapshot(content)[PlatformDataKeys.COPY_PROVIDER])
        assertThat(copyProvider.isCopyEnabled(DataContext.EMPTY_CONTEXT)).isTrue()
        copyProvider.performCopy(DataContext.EMPTY_CONTEXT)

        assertThat(copiedText).isEqualTo("Installed Plugin (installed.plugin, 1.2)\nBundled Plugin (bundled.plugin, 3.4)")
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `stale Settings clear does not replace Marketplace navigation`(): Unit =
    uiTest {
      val session = createSession(null)
      try {
        session.enableSearch("Settings query")!!.run()
        val staleClear = session.enableSearch("")!!

        session.openMarketplaceTab("Marketplace query")
        staleClear.run()

        assertThat(searchField(session).text).isEqualTo("Marketplace query")
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `explicit empty Settings request clears Marketplace navigation`(): Unit =
    uiTest {
      val session = createSession(null)
      try {
        session.openMarketplaceTab("Marketplace query")

        session.enableSearch("")!!.run()

        assertThat(searchField(session).text).isEmpty()
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `page input invalidates a pending Settings action`(): Unit =
    uiTest {
      val session = createSession(null)
      try {
        session.enableSearch("Settings query")!!.run()
        val staleClear = session.enableSearch("")!!

        val searchField = searchField(session)
        searchField.text = "Page query"
        staleClear.run()

        assertThat(searchField.text).isEqualTo("Page query")
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `search filter invalidates a pending Settings action`(): Unit =
    uiTest {
      val session = createSession(null)
      try {
        session.enableSearch("Settings query")!!.run()
        val staleClear = session.enableSearch("")!!
        val searchComponent = componentsOfType(
          session.getCenterComponent(Configurable.TopComponentController.EMPTY),
          SearchFieldWithExtension::class.java,
        ).single()
        val filterButton = componentsOfType(searchComponent, ActionButton::class.java).last()
        val filterGroup = filterButton.action as ActionGroup
        val disabledAction = filterGroup.getChildren(TestActionEvent.createTestEvent()).takeLast(6)[2]

        disabledAction.actionPerformed(TestActionEvent.createTestEvent(disabledAction))
        staleClear.run()

        waitForSearchQuery(searchField(session), "Settings query /disabled")
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `Settings can clear its current query`(): Unit =
    uiTest {
      val session = createSession(null)
      try {
        session.enableSearch("Settings query")!!.run()

        session.enableSearch("")!!.run()

        assertThat(searchField(session).text).isEmpty()
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `Spotlight search applies its query without requesting focus`(@TestDisposable disposable: Disposable): Unit =
    uiTest {
      val focusManager = RecordingIdeFocusManager(IdeFocusManager.getGlobalInstance())
      ApplicationManager.getApplication().replaceService(IdeFocusManager::class.java, focusManager, disposable)
      val session = createSession(null)
      try {
        SpotlightSearchCaller().applySearch(session, "Spotlight query")

        assertThat(searchField(session).text).isEqualTo("Spotlight query")
        assertThat(focusManager.requestedComponents).isEmpty()

        session.enableSearch("Direct query")!!.run()

        assertThat(focusManager.requestedComponents).containsExactly(searchField(session))
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `only the latest pending Settings action applies`(): Unit =
    uiTest {
      val session = createSession(null)
      try {
        val first = session.enableSearch("First query")!!
        val second = session.enableSearch("Second query")!!

        first.run()
        assertThat(searchField(session).text).isEmpty()

        second.run()
        assertThat(searchField(session).text).isEqualTo("Second query")
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `empty Settings request invalidates a pending action`(): Unit =
    uiTest {
      val session = createSession(null)
      try {
        val pending = session.enableSearch("Pending query")!!

        assertThat(session.enableSearch("")).isNull()
        pending.run()

        assertThat(searchField(session).text).isEmpty()
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `disposed session ignores a pending Settings action`(): Unit =
    uiTest {
      val session = createSession(null)
      val searchField = searchField(session)
      val pending = session.enableSearch("Pending query")!!

      Disposer.dispose(session)
      pending.run()

      assertThat(searchField.text).isEmpty()
    }

  @Test
  fun `session reports each non-empty search after all sources settle`(): Unit =
    uiTest {
      val searches = mutableListOf<Pair<UnifiedPluginSearchStatistics, Int>>()
      val provider = FixedLocalDataProvider(
        UnifiedPluginInventory(listOf(inventoryItem("local.plugin", "Local Plugin")), emptyList())
      )
      val session = createSession(
        searchQuery = "Plugin /vendor:Private",
        provider = provider,
        unifiedSearchLogger = { statistics, searchIndex -> searches.add(statistics to searchIndex) },
      )
      try {
        waitForSearchCount(searches, 1)

        val first = searches.single()
        assertThat(first.second).isEqualTo(0)
        assertThat(first.first.queryShape).isEqualTo(UnifiedPluginSearchQueryShape.TEXT_AND_CONTROLS)
        assertThat(first.first.filterKinds).containsExactly(UnifiedPluginSearchFilterKind.VENDOR)
        assertThat(first.first.sourceKinds).containsExactly(
          UnifiedPluginSearchSourceKind.LOCAL,
          UnifiedPluginSearchSourceKind.INTERNAL,
          UnifiedPluginSearchSourceKind.MARKETPLACE,
          UnifiedPluginSearchSourceKind.CUSTOM_REPOSITORY,
        )
        assertThat(first.first.resultCounts[UnifiedPluginSearchSection.INSTALLED]).isEqualTo(0)

        session.enableSearch("Plugin /tag:Private")!!.run()
        waitForSearchCount(searches, 2)

        assertThat(searches.map { it.second }).containsExactly(0, 1)
        assertThat(searches.last().first.filterKinds).containsExactly(UnifiedPluginSearchFilterKind.TAG)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `session reports filter selection removal and sort changes`(): Unit =
    uiTest {
      val searches = mutableListOf<Pair<UnifiedPluginSearchStatistics, Int>>()
      val session = createSession(
        searchQuery = "Plugin",
        unifiedSearchLogger = { statistics, searchIndex -> searches.add(statistics to searchIndex) },
      )
      try {
        waitForSearchCount(searches, 1)
        val disabled = filterActions(session).takeLast(6)[2]

        disabled.actionPerformed(TestActionEvent.createTestEvent(disabled))
        waitForSearchCount(searches, 2)

        assertThat(searches.last().first.queryShape).isEqualTo(UnifiedPluginSearchQueryShape.TEXT_AND_CONTROLS)
        assertThat(searches.last().first.filterKinds).containsExactly(UnifiedPluginSearchFilterKind.DISABLED)

        disabled.actionPerformed(TestActionEvent.createTestEvent(disabled))
        waitForSearchCount(searches, 3)

        assertThat(searches.last().first.queryShape).isEqualTo(UnifiedPluginSearchQueryShape.TEXT_ONLY)
        assertThat(searches.last().first.filterKinds).isEmpty()

        val header = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
        val searchComponent = componentsOfType(header, SearchFieldWithExtension::class.java).single()
        val sortGroup = componentsOfType(searchComponent, ActionButton::class.java).first().action as ActionGroup
        val name = sortGroup.getChildren(TestActionEvent.createTestEvent())[3]

        name.actionPerformed(TestActionEvent.createTestEvent(name))
        waitForSearchCount(searches, 4)

        assertThat(searches.last().first.sort).isEqualTo(MarketplaceTabSearchSortByOptions.NAME)

        name.actionPerformed(TestActionEvent.createTestEvent(name))
        session.enableSearch("Plugin /tag:Private")!!.run()
        waitForSearchCount(searches, 5)

        assertThat(searches.map { it.second }).containsExactly(0, 1, 2, 3, 4)
        assertThat(searches.last().first.filterKinds).containsExactly(UnifiedPluginSearchFilterKind.TAG)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `session reports each installed menu filter with and without text`(): Unit =
    uiTest {
      val kinds = listOf(
        UnifiedPluginSearchFilterKind.OUTDATED,
        UnifiedPluginSearchFilterKind.ENABLED,
        UnifiedPluginSearchFilterKind.DISABLED,
        UnifiedPluginSearchFilterKind.INVALID,
        UnifiedPluginSearchFilterKind.UPDATED_BUNDLED,
        UnifiedPluginSearchFilterKind.BUILT_IN,
      )
      for (text in listOf("", "Plugin")) {
        val searches = mutableListOf<Pair<UnifiedPluginSearchStatistics, Int>>()
        val session = createSession(
          searchQuery = text,
          unifiedSearchLogger = { statistics, searchIndex -> searches.add(statistics to searchIndex) },
        )
        try {
          var searchCount = if (text.isEmpty()) 0 else 1
          if (searchCount != 0) waitForSearchCount(searches, searchCount)
          for ((index, kind) in kinds.withIndex()) {
            val action = filterActions(session).takeLast(kinds.size)[index]
            action.actionPerformed(TestActionEvent.createTestEvent(action))
            waitForSearchCount(searches, ++searchCount)

            val statistics = searches.last().first
            assertThat(statistics.filterKinds).containsExactly(kind)
            val shape = if (text.isEmpty()) UnifiedPluginSearchQueryShape.CONTROLS_ONLY else UnifiedPluginSearchQueryShape.TEXT_AND_CONTROLS
            assertThat(statistics.queryShape).isEqualTo(shape)
          }
          assertThat(searches.map { it.second }).containsExactlyElementsOf(0 until searchCount)
        }
        finally {
          Disposer.dispose(session)
        }
      }
    }

  @Test
  fun `session reports only the latest menu query after pending sources settle`(): Unit =
    uiTest {
      val searches = mutableListOf<Pair<UnifiedPluginSearchStatistics, Int>>()
      val repositoryResult = CompletableDeferred<List<PluginUiModel>>()
      val repository = CustomPluginRepository("private.repository", PluginSource.LOCAL)
      val session = createSession(
        searchQuery = "Plugin",
        repositoryProvider = DeferredRepositoryDataProvider(listOf(repository), mapOf(repository.id to repositoryResult)),
        unifiedSearchLogger = { statistics, searchIndex -> searches.add(statistics to searchIndex) },
      )
      try {
        val installedActions = filterActions(session).takeLast(6)
        val disabled = installedActions[2]
        val enabled = installedActions[1]

        disabled.actionPerformed(TestActionEvent.createTestEvent(disabled))
        enabled.actionPerformed(TestActionEvent.createTestEvent(enabled))

        assertThat(searches).isEmpty()
        repositoryResult.complete(emptyList())
        waitForSearchCount(searches, 1)

        assertThat(searches.single().second).isEqualTo(2)
        assertThat(searches.single().first.queryShape).isEqualTo(UnifiedPluginSearchQueryShape.TEXT_AND_CONTROLS)
        assertThat(searches.single().first.sourceKinds).containsExactly(UnifiedPluginSearchSourceKind.LOCAL)
        waitForSearchQuery(searchField(session), "Plugin /enabled")
      }
      finally {
        repositoryResult.complete(emptyList())
        Disposer.dispose(session)
      }
    }

  @Test
  fun `session started identifies the unified page`(@TestDisposable disposable: Disposable): Unit =
    uiTest {
      lateinit var session: UnifiedPluginsPageSession
      val events = FUCollectorTestCase.collectLogEvents(disposable) {
        session = createSession(null)
      }
      try {
        assertThat(events.single { it.event.id == "session.started" }.event.data["isUnifiedPage"]).isEqualTo(true)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `search and actions stay vertically centered`(): Unit =
    uiTest {
      val session = createSession(null)
      try {
        val header = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
        val searchComponent = componentsOfType(header, SearchFieldWithExtension::class.java).single()
        val updateAllButton = updateAllButton(header)
        updateAllButton.isVisible = true
        updateAllButton.text = "Update All"
        val settingsToolbar = header.components.single { it !== searchComponent && it !is JButton && it !is JLabel }
        val layout = header.layout as GridBagLayout
        val searchConstraints = layout.getConstraints(searchComponent)
        val updateAllConstraints = layout.getConstraints(updateAllButton)
        val settingsConstraints = layout.getConstraints(settingsToolbar)
        val searchContent = searchComponent.components.single() as JComponent
        header.setSize(header.preferredSize.width, header.preferredSize.height + 12)

        header.doLayout()

        assertThat(searchContent.border.getBorderInsets(searchContent).top).isZero()
        assertThat(searchContent.border.getBorderInsets(searchContent).bottom).isZero()
        assertThat(searchComponent.height).isEqualTo(searchComponent.preferredSize.height)
        assertThat(updateAllButton.height).isEqualTo(updateAllButton.preferredSize.height)
        assertThat(searchComponent.y).isEqualTo((header.height - searchComponent.height) / 2)
        assertThat(updateAllButton.y).isEqualTo((header.height - updateAllButton.height) / 2)
        assertThat(searchConstraints.gridy).isEqualTo(settingsConstraints.gridy)
        assertThat(updateAllConstraints.gridy).isEqualTo(settingsConstraints.gridy)
        assertThat(searchConstraints.anchor).isEqualTo(GridBagConstraints.CENTER)
        assertThat(updateAllConstraints.anchor).isEqualTo(GridBagConstraints.CENTER)
        assertThat(settingsConstraints.anchor).isEqualTo(GridBagConstraints.WEST)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `operation status uses only free header space`(): Unit = uiTest {
    val session = createSession(null)
    try {
      val header = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
      val search = componentsOfType(header, SearchFieldWithExtension::class.java).single()
      val status = header.components.filterIsInstance<JLabel>().single()
      val preferredSize = header.preferredSize
      val minimumSize = header.minimumSize

      status.text = "Installing a plugin with a long name"
      status.isVisible = true
      assertThat(header.preferredSize).isEqualTo(preferredSize)
      assertThat(header.minimumSize).isEqualTo(minimumSize)

      header.setSize(preferredSize.width + JBUI.scale(40), preferredSize.height)
      header.doLayout()
      assertThat(search.width).isEqualTo(search.preferredSize.width)
      assertThat(status.width).isPositive().isLessThan(status.preferredSize.width)
      assertThat(status.x + status.width).isLessThanOrEqualTo(header.width)
      assertThat(status.getToolTipText(null)).isEqualTo(status.text)
    }
    finally {
      Disposer.dispose(session)
    }
  }

  @Test
  fun `pending restart shares the header slot with active progress`(): Unit = uiTest {
    val existing = inventoryItem("restart.existing", "Existing Plugin")
    val provider = FixedLocalDataProvider(UnifiedPluginInventory(listOf(existing), emptyList()))
    val checkingForUpdates = MutableStateFlow(false)
    val session = createSession(null, provider, updateCheckInProgress = checkingForUpdates)
    try {
      val header = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
      val restart = restartButton(header)
      val status = header.components.filterIsInstance<JLabel>().single()
      assertThat(restart.isVisible).isFalse()
      assertThat(restart.icon).isSameAs(AllIcons.Actions.Restart)
      val layout = header.layout as GridBagLayout
      assertThat(layout.getConstraints(restart).gridx).isEqualTo(layout.getConstraints(status).gridx)
      val checkingText = IdeBundle.message("plugins.configurable.operation.checking.updates")
      checkingForUpdates.value = true
      waitUntilAssertSucceeds {
        assertThat(status.isVisible).isTrue()
        assertThat(status.text).isEqualTo(checkingText)
      }

      val content = session.getComponent()
      waitForPluginIds(content, setOf(existing.model.pluginId.idString))
      val model = componentsOfType(content, ListPluginComponent::class.java).single().getModelFacade().getModel()
      val plugin = PluginDto("New Plugin", PluginId.getId("restart.install"))
      val install = PluginOperationContext.create(plugin.pluginId, PluginSource.LOCAL, PluginOperationKind.INSTALL)
      model.operationStarted(install, plugin)
      waitUntilAssertSucceeds {
        assertThat(status.text).isEqualTo(IdeBundle.message("plugins.configurable.operation.installing.plugin", plugin.name))
      }
      model.operationTargetFinished(install, PluginSource.LOCAL, PluginOperationTerminalResult.SUCCEEDED, restartRequired = true)
      model.operationFinished(install)
      waitForButton(restart, "Restart IDE", enabled = true)

      val update = PluginOperationContext.create(existing.model.pluginId, PluginSource.LOCAL, PluginOperationKind.UPDATE)
      model.operationStarted(update, existing.model)
      waitUntilAssertSucceeds {
        assertThat(status.isVisible).isTrue()
        assertThat(status.text).isEqualTo(IdeBundle.message("plugins.configurable.operation.updating.plugin", existing.model.name))
        assertThat(restart.isVisible).isFalse()
      }

      session.enableSearch("No matching plugin")!!.run()
      model.operationTargetFinished(update, PluginSource.LOCAL, PluginOperationTerminalResult.SUCCEEDED)
      model.operationFinished(update)
      waitForButton(restart, "Restart IDE", enabled = true)
      assertThat(status.isVisible).isFalse()

      session.reset()
      waitUntilAssertSucceeds {
        assertThat(restart.isVisible).isFalse()
        assertThat(status.isVisible).isTrue()
        assertThat(status.text).isEqualTo(checkingText)
      }
      checkingForUpdates.value = false
      waitUntilAssertSucceeds { assertThat(status.isVisible).isFalse() }
    }
    finally {
      Disposer.dispose(session)
    }
  }

  @Test
  fun `uninstall progress stays in the header across search changes`(): Unit = uiTest {
    val plugin = inventoryItem("uninstall.plugin", "Uninstall Plugin")
    val provider = FixedLocalDataProvider(UnifiedPluginInventory(listOf(plugin), emptyList()))
    val checkingForUpdates = MutableStateFlow(true)
    val session = createSession(null, provider, updateCheckInProgress = checkingForUpdates)
    try {
      val header = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
      val status = header.components.filterIsInstance<JLabel>().single()
      val content = session.getComponent()
      waitForPluginIds(content, setOf(plugin.model.pluginId.idString))
      val model = componentsOfType(content, ListPluginComponent::class.java).single().getModelFacade().getModel()
      val result = CompletableDeferred<Boolean>()
      val controller = object : UiPluginManagerController by DefaultUiPluginManagerController {
        override suspend fun performUninstall(sessionId: String, pluginId: PluginId): Boolean = result.await()
      }
      val uninstall = async { model.uninstallAndUpdateUi(plugin.model, controller) }
      try {
        val uninstalling = IdeBundle.message("plugins.configurable.operation.uninstalling.plugin", plugin.model.name)
        waitUntilAssertSucceeds {
          assertThat(status.isVisible).isTrue()
          assertThat(status.text).isEqualTo(uninstalling)
        }
        session.enableSearch("No matching plugin")!!.run()
        waitForPluginIds(content, emptySet())
        assertThat(status.text).isEqualTo(uninstalling)

        result.complete(false)
        uninstall.await()
        waitUntilAssertSucceeds {
          assertThat(status.text).isEqualTo(IdeBundle.message("plugins.configurable.operation.checking.updates"))
        }
        checkingForUpdates.value = false
        waitUntilAssertSucceeds { assertThat(status.isVisible).isFalse() }
      }
      finally {
        uninstall.cancel()
      }
    }
    finally {
      Disposer.dispose(session)
    }
  }

  @Test
  fun `search keeps its maximum with internal controls and shrinks for header actions`(): Unit =
    uiTest {
      val session = createSession(null)
      try {
        val header = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
        val searchComponent = componentsOfType(header, SearchFieldWithExtension::class.java).single()
        updateAllButton(header).apply {
          isVisible = true
          text = "Update All"
        }

        waitForSearchControlCount(searchComponent, 1)
        assertAdaptiveSearchWidth(header, searchComponent)

        session.enableSearch("kotlin")!!.run()
        waitForSearchControlCount(searchComponent, 2)
        assertAdaptiveSearchWidth(header, searchComponent)

        session.enableSearch("")!!.run()
        waitForSearchControlCount(searchComponent, 1)
        assertAdaptiveSearchWidth(header, searchComponent)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `Update All uses the header status for batch progress`(): Unit =
    uiTest {
      val updates = MutableSharedFlow<PluginUpdatesEvent>(replay = 1)
      val checkingForUpdates = MutableStateFlow(false)
      val executor = RecordingUpdateAllExecutor()
      val first = PluginDto("First", PluginId.getId("first"))
      val second = PluginDto("Second", PluginId.getId("second"))
      val disabled = PluginDto("Disabled", PluginId.getId("disabled"))
      val pluginNod = PluginDto("Plugin NOD", PluginId.getId("plugin.nod"))
      val provider = FixedLocalDataProvider(
        UnifiedPluginInventory(
          installedPlugins = listOf(
            inventoryItem("first", "First"),
            inventoryItem("second", "Second"),
            inventoryItem("disabled", "Disabled"),
          ),
          bundledPlugins = emptyList(),
        ),
        enabledStates = mapOf(disabled.pluginId to false),
      )
      val session = createSession(
        searchQuery = null,
        provider = provider,
        pluginUpdates = updates,
        updateAllExecutor = executor,
        updateCheckInProgress = checkingForUpdates,
      )
      try {
        val header = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
        val button = updateAllButton(header)
        val status = header.components.filterIsInstance<JLabel>().single()
        assertThat(button.isVisible).isFalse()

        updates.emit(PluginUpdatesEvent(listOf(first, second), listOf(disabled), listOf(pluginNod)))
        waitForButton(button, "Update All", enabled = true)
        checkingForUpdates.value = true
        waitUntilAssertSucceeds {
          assertThat(status.isVisible).isTrue()
          assertThat(status.text).isEqualTo(IdeBundle.message("plugins.configurable.operation.checking.updates"))
          assertThat(button.isVisible).isFalse()
        }
        checkingForUpdates.value = false
        waitForButton(button, "Update All", enabled = true)
        button.doClick()
        waitUntilAssertSucceeds {
          assertThat(status.isVisible).isTrue()
          assertThat(status.text).isEqualTo(IdeBundle.message("plugins.configurable.operation.updating.plugins", 0, 2))
          assertThat(button.isVisible).isFalse()
          assertThat(componentsOfType(session.getComponent(), ListPluginComponent::class.java)).hasSize(3)
        }
        assertThat(executor.requests.single().updates).containsExactly(first, second)

        updates.emit(PluginUpdatesEvent(listOf(second), emptyList(), emptyList()))
        delay(50.milliseconds)
        assertThat(status.text).isEqualTo(IdeBundle.message("plugins.configurable.operation.updating.plugins", 0, 2))
        executor.callbacks.single().prepared(first.pluginId, restartRequired = false)
        waitUntilAssertSucceeds {
          assertThat(status.text).isEqualTo(IdeBundle.message("plugins.configurable.operation.updating.plugins", 1, 2))
          assertThat(button.isVisible).isFalse()
        }
        executor.callbacks.single().prepared(second.pluginId, restartRequired = false)
        waitForButton(button, "Updated", enabled = false)
        waitUntilAssertSucceeds { assertThat(status.isVisible).isFalse() }
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `Update All excludes prepared and applied individual updates`(): Unit = uiTest {
    val first = PluginDto("First", PluginId.getId("manual.first"))
    val second = PluginDto("Second", PluginId.getId("manual.second"))
    val applied = PluginDto("Applied", PluginId.getId("manual.applied"))
    val candidates = listOf(first, second, applied)
    val updates = flowOf(PluginUpdatesEvent(candidates, emptyList(), emptyList()))
    val provider = FixedLocalDataProvider(
      UnifiedPluginInventory(candidates.map { inventoryItem(it.pluginId.idString, checkNotNull(it.name)) }, emptyList()),
      installationStates = mapOf(applied.pluginId to PluginInstallationState(true, PluginStatus.UPDATED)),
    )
    val executor = RecordingUpdateAllExecutor()
    val session = createSession(null, provider, pluginUpdates = updates, updateAllExecutor = executor)
    try {
      val content = session.getComponent()
      val header = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
      val button = updateAllButton(header)
      val status = header.components.filterIsInstance<JLabel>().single()
      waitForPluginIds(content, candidates.map { it.pluginId.idString }.toSet())
      val model = componentsOfType(content, ListPluginComponent::class.java).first().getModelFacade().getModel()

      suspend fun prepareUpdate(update: PluginDto) {
        val operation = PluginOperationContext.create(update.pluginId, PluginSource.LOCAL, PluginOperationKind.UPDATE)
        model.operationStarted(operation, update)
        waitUntilAssertSucceeds { assertThat(status.isVisible).isTrue() }
        model.operationTargetFinished(operation, PluginSource.LOCAL, PluginOperationTerminalResult.SUCCEEDED)
        model.operationFinished(operation)
        waitUntilAssertSucceeds { assertThat(status.isVisible).isFalse() }
      }

      waitForButton(button, "Update All", enabled = true)
      prepareUpdate(first)
      waitForButton(button, "Update All", enabled = true)
      prepareUpdate(second)
      waitUntilAssertSucceeds { assertThat(button.isVisible).isFalse() }

      session.reset()
      waitForButton(button, "Update All", enabled = true)
      prepareUpdate(first)
      waitForButton(button, "Update All", enabled = true)
      button.doClick()
      assertThat(executor.requests.single().updates).containsExactly(second)
    }
    finally {
      Disposer.dispose(session)
    }
  }

  @Test
  fun `Update All excludes uninstalled plugins with cached updates`(): Unit = uiTest {
    val pendingRemoval = inventoryItem("pending.removal", "Pending Removal").apply { model.isDeleted = true }
    val removed = inventoryItem("removed.plugin", "Removed Plugin")
    val installed = inventoryItem("installed.plugin", "Installed Plugin")
    val plugins = listOf(pendingRemoval, removed, installed)
    val updates = plugins.map { PluginDto(it.model.name, it.model.pluginId) }
    val provider = FixedLocalDataProvider(
      UnifiedPluginInventory(plugins, emptyList()),
      installationStates = mapOf(removed.model.pluginId to PluginInstallationState(false, PluginStatus.UNINSTALLED_WITHOUT_RESTART)),
    )
    val executor = RecordingUpdateAllExecutor()
    val session = createSession(null, provider, pluginUpdates = flowOf(PluginUpdatesEvent(updates, emptyList(), emptyList())),
                                updateAllExecutor = executor)
    try {
      val button = updateAllButton(session.getCenterComponent(Configurable.TopComponentController.EMPTY))
      waitForButton(button, "Update All", enabled = true)
      button.doClick()
      assertThat(executor.requests.single().pluginIds).containsExactly(installed.model.pluginId)
    }
    finally {
      Disposer.dispose(session)
    }
  }

  @Test
  fun `Update All follows session enablement with cached disabled updates`(): Unit =
    uiTest {
      val update = PluginDto("Plugin Update", PluginId.getId("disabled.update.plugin"))
      val enabledStates = hashMapOf(update.pluginId to false)
      val provider = FixedLocalDataProvider(
        inventory = UnifiedPluginInventory(listOf(inventoryItem(update.pluginId.idString, "Installed Plugin")), emptyList()),
        enabledStates = enabledStates,
      )
      val executor = RecordingUpdateAllExecutor()
      val updates = MutableSharedFlow<PluginUpdatesEvent>(replay = 1)
      updates.emit(PluginUpdatesEvent(emptyList(), listOf(update), emptyList()))
      val session = createSession(null, provider, pluginUpdates = updates, updateAllExecutor = executor)
      try {
        val button = updateAllButton(session.getCenterComponent(Configurable.TopComponentController.EMPTY))
        waitForPluginIds(session.getComponent(), setOf(update.pluginId.idString))
        assertThat(button.isVisible).isFalse()

        for (enabled in listOf(true, false, true)) {
          enabledStates[update.pluginId] = enabled
          session.refresh()
          waitUntilAssertSucceeds {
            assertThat(button.isVisible).isEqualTo(enabled)
          }
        }
        button.doClick()

        assertThat(executor.requests.single().updates).containsExactly(update)
        executor.callbacks.single().prepared(update.pluginId, restartRequired = false)
        waitForButton(button, "Updated", enabled = false)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `pending source changes suppress row details and Update All availability`(@TestDisposable disposable: Disposable): Unit =
    uiTest {
      val sources = PluginUpdateSourceServiceImpl()
      ApplicationManager.getApplication().replaceService(PluginUpdateSourceService::class.java, sources, disposable)
      val update = PluginDto("Plugin Update", PluginId.getId("pending.source.plugin"))
      val updates = MutableSharedFlow<PluginUpdatesEvent>(replay = 1)
      updates.emit(PluginUpdatesEvent(listOf(update), emptyList(), emptyList()))
      val provider = FixedLocalDataProvider(
        UnifiedPluginInventory(listOf(inventoryItem(update.pluginId.idString, "Installed Plugin")), emptyList()),
      )
      val session = createSession(null, provider, pluginUpdates = updates)
      try {
        val content = session.getComponent()
        val button = updateAllButton(session.getCenterComponent(Configurable.TopComponentController.EMPTY))
        waitForPluginIds(content, setOf(update.pluginId.idString))
        session.select(listOf(update.pluginId))
        waitForButton(button, "Update All", enabled = true)
        val facade = componentsOfType(content, ListPluginComponent::class.java).single().getModelFacade()
        facade.getModel().waitForSessionInitialization()
        val pluginSession = checkNotNull(PluginManagerSessionService.getInstance().getSession(facade.getModel().sessionId))
        val sourceA = sources.createCustomRepositoryPluginUpdateSourceId("https://example.com/a.xml")
        val sourceB = sources.createCustomRepositoryPluginUpdateSourceId("https://example.com/b.xml")
        pluginSession.pluginUpdateSourceStates[update.pluginId] = PluginUpdateSourceState(sourceA)

        suspend fun assertAvailability(available: Boolean) {
          waitUntilAssertSucceeds {
            val row = componentsOfType(content, ListPluginComponent::class.java).single()
            assertThat(row.myUpdateButton?.isVisible == true).isEqualTo(available)
            assertThat(row.getUpdateActionDescriptors() != null).isEqualTo(available)
            val detailsButtons = componentsOfType(content, UpdateButton::class.java).filter { it !== row.myUpdateButton }
            assertThat(detailsButtons).isNotEmpty()
            assertThat(detailsButtons.any { it.isVisible }).isEqualTo(available)
            assertThat(button.isVisible).isEqualTo(available)
          }
        }

        assertAvailability(true)
        facade.setPendingPluginUpdateSourceInSession(update.pluginId, sourceB)
        assertAvailability(false)
        facade.setPendingPluginUpdateSourceInSession(update.pluginId, sourceA)
        assertAvailability(true)
        facade.setPendingPluginUpdateSourceInSession(update.pluginId, sourceB)
        assertAvailability(false)
        facade.getModel().clear(null)
        assertAvailability(true)

        session.openInstalledTab("/outdated")
        waitForPluginIds(content, setOf(update.pluginId.idString))
        facade.setPendingPluginUpdateSourceInSession(update.pluginId, sourceB)
        waitForPluginIds(content, emptySet())
        val refreshedUpdate = PluginDto("Plugin Update", update.pluginId).apply { version = "2.0" }
        updates.emit(PluginUpdatesEvent(listOf(refreshedUpdate), emptyList(), emptyList()))
        facade.getModel().applyAsync(null)
        waitForPluginIds(content, setOf(update.pluginId.idString))
        waitUntilAssertSucceeds {
          val row = componentsOfType(content, ListPluginComponent::class.java).single()
          assertThat(row.getUpdatePluginDescriptor()?.version).isEqualTo("2.0")
          assertThat(facade.getPendingPluginUpdateSource(update.pluginId)).isEqualTo(sourceB)
        }
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  @RegistryKey(key = "platform.enable.plugin.update.source.feature", value = "true")
  @RegistryKey(key = "platform.limit.plugin.update.source.by.configured.one", value = "true")
  @RegistryKey(key = "platform.disable.plugin.update.sources.ui.and.filtering.for.internal.users", value = "false")
  fun `Apply keeps updates from the previous source hidden`(@TestDisposable disposable: Disposable): Unit =
    uiTest {
      val sources = PluginUpdateSourceServiceImpl()
      ApplicationManager.getApplication().replaceService(PluginUpdateSourceService::class.java, sources, disposable)
      val pluginId = PluginId.getId("applied.source.plugin")
      val repositoryA = "http://127.0.0.1:8765/updatePlugins.xml"
      val repositoryB = "http://127.0.0.1:8766/updatePlugins.xml"
      val sourceA = sources.createCustomRepositoryPluginUpdateSourceId(repositoryA)
      val sourceB = sources.createCustomRepositoryPluginUpdateSourceId(repositoryB)
      val updateA = PluginDto("Plugin Update", pluginId).apply {
        version = "1.1"
        repositoryName = repositoryA
      }
      val updateB = PluginDto("Plugin Update", pluginId).apply {
        version = "2.1"
        repositoryName = repositoryB
      }
      sources.setPluginUpdateSourceId(pluginId, sourceB)
      val updates = MutableSharedFlow<PluginUpdatesEvent>(replay = 1)
      updates.emit(PluginUpdatesEvent(listOf(updateB), emptyList(), emptyList()))
      val provider = FixedLocalDataProvider(
        UnifiedPluginInventory(listOf(inventoryItem(pluginId.idString, "Installed Plugin")), emptyList()),
      )
      val session = createSession(null, provider, pluginUpdates = updates)
      try {
        val content = session.getComponent()
        val button = updateAllButton(session.getCenterComponent(Configurable.TopComponentController.EMPTY))
        waitForPluginIds(content, setOf(pluginId.idString))
        waitForButton(button, "Update All", enabled = true)
        val facade = componentsOfType(content, ListPluginComponent::class.java).single().getModelFacade()
        facade.getModel().waitForSessionInitialization()
        val pluginSession = checkNotNull(PluginManagerSessionService.getInstance().getSession(facade.getModel().sessionId))
        pluginSession.pluginUpdateSourceStates[pluginId] = PluginUpdateSourceState(sourceB)

        for ((source, update) in listOf(sourceA to updateA, sourceB to updateB)) {
          facade.setPendingPluginUpdateSourceInSession(pluginId, source)
          waitUntilAssertSucceeds { assertThat(button.isVisible).isFalse() }
          facade.getModel().applyAsync(null)

          assertThat(sources.getPluginUpdateSourceId(pluginId)).isEqualTo(source)
          assertThat(facade.getModel().updateSourceFilter.filter(updates).first().all).isEmpty()
          waitUntilAssertSucceeds {
            val row = componentsOfType(content, ListPluginComponent::class.java).single()
            assertThat(row.getUpdateActionDescriptors()).isNull()
            assertThat(button.isVisible).isFalse()
          }

          updates.emit(PluginUpdatesEvent(listOf(update), emptyList(), emptyList()))
          waitForButton(button, "Update All", enabled = true)
          waitUntilAssertSucceeds {
            val row = componentsOfType(content, ListPluginComponent::class.java).single()
            assertThat(row.getUpdatePluginDescriptor()?.version).isEqualTo(update.version)
            assertThat(row.getUpdatePluginDescriptor()?.repositoryName).isEqualTo(update.repositoryName)
          }
        }
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `Update All excludes plugins with pending source changes`(): Unit =
    uiTest {
      val changed = PluginDto("Changed Plugin", PluginId.getId("changed.source.plugin"))
      val unchanged = PluginDto("Unchanged Plugin", PluginId.getId("unchanged.source.plugin"))
      val updates = MutableSharedFlow<PluginUpdatesEvent>(replay = 1)
      updates.emit(PluginUpdatesEvent(listOf(changed, unchanged), emptyList(), emptyList()))
      val provider = FixedLocalDataProvider(UnifiedPluginInventory(
        listOf(inventoryItem(changed.pluginId.idString, "Changed Plugin"), inventoryItem(unchanged.pluginId.idString, "Unchanged Plugin")),
        emptyList(),
      ))
      val executor = RecordingUpdateAllExecutor()
      val session = createSession(null, provider, pluginUpdates = updates, updateAllExecutor = executor)
      try {
        val content = session.getComponent()
        val button = updateAllButton(session.getCenterComponent(Configurable.TopComponentController.EMPTY))
        waitForPluginIds(content, setOf(changed.pluginId.idString, unchanged.pluginId.idString))
        val row = componentsOfType(content, ListPluginComponent::class.java).single { it.getPluginModel().pluginId == changed.pluginId }
        val facade = row.getModelFacade()
        val source = PluginUpdateSourceServiceImpl().createCustomRepositoryPluginUpdateSourceId("https://example.com/plugins.xml")
        facade.setPendingPluginUpdateSourceInSession(changed.pluginId, source)
        waitUntilAssertSucceeds {
          assertThat(componentsOfType(content, ListPluginComponent::class.java)
                       .single { it.getPluginModel().pluginId == changed.pluginId }.getUpdateActionDescriptors()).isNull()
        }
        waitForButton(button, "Update All", enabled = true)
        button.doClick()
        waitUntilAssertSucceeds { assertThat(button.isVisible).isFalse() }
        assertThat(executor.requests.single().updates).containsExactly(unchanged)
        executor.callbacks.single().prepared(unchanged.pluginId, restartRequired = false)
        waitForButton(button, "Updated", enabled = false)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `Update All waits for the local plugin inventory`(): Unit =
    uiTest {
      val inventoryReady = CompletableDeferred<Unit>()
      val update = PluginDto("Plugin update", PluginId.getId("plugin.id"))
      val updates = MutableSharedFlow<PluginUpdatesEvent>(replay = 1)
      val provider = FixedLocalDataProvider(
        inventory = UnifiedPluginInventory(
          installedPlugins = listOf(inventoryItem("plugin.id", "Installed plugin")),
          bundledPlugins = emptyList(),
        ),
        enrichmentReadiness = inventoryReady::await,
      )
      val session = createSession(null, provider, pluginUpdates = updates)
      try {
        val button = updateAllButton(session.getCenterComponent(Configurable.TopComponentController.EMPTY))

        updates.emit(PluginUpdatesEvent(listOf(update), emptyList(), emptyList()))
        delay(50.milliseconds)

        assertThat(button.isVisible).isFalse()

        inventoryReady.complete(Unit)
        waitForButton(button, "Update All", enabled = true)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `header Restart applies the session before restart`(@TestDisposable disposable: Disposable) {
    withForcedRespectIsShowingClientProperty {
      checkHeaderRestart(confirmRestart = true, disposable)
    }
  }

  @Test
  fun `declining header Restart keeps the session`(@TestDisposable disposable: Disposable) {
    withForcedRespectIsShowingClientProperty {
      checkHeaderRestart(confirmRestart = false, disposable)
    }
  }

  private fun checkHeaderRestart(
    confirmRestart: Boolean,
    disposable: Disposable,
  ): Unit = timeoutRunBlocking {
    val updates = MutableSharedFlow<PluginUpdatesEvent>(replay = 1)
    val executor = RecordingUpdateAllExecutor()
    val pluginSessionReady = CompletableDeferred<PluginManagerSession>()
    val dialogShown = CompletableDeferred<Unit>()
    val appliedAtRestart = CompletableDeferred<Boolean>()
    val sessions = PluginManagerSessionService.getInstance()
    val application = ApplicationManager.getApplication()
    TestDialogManager.setTestDialog(TestDialog {
      dialogShown.complete(Unit)
      if (confirmRestart) Messages.YES else Messages.NO
    }, disposable)
    val session = withContext(Dispatchers.EDT) {
      createSession(
        searchQuery = null,
        provider = FixedLocalDataProvider(UnifiedPluginInventory(
          installedPlugins = listOf(inventoryItem("dynamic", "Dynamic"), inventoryItem("restart", "Restart")),
          bundledPlugins = emptyList(),
        )),
        pluginUpdates = updates,
        updateAllExecutor = executor,
        sessionInitializationReadiness = { host ->
          host.awaitSessionInitialization()
          pluginSessionReady.complete(checkNotNull(sessions.getSession(host.sessionId)))
        },
      )
    }
    try {
      val pluginSession = pluginSessionReady.await()
      application.addApplicationListener(object : ApplicationListener {
        override fun canRestartApplication(): Boolean {
          appliedAtRestart.complete(pluginSession.isUiDisposedWithApply)
          return false
        }
      }, disposable)
      withContext(Dispatchers.EDT) {
        val header = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
        val button = updateAllButton(header)
        val restart = restartButton(header)
        val dynamicUpdate = PluginDto("Dynamic", PluginId.getId("dynamic"))
        val restartUpdate = PluginDto("Restart", PluginId.getId("restart"))
        updates.emit(PluginUpdatesEvent(listOf(dynamicUpdate, restartUpdate), emptyList(), emptyList()))
        waitForButton(button, "Update All", enabled = true)
        button.doClick()
        waitUntilAssertSucceeds { assertThat(button.isVisible).isFalse() }
        executor.callbacks.single().prepared(dynamicUpdate.pluginId, restartRequired = false)
        executor.callbacks.single().prepared(restartUpdate.pluginId, restartRequired = true)
        waitForButton(restart, "Restart IDE", enabled = true)
        assertThat(button.isVisible).isFalse()
        restart.doClick()
      }
      dialogShown.await()
      if (confirmRestart) {
        assertThat(appliedAtRestart.await()).isTrue()
      }
      assertThat(pluginSession.isUiDisposedWithApply).isEqualTo(confirmRestart)
      assertThat(sessions.getSession(pluginSession.sessionId)).isSameAs(pluginSession)
      assertThat(application.isDisposed).isFalse()
    }
    finally {
      withContext(Dispatchers.EDT) {
        Disposer.dispose(session)
      }
    }
  }

  @Test
  fun `unmodified lifecycle calls and repeated disposal are safe`(): Unit =
    uiTest {
      val session = createSession(null)

      assertThat(session.isModified()).isFalse()
      session.setInstallSource(null)
      session.select(emptyList())
      session.reset()
      session.cancel()
      session.scheduleApply()
      Disposer.dispose(session)
      Disposer.dispose(session)

      assertThat(session.isModified()).isFalse()
    }

  @Test
  fun `session renders and filters installed and bundled rows`(): Unit =
    uiTest {
      val installed = inventoryItem("custom.plugin", "Custom Plugin")
      val bundled = inventoryItem("bundled.plugin", "Bundled Plugin", bundled = true)
      val provider = FixedLocalDataProvider(UnifiedPluginInventory(listOf(installed), listOf(bundled)))
      val session = createSession(null, provider)
      try {
        val content = session.getComponent()
        waitForPluginIds(content, setOf("custom.plugin", "bundled.plugin"))

        session.enableSearch("Bundled")!!.run()

        waitForPluginIds(content, setOf("bundled.plugin"))
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `page replays source state when it first becomes visible`(): Unit =
    uiTest {
      val inventoryEnriched = CompletableDeferred<Unit>()
      val provider = FixedLocalDataProvider(
        UnifiedPluginInventory(
          installedPlugins = listOf(inventoryItem("installed.plugin", "Installed Plugin")),
          bundledPlugins = emptyList(),
        ),
        onEnrich = { inventoryEnriched.complete(Unit) },
      )
      val session = createSession(null, provider, showPage = false)
      try {
        val content = session.getComponent()
        inventoryEnriched.await()
        delay(100.milliseconds)
        assertThat(componentsOfType(content, ListPluginComponent::class.java)).isEmpty()

        showComponent(content)

        waitForPluginIds(content, setOf("installed.plugin"))
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `Installed navigation does not search Marketplace`(): Unit =
    uiTest {
      val provider = FixedLocalDataProvider(
        UnifiedPluginInventory(listOf(inventoryItem("local.plugin", "Local Plugin")), emptyList())
      )
      val marketplaceProvider = FixedMarketplaceDataProvider()
      val session = createSession(null, provider, marketplaceProvider)
      try {
        session.openInstalledTab("Local Plugin")

        waitForPluginIds(session.getComponent(), setOf("local.plugin"))
        assertThat(marketplaceProvider.searchQueries).isEmpty()
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `Installed Settings search does not search Marketplace`(): Unit =
    uiTest {
      val provider = FixedLocalDataProvider(
        UnifiedPluginInventory(listOf(inventoryItem("local.plugin", "Local Plugin")), emptyList())
      )
      val marketplaceProvider = FixedMarketplaceDataProvider()
      val session = createSession(null, provider, marketplaceProvider)
      try {
        session.enableSearch("Local Plugin", ignoreTagMarketplaceTab = true)!!.run()

        waitForPluginIds(session.getComponent(), setOf("local.plugin"))
        assertThat(marketplaceProvider.searchQueries).isEmpty()
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `Installed invalid search includes a plugin after local enrichment`(): Unit =
    uiTest {
      val enrichmentRequested = CompletableDeferred<Unit>()
      val enrichmentReady = CompletableDeferred<Unit>()
      val invalidPlugin = inventoryItem("invalid.plugin", "Invalid Plugin")
      val provider = FixedLocalDataProvider(
        inventory = UnifiedPluginInventory(listOf(invalidPlugin), emptyList()),
        enrichmentReadiness = enrichmentReady::await,
        onEnrichmentRequested = { enrichmentRequested.complete(Unit) },
        errors = mapOf(invalidPlugin.model.pluginId to listOf(HtmlChunk.text("Invalid plugin"))),
      )
      val session = createSession(
        searchQuery = null,
        provider = provider,
        initialNavigation = PluginsPageInitialNavigation("/invalid", PluginsPageInitialNavigationTarget.Installed),
      )
      try {
        enrichmentRequested.await()

        assertThat(searchField(session).text).isEqualTo("/invalid")
        assertThat(componentsOfType(session.getComponent(), ListPluginComponent::class.java)).isEmpty()

        enrichmentReady.complete(Unit)

        waitForPluginIds(session.getComponent(), setOf("invalid.plugin"))
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `plugin source enrichment waits for readiness without blocking the page`(): Unit =
    uiTest {
      val pluginStatesReady = CompletableDeferred<Unit>()
      val sessionInitialized = CompletableDeferred<Unit>()
      val allSourcesAwaitSessionInitialization = CompletableDeferred<Unit>()
      val sessionInitializationRequests = AtomicInteger()
      val inventoryLoaded = CompletableDeferred<Unit>()
      val marketplaceSearchStarted = CompletableDeferred<Unit>()
      val localEnrichmentStarted = CompletableDeferred<Unit>()
      val remoteEnrichmentStarted = CompletableDeferred<Unit>()
      val localPlugin = inventoryItem("local.plugin", "Shared Local Plugin")
      val remotePlugin = PluginDto("Shared Remote Plugin", PluginId.getId("remote.plugin"))
      val localProvider = FixedLocalDataProvider(
        inventory = UnifiedPluginInventory(listOf(localPlugin), emptyList()),
        onInventoryLoaded = { inventoryLoaded.complete(Unit) },
        onEnrich = { localEnrichmentStarted.complete(Unit) },
      )
      val marketplaceProvider = FixedMarketplaceDataProvider(
        searches = mapOf("shared" to listOf(remotePlugin)),
        onSearch = { marketplaceSearchStarted.complete(Unit) },
        onEnrich = { remoteEnrichmentStarted.complete(Unit) },
      )
      val session = createSession(
        searchQuery = null,
        provider = localProvider,
        marketplaceProvider = marketplaceProvider,
        pluginStatesReadiness = pluginStatesReady::await,
        sessionInitializationReadiness = {
          if (sessionInitializationRequests.incrementAndGet() == 2) {
            allSourcesAwaitSessionInitialization.complete(Unit)
          }
          sessionInitialized.await()
        },
      )
      try {
        val content = session.getComponent()
        val header = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
        val searchField = componentsOfType(header, SearchTextField::class.java).single()

        inventoryLoaded.await()
        session.enableSearch("shared")!!.run()
        marketplaceSearchStarted.await()

        assertThat(searchField.text).isEqualTo("shared")
        assertThat(localEnrichmentStarted.isCompleted).isFalse()
        assertThat(remoteEnrichmentStarted.isCompleted).isFalse()

        pluginStatesReady.complete(Unit)
        allSourcesAwaitSessionInitialization.await()

        assertThat(localEnrichmentStarted.isCompleted).isFalse()
        assertThat(remoteEnrichmentStarted.isCompleted).isFalse()

        sessionInitialized.complete(Unit)

        waitForPluginIds(content, setOf("local.plugin", "remote.plugin"))
        assertThat(localEnrichmentStarted.isCompleted).isTrue()
        assertThat(remoteEnrichmentStarted.isCompleted).isTrue()
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `disposing the page cancels enrichment that waits for plugin states`(): Unit =
    uiTest {
      val pluginStatesReady = CompletableDeferred<Unit>()
      val inventoryLoaded = CompletableDeferred<Unit>()
      val enrichmentStarted = CompletableDeferred<Unit>()
      val provider = FixedLocalDataProvider(
        inventory = UnifiedPluginInventory(listOf(inventoryItem("local.plugin", "Local Plugin")), emptyList()),
        onInventoryLoaded = { inventoryLoaded.complete(Unit) },
        onEnrich = { enrichmentStarted.complete(Unit) },
      )
      val session = createSession(null, provider, pluginStatesReadiness = pluginStatesReady::await)

      inventoryLoaded.await()
      Disposer.dispose(session)
      pluginStatesReady.complete(Unit)
      yield()

      assertThat(enrichmentStarted.isCompleted).isFalse()
    }

  @Test
  fun `session replaces Suggested rows with Marketplace search results`(): Unit =
    uiTest {
      val suggested = PluginDto("Suggested Plugin", PluginId.getId("suggested.plugin"))
      val marketplace = PluginDto("Marketplace Plugin", PluginId.getId("marketplace.plugin"))
      val remoteProvider = FixedMarketplaceDataProvider(
        suggested = listOf(suggested),
        searches = mapOf("kotlin" to listOf(marketplace)),
      )
      val session = createSession(null, marketplaceProvider = remoteProvider)
      try {
        val content = session.getComponent()
        waitForPluginIds(content, setOf("suggested.plugin"))

        session.enableSearch("kotlin")!!.run()

        waitForPluginIds(content, setOf("marketplace.plugin"))
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `suggested compatibility query restores Suggested without Marketplace search`(): Unit =
    uiTest {
      val suggested = PluginDto("Suggested Plugin", PluginId.getId("suggested.plugin"))
      val remoteProvider = FixedMarketplaceDataProvider(suggested = listOf(suggested))
      val session = createSession(null, marketplaceProvider = remoteProvider)
      try {
        val center = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
        val searchField = componentsOfType(center, SearchTextField::class.java).single()
        waitForPluginIds(session.getComponent(), setOf("suggested.plugin"))

        session.openMarketplaceTab("/suggested")
        waitForPluginIds(session.getComponent(), setOf("suggested.plugin"))

        assertThat(searchField.text).isEmpty()
        assertThat(remoteProvider.searchQueries).isEmpty()
        assertThat(remoteProvider.suggestedLoadCount).isGreaterThanOrEqualTo(1)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `initial Marketplace navigation skips Suggested loading`(): Unit =
    uiTest {
      val searchStarted = CompletableDeferred<Unit>()
      val marketplaceProvider = FixedMarketplaceDataProvider(
        onSearch = { searchStarted.complete(Unit) },
      )
      val session = createSession(
        searchQuery = null,
        marketplaceProvider = marketplaceProvider,
        initialNavigation = PluginsPageInitialNavigation(
          "Marketplace query",
          PluginsPageInitialNavigationTarget.Marketplace,
        ),
      )
      try {
        searchStarted.await()

        assertThat(searchField(session).text).isEqualTo("Marketplace query")
        assertThat(marketplaceProvider.searchQueries).containsExactly("Marketplace query")
        assertThat(marketplaceProvider.suggestedLoadCount).isZero()
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `Suggested links to the default Marketplace and hides the link for an override`(@TestDisposable disposable: Disposable): Unit =
    uiTest {
      val marketplaceUrl = AtomicReference("$DEFAULT_PLUGINS_HOST/")
      setMarketplaceUrl(disposable, marketplaceUrl::get)

      val suggested = PluginDto("Suggested Plugin", PluginId.getId("suggested.plugin"))
      val session = createSession(null, marketplaceProvider = FixedMarketplaceDataProvider(suggested = listOf(suggested)))
      try {
        val content = session.getComponent()
        val linkText = IdeBundle.message("plugins.configurable.more.on.marketplace")
        waitUntilAssertSucceeds {
          assertThat(componentsOfType(content, ActionLink::class.java).filter { it.text == linkText && it.parent.isVisible }).hasSize(1)
        }

        marketplaceUrl.set("$DEFAULT_PLUGINS_HOST/custom")
        withShowingChanged { content.parent.remove(content) }
        yield()
        showComponent(content)

        waitUntilAssertSucceeds {
          assertThat(componentsOfType(content, ActionLink::class.java)).noneMatch { it.text == linkText && it.parent.isVisible }
        }
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `arrows move between Suggested rows the Marketplace link and the next section`(@TestDisposable disposable: Disposable): Unit =
    uiTest {
      setMarketplaceUrl(disposable) { DEFAULT_PLUGINS_HOST }
      val suggested = PluginDto("Suggested Plugin", PluginId.getId("suggested.plugin"))
      val repositoryPlugin = PluginDto("Repository Plugin", PluginId.getId("repository.plugin"))
      val repository = CustomPluginRepository("repository", PluginSource.LOCAL)
      val session = createSession(
        null,
        marketplaceProvider = FixedMarketplaceDataProvider(suggested = listOf(suggested)),
        repositoryProvider = FixedRepositoryDataProvider(listOf(repository), mapOf(repository.id to listOf(repositoryPlugin))),
      )
      try {
        val content = session.getComponent()
        val suggestedIds = setOf(suggested.pluginId.idString)
        val repositoryIds = setOf(repositoryPlugin.pluginId.idString)
        waitForPluginIds(content, suggestedIds + repositoryIds)

        val linkText = IdeBundle.message("plugins.configurable.more.on.marketplace")
        waitUntilAssertSucceeds {
          assertThat(componentsOfType(content, ActionLink::class.java)).anyMatch { it.text == linkText && it.parent.isVisible }
        }
        val link = componentsOfType(content, ActionLink::class.java).single { it.text == linkText }
        session.select(listOf(suggested.pluginId))
        waitForSelectedPluginIds(content, suggestedIds)

        fun pressArrow(component: Component, keyCode: Int) {
          val event = KeyEvent(component, KeyEvent.KEY_PRESSED, 0, 0, keyCode, KeyEvent.CHAR_UNDEFINED)
          component.keyListeners.forEach { it.keyPressed(event) }
          assertThat(event.isConsumed).isTrue()
        }

        fun row(pluginId: PluginId): ListPluginComponent =
          componentsOfType(content, ListPluginComponent::class.java).single { it.getPluginModel().pluginId == pluginId }

        pressArrow(row(suggested.pluginId), KeyEvent.VK_DOWN)
        waitForSelectedPluginIds(content, emptySet())
        pressArrow(link, KeyEvent.VK_UP)
        waitForSelectedPluginIds(content, suggestedIds)
        pressArrow(row(suggested.pluginId), KeyEvent.VK_DOWN)
        pressArrow(link, KeyEvent.VK_DOWN)
        waitForSelectedPluginIds(content, repositoryIds)
        pressArrow(row(repositoryPlugin.pluginId), KeyEvent.VK_UP)
        waitForSelectedPluginIds(content, emptySet())
        pressArrow(searchField(session).textEditor, KeyEvent.VK_DOWN)
        waitForSelectedPluginIds(content, suggestedIds)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `session shows repository rows with and without a query`(): Unit =
    uiTest {
      val first = CustomPluginRepository("first", PluginSource.LOCAL)
      val second = CustomPluginRepository("second", PluginSource.LOCAL)
      val repositoryProvider = FixedRepositoryDataProvider(
        repositories = listOf(first, second),
        plugins = mapOf(
          first.id to listOf(PluginDto("Alpha Plugin", PluginId.getId("alpha.plugin"))),
          second.id to listOf(PluginDto("Beta Plugin", PluginId.getId("beta.plugin"))),
        ),
      )
      val session = createSession(null, repositoryProvider = repositoryProvider)
      try {
        val content = session.getComponent()
        waitForPluginIds(content, setOf("alpha.plugin", "beta.plugin"))

        session.enableSearch("Beta")!!.run()
        waitForPluginIds(content, setOf("beta.plugin"))

        session.enableSearch("")!!.run()
        waitForPluginIds(content, setOf("alpha.plugin", "beta.plugin"))

        assertThat(repositoryProvider.repositoryLoadCount).isEqualTo(2)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  // @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
  @Test
  fun `custom bundle descriptors load before selection and keep plugin rows available`(@TempDir directory: Path): Unit = uiTest {
    val index = directory.resolve("repo.xml")
    withContext(Dispatchers.IO) {
      index.writeText("""
        <plugin-repository>
          <idea-plugin><id>sample.go</id><name>Go Tools</name><version>1.0</version><download-url>go.zip</download-url></idea-plugin>
          <bundle id="go" name="Go" vendor="Team" version="1.0" download-url="bundle.json">
            <included-plugin id="sample.go"/>
            <included-plugin id="sample.one"/>
            <included-plugin id="sample.two"/>
            <included-plugin id="sample.three"/>
          </bundle>
          <bundle id="sample" name="Sample" vendor="Team" version="1.0" download-url="sample.json"/>
        </plugin-repository>
      """.trimIndent())
      val svg = """
        <svg xmlns="http://www.w3.org/2000/svg" width="32" height="32">
          <rect width="16" height="16" fill="#ff0000"/>
          <rect x="16" width="16" height="16" fill="#00ff00"/>
          <rect y="16" width="16" height="16" fill="#0000ff"/>
          <rect x="16" y="16" width="16" height="16" fill="#ffff00"/>
        </svg>
      """.trimIndent()
      val icon = "data:image/svg+xml;base64,${Base64.getEncoder().encodeToString(svg.toByteArray())}"
      directory.resolve("bundle.json").writeText("""
        {"id":"go","name":"Go Workbench","vendor":"Team","version":"1.0",
         "description":"Go development and debugging.","icon":"$icon",
         "included":["sample.go","sample.one","sample.two","sample.three"]}
      """.trimIndent())
      directory.resolve("sample.json").writeText("""
        {"id":"sample","name":"Sample","vendor":"Team","version":"1.0","description":""}
      """.trimIndent())
    }
    val repository = CustomPluginRepository(index.toUri().toString(), PluginSource.LOCAL)
    val loads = AtomicInteger()
    val dataProvider = object : UnifiedPluginRepositoryDataProvider {
      override suspend fun loadCatalog() = UnifiedPluginRepositoryCatalogResult(listOf(repository))

      override suspend fun loadRepository(repository: CustomPluginRepository): CustomPluginRepositoryLoadResult =
        error("The page must share the combined repository response")

      override suspend fun loadRepositoryContent(repository: CustomPluginRepository): UnifiedPluginRepositoryContent {
        loads.incrementAndGet()
        return loadLocalRepositoryContent(repository)
      }
    }
    val bundled = inventoryItem("sample.one", "Bundled Member", bundled = true)
    val installed = inventoryItem("sample.two", "Installed Member")
    val suggested = PluginDto("Suggested Plugin", PluginId.getId("sample.suggested"))
    val marketplaceMember = PluginDto("Marketplace Member", PluginId.getId("sample.three"))
    val marketplaceLoads = AtomicInteger()
    val session = createSession(
      null,
      provider = FixedLocalDataProvider(UnifiedPluginInventory(listOf(bundled, installed), emptyList())),
      marketplaceProvider = FixedMarketplaceDataProvider(
        suggested = listOf(suggested),
        bundleMembers = listOf(marketplaceMember),
        marketplaceBundleCatalog = {
          marketplaceLoads.incrementAndGet()
          throw java.io.IOException("Marketplace unavailable")
        },
      ),
      repositoryProvider = dataProvider,
      bundleRegistry = PluginBundleRegistry(directory),
    )
    try {
      val content = session.getComponent()
      waitForPluginIds(content, setOf("sample.go", "sample.one", "sample.two", "sample.suggested"))
      waitUntilAssertSucceeds {
        val bundleRow = componentsOfType(content, JToggleButton::class.java)
          .firstOrNull { it.accessibleContext.accessibleName == "Go Workbench, Team, 4 included plugins" }
        assertThat(bundleRow).isNotNull()
        assertThat(checkNotNull(bundleRow).isSelected).isFalse()
        val labels = componentsOfType(bundleRow, JLabel::class.java)
        assertThat(labels.map { it.text }).contains("+1")
      }
      val bundleRow = componentsOfType(content, JToggleButton::class.java)
        .single { it.accessibleContext.accessibleName == "Go Workbench, Team, 4 included plugins" }
      val components = componentsOfType(content, JComponent::class.java)
      fun indexOfPlugin(id: String): Int = components.indexOfFirst {
        it is ListPluginComponent && it.getPluginModel().pluginId.idString == id
      }
      assertThat(components.indexOf(bundleRow)).isBetween(indexOfPlugin("sample.one") + 1, indexOfPlugin("sample.suggested") - 1)
      val pluginRow = components[indexOfPlugin("sample.one")]
      assertThat(bundleRow.preferredSize.height).isEqualTo(pluginRow.preferredSize.height)
      val bundleRows = bundleRow.parent.parent
      bundleRows.setSize(JBUI.scale(300), bundleRows.preferredSize.height)
      fun layoutChildren(container: Container) {
        container.doLayout()
        container.components.filterIsInstance<Container>().forEach(::layoutChildren)
      }
      layoutChildren(bundleRows)
      assertThat(bundleRows.componentCount).isEqualTo(2)
      val first = bundleRows.getComponent(0)
      val second = bundleRows.getComponent(1)
      assertThat(second.y - first.y - first.height).isEqualTo(JBUI.scale(4))
      val bundlePanel = bundleRow.parent as SelectablePanel
      val gradientLabel = componentsOfType(bundlePanel, JLabel::class.java)
        .single { it.icon != null && !SwingUtilities.isDescendingFrom(it, bundleRow) }
      fun assertBundleGradient(alpha: Int) {
        assertThat(gradientLabel.parent.isVisible).isTrue()
        val icon = checkNotNull(gradientLabel.icon)
        val insets = bundlePanel.selectionInsets
        assertThat(icon.iconWidth).isEqualTo(bundlePanel.width - insets.left - insets.right)
        assertThat(icon.iconHeight).isEqualTo(bundlePanel.height - insets.top - insets.bottom)
        val image = BufferedImage(icon.iconWidth, icon.iconHeight, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        try {
          icon.paintIcon(bundlePanel, graphics, 0, 0)
        }
        finally {
          graphics.dispose()
        }
        fun assertColor(x: Int, y: Int, expected: Color) {
          val actual = Color(image.getRGB(x, y), true)
          assertThat(actual.alpha).isCloseTo(alpha, within(2))
          assertThat(actual.red).isCloseTo(expected.red, within(45))
          assertThat(actual.green).isCloseTo(expected.green, within(45))
          assertThat(actual.blue).isCloseTo(expected.blue, within(45))
        }
        val offset = JBUI.scale(4)
        val right = image.width - 1 - offset
        val bottom = image.height - 1 - offset
        assertColor(offset, offset, Color.RED)
        assertColor(right, offset, Color.GREEN)
        assertColor(offset, bottom, Color.BLUE)
        assertColor(right, bottom, Color.YELLOW)
        assertColor(image.width / 2, image.height / 2, Color(128, 128, 64))
      }
      assertBundleGradient(32)
      bundleRows.setSize(JBUI.scale(450), bundleRows.height)
      layoutChildren(bundleRows)
      assertBundleGradient(32)
      val section = bundleRows.parent as JComponent
      assertThat(section.insets.top).isPositive()
      assertThat(componentsOfType(section, JLabel::class.java).map { it.text }).contains("Bundles", "2")
      val vendor = componentsOfType(bundleRow, JLabel::class.java).single { it.text == "Team" }
      assertThat(vendor.height).isEqualTo(vendor.preferredSize.height)

      val contentBorder = bundleRow.border
      fun gainBundleFocus(cause: FocusEvent.Cause) {
        val event = FocusEvent(bundleRow, FocusEvent.FOCUS_GAINED, false, null, cause)
        bundleRow.focusListeners.forEach { it.focusGained(event) }
      }
      gainBundleFocus(FocusEvent.Cause.MOUSE_EVENT)
      assertThat(bundleRow.border).isSameAs(contentBorder)
      val focusLost = FocusEvent(bundleRow, FocusEvent.FOCUS_LOST)
      bundleRow.focusListeners.forEach { it.focusLost(focusLost) }
      gainBundleFocus(FocusEvent.Cause.TRAVERSAL_FORWARD)
      assertThat(bundleRow.border).isNotSameAs(contentBorder)
      bundleRow.model.isRollover = true
      assertBundleGradient(48)
      assertThat(bundlePanel.selectionColor).isNull()
      bundleRow.model.isRollover = false
      assertBundleGradient(32)
      bundleRow.model.isRollover = true
      bundleRow.doClick()
      assertThat(bundleRow.isSelected).isTrue()
      assertThat(bundleRow.border).isSameAs(contentBorder)
      assertBundleGradient(64)
      assertThat(bundlePanel.selectionColor).isNull()
      val description = componentsOfType(content, JTextArea::class.java).single { it.text == "Go development and debugging." }
      assertThat(description.font).isEqualTo(UIUtil.getLabelFont())
      val bundleDetails = SwingUtilities.getAncestorOfClass(JScrollPane::class.java, description) as JScrollPane
      assertThat(bundleDetails.insets).isEqualTo(JBUI.insetsTop(1))
      val installBundle = componentsOfType(bundleDetails, JButton::class.java).single { it.text == "Install Bundle" }
      assertThat(installBundle.isFocusable).isTrue()
      assertThat(installBundle.isRequestFocusEnabled).isFalse()
      assertThat(componentsOfType(bundleDetails, JLabel::class.java).map { it.text }).contains("2 of 4 installed")
      waitUntilAssertSucceeds {
        val memberRows = componentsOfType(content, ListPluginComponent::class.java).filter { it.getPluginModel().pluginId == marketplaceMember.pluginId }
        assertThat(memberRows).hasSize(1)
        assertThat(memberRows.single().myInstallButton?.isEnabled).isTrue()
      }
      assertThat(loads).hasValue(1)
      assertThat(marketplaceLoads).hasValue(1)
      val sampleRow = componentsOfType(content, JToggleButton::class.java)
        .single { it.accessibleContext.accessibleName == "Sample, Team, 0 included plugins" }
      val samplePanel = sampleRow.parent as SelectablePanel
      sampleRow.model.isRollover = true
      assertThat(samplePanel.selectionColor).isEqualTo(ListPluginComponent.HOVER_COLOR)
      sampleRow.doClick()
      assertThat(samplePanel.selectionColor).isEqualTo(UIUtil.getListSelectionBackground(sampleRow.hasFocus()))
    }
    finally {
      Disposer.dispose(session)
    }
  }

  // @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
  @Test
  fun `shows Marketplace bundles alongside configured repository bundles`(
    @TempDir directory: Path,
    @TestDisposable disposable: Disposable,
  ): Unit = uiTest {
    val index = directory.resolve("repo.xml")
    val goDescriptor = directory.resolve("marketplace-go.json")
    val duplicateDescriptor = directory.resolve("marketplace-duplicate.json")
    val rustDescriptor = directory.resolve("marketplace-rust.json")
    val memberId = "sample.marketplace.go"
    withContext(Dispatchers.IO) {
      index.writeText("""
        <plugin-repository>
          <idea-plugin><id>$memberId</id><name>Go from Custom Repository</name><version>1.0</version><download-url>go.zip</download-url></idea-plugin>
          <bundle id="shared" name="Custom Bundle" vendor="Team" version="1.0" download-url="custom.json"/>
          <bundle id="rust" name="Custom Rust" vendor="Team" version="1.0" download-url="custom-rust.json"/>
        </plugin-repository>
      """.trimIndent())
      directory.resolve("custom.json").writeText("""
        {"id":"shared","name":"Custom Bundle","vendor":"Team","version":"1.0","description":""}
      """.trimIndent())
      directory.resolve("custom-rust.json").writeText("""
        {"id":"rust","name":"Custom Rust","vendor":"Team","version":"1.0","description":""}
      """.trimIndent())
      goDescriptor.writeText("""
        {"id":"go","name":"Marketplace Go","vendor":"JetBrains","version":"1.0","description":"Go tools","included":["$memberId"]}
      """.trimIndent())
      duplicateDescriptor.writeText("""
        {"id":"shared","name":"Marketplace Copy","vendor":"JetBrains","version":"1.0","description":""}
      """.trimIndent())
      rustDescriptor.writeText("""
        {"id":"rust","name":"Marketplace Rust","version":"1.0","description":"Rust tools"}
      """.trimIndent())
    }
    val repository = CustomPluginRepository(index.toUri().toString(), PluginSource.LOCAL)
    val repositoryProvider = object : UnifiedPluginRepositoryDataProvider {
      override suspend fun loadCatalog() = UnifiedPluginRepositoryCatalogResult(listOf(repository))
      override suspend fun loadRepository(repository: CustomPluginRepository): CustomPluginRepositoryLoadResult =
        loadLocalRepositoryContent(repository).pluginResult
      override suspend fun loadRepositoryContent(repository: CustomPluginRepository) = loadLocalRepositoryContent(repository)
    }
    val go = BundleSearchResult("go", "Marketplace Go", "1.0", "https://example.com/go.json", listOf(BundlePlugin(memberId)), emptyList())
    val duplicate = BundleSearchResult("shared", "Marketplace Copy", "1.0", "https://example.com/duplicate.json", emptyList(), emptyList())
    val rust = BundleSearchResult("rust", "Marketplace Rust", "1.0", "https://example.com/rust.json", emptyList(), emptyList())
    val rustWarning = CompletableDeferred<Throwable?>()
    val logProcessor = LoggedErrorProcessor.executeWith(object : LoggedErrorProcessor() {
      override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
        if (category == "#${UnifiedPluginBundleSource::class.java.name}" && message == "Cannot load Marketplace bundle 'rust'") {
          rustWarning.complete(t)
          return false
        }
        return true
      }
    })
    Disposer.register(disposable) { logProcessor.finish() }
    val session = createSession(
      null,
      marketplaceProvider = FixedMarketplaceDataProvider(
        bundleMembers = listOf(PluginDto("Go from Marketplace", PluginId.getId(memberId))),
        marketplaceBundleCatalog = {
          listOf(
            PluginBundleRepository.fromMarketplace(rust).copy(descriptorUri = rustDescriptor.toUri()),
            PluginBundleRepository.fromMarketplace(go).copy(descriptorUri = goDescriptor.toUri()),
            PluginBundleRepository.fromMarketplace(duplicate).copy(descriptorUri = duplicateDescriptor.toUri()),
          )
        },
      ),
      repositoryProvider = repositoryProvider,
      bundleRegistry = PluginBundleRegistry(directory),
    )
    try {
      val content = session.getComponent()
      fun rows() = componentsOfType(content, JToggleButton::class.java)
      fun row(prefix: String) = rows().firstOrNull { it.accessibleContext.accessibleName?.startsWith(prefix) == true }
      assertThat(rustWarning.await()).hasRootCauseMessage("Missing bundle field 'vendor'")
      waitUntilAssertSucceeds {
        val names = rows().mapNotNull { it.accessibleContext.accessibleName?.substringBefore(',') }
        assertThat(names).containsSubsequence("Marketplace Go", "Marketplace Copy", "Custom Rust")
        assertThat(names).doesNotContain("Marketplace Rust", "Custom Bundle")
      }
      checkNotNull(row("Custom Rust, Team")).doClick()
      val sourceLabel = componentsOfType(content, JLabel::class.java).single { it.toolTipText == repository.id && it.text.startsWith("From ") }
      assertThat(sourceLabel.isVisible).isTrue()
      checkNotNull(row("Marketplace Go, JetBrains")).doClick()
      assertThat(sourceLabel.isVisible).isFalse()
      session.enableSearch("Marketplace Go")!!.run()
      waitUntilAssertSucceeds {
        assertThat(row("Marketplace Go, JetBrains")).isNotNull()
        assertThat(row("Custom Rust, Team")).isNull()
      }
      checkNotNull(row("Marketplace Go, JetBrains")).doClick()
      waitUntilAssertSucceeds {
        assertThat(componentsOfType(content, ListPluginComponent::class.java).map { it.getPluginModel().name })
          .contains("Go from Marketplace")
      }
    }
    finally {
      Disposer.dispose(session)
    }
  }

  // @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
  @Test
  fun `installed bundles prefer their saved source for recommended plugins`(@TempDir directory: Path): Unit = uiTest {
    val pluginId = PluginId.getId("test.bundle.saved.source")
    val marketplaceBundleId = PluginBundleId("saved-marketplace")
    val customBundleId = PluginBundleId("saved-custom")
    val preferredRepository = CustomPluginRepository("https://example.com/preferred.xml", PluginSource.LOCAL)
    val otherRepository = CustomPluginRepository("https://example.com/other.xml", PluginSource.LOCAL)
    val marketplaceMember = PluginDto("Marketplace Member", pluginId).apply { isFromMarketplace = true }
    val customMember = PluginDto("Preferred Custom Member", pluginId).apply { repositoryName = preferredRepository.id }
    val otherMember = PluginDto("Other Custom Member", pluginId).apply { repositoryName = otherRepository.id }
    val registry = PluginBundleRegistry(directory)
    val bundles = listOf(marketplaceBundleId to marketplaceMember, customBundleId to customMember)
    withContext(Dispatchers.IO) {
      for ((id, _) in bundles) {
        val descriptor = """
          {"id":"${id.value}","name":"${id.value}","vendor":"Team","version":"1.0",
           "description":"","recommended":["${pluginId.idString}"]}
        """.trimIndent()
        assertThat(registry.registerIfAbsent(PluginBundleDescriptorFile.read(descriptor.byteInputStream()))).isTrue()
      }
    }
    val sources = service<PluginBundleUpdateSources>()
    sources[marketplaceBundleId] = null
    sources[customBundleId] = preferredRepository.id
    val session = createSession(
      null,
      marketplaceProvider = FixedMarketplaceDataProvider(bundleMembers = listOf(marketplaceMember)),
      repositoryProvider = FixedRepositoryDataProvider(
        repositories = listOf(otherRepository, preferredRepository),
        plugins = mapOf(otherRepository.id to listOf(otherMember), preferredRepository.id to listOf(customMember)),
      ),
      bundleRegistry = registry,
    )
    try {
      val content = session.getComponent()
      waitForPluginIds(content, setOf(pluginId.idString))
      for ((id, member) in bundles) {
        fun bundleRow() = componentsOfType(content, JToggleButton::class.java)
          .singleOrNull { it.accessibleContext.accessibleName?.startsWith("${id.value},") == true }
        waitUntilAssertSucceeds { assertThat(bundleRow()).isNotNull() }
        checkNotNull(bundleRow()).doClick()
        val details = componentsOfType(content, JScrollPane::class.java)
          .single { it.accessibleContext.accessibleName == "${id.value} bundle" }
        waitUntilAssertSucceeds {
          val row = componentsOfType(details, ListPluginComponent::class.java).singleOrNull()
          assertThat(row?.getPluginModel()?.name).isEqualTo(member.name)
          assertThat(row?.getPluginModel()?.repositoryName).isEqualTo(member.repositoryName)
          assertThat(row?.myInstallButton?.isEnabled).isTrue()
        }
      }
    }
    finally {
      Disposer.dispose(session)
      sources.remove(marketplaceBundleId)
      sources.remove(customBundleId)
    }
  }

  // @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
  @Test
  fun `bundle members open plugin details in the same pane and return to the list`(
    @TempDir directory: Path,
    @TestDisposable disposable: Disposable,
  ): Unit = uiTest {
    val included = inventoryItem("sample.included", "Included Plugin", version = "1.0")
    val recommended = inventoryItem("sample.recommended", "Recommended Plugin", version = "1.0")
    val registry = PluginBundleRegistry(directory)
    withContext(Dispatchers.IO) {
      val descriptor = """
        {"id":"navigation","name":"Navigation","vendor":"Team","version":"1.0",
         "description":"A bundle with included and recommended plugins.",
         "included":["sample.included"],"recommended":["sample.recommended"]}
      """.trimIndent()
      assertThat(registry.registerIfAbsent(PluginBundleDescriptorFile.read(descriptor.byteInputStream()))).isTrue()
    }
    val focusManager = RecordingIdeFocusManager(IdeFocusManager.getGlobalInstance())
    ApplicationManager.getApplication().replaceService(IdeFocusManager::class.java, focusManager, disposable)
    val session = createSession(
      null,
      provider = FixedLocalDataProvider(UnifiedPluginInventory(listOf(included, recommended), emptyList())),
      bundleRegistry = registry,
    )
    try {
      val content = session.getComponent()
      waitForPluginIds(content, setOf(included.model.pluginId.idString, recommended.model.pluginId.idString))
      val regularRows = componentsOfType(content, ListPluginComponent::class.java).associateBy { it.getPluginModel().pluginId }
      fun navigationBundle() = componentsOfType(content, JToggleButton::class.java)
        .singleOrNull { it.accessibleContext.accessibleName?.startsWith("Navigation, Team") == true }
      waitUntilAssertSucceeds { assertThat(navigationBundle()).isNotNull() }
      val bundleRow = checkNotNull(navigationBundle())
      bundleRow.doClick()
      val overview = componentsOfType(content, JScrollPane::class.java).single { it.accessibleContext.accessibleName == "Navigation bundle" }
      fun memberRow(id: PluginId) = componentsOfType(overview, ListPluginComponent::class.java).single { it.getPluginModel().pluginId == id }
      val includedRow = memberRow(included.model.pluginId)
      val recommendedRow = memberRow(recommended.model.pluginId)
      for (member in listOf(includedRow, recommendedRow)) {
        val regular = regularRows.getValue(member.getPluginModel().pluginId)
        assertThat(member.selectionInsets).isEqualTo(JBUI.emptyInsets())
        assertThat(member.insets.left).isCloseTo(regular.insets.left - regular.selectionInsets.left, within(1))
        assertThat(member.insets.right).isCloseTo(regular.insets.right - regular.selectionInsets.right, within(1))
      }
      val cards = overview.parent
      cards.setSize(JBUI.scale(450), JBUI.scale(160))
      cards.doLayout()
      overview.doLayout()
      overview.viewport.doLayout()

      fun backLink() = componentsOfType(cards, ActionLink::class.java).single { it.text == "Back to Navigation bundle" }
      suspend fun assertPluginDetails(id: PluginId) {
        waitUntilAssertSucceeds {
          assertThat(overview.isVisible).isFalse()
          assertThat(bundleRow.isSelected).isTrue()
          val details = componentsOfType(cards, PluginDetailsPageComponent::class.java).single { it.isVisible }
          assertThat(details.descriptorForActions?.pluginId).isEqualTo(id)
        }
      }

      val press = MouseEvent(includedRow, MouseEvent.MOUSE_PRESSED, 0, 0, 0, 0, 1, false, MouseEvent.BUTTON1)
      includedRow.mouseListeners.forEach { it.mousePressed(press) }
      val click = MouseEvent(includedRow, MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, 1, false, MouseEvent.BUTTON1)
      includedRow.mouseListeners.forEach { it.mouseClicked(click) }
      assertThat(includedRow.getSelection()).isEqualTo(SelectionType.SELECTION)
      assertThat(overview.isVisible).isTrue()

      fun detailsButton(row: ListPluginComponent) = componentsOfType(row, ActionButton::class.java).single()
      val includedDetails = detailsButton(includedRow)
      assertThat(includedDetails.isFocusable).isTrue()
      assertThat(includedDetails.isOpaque).isFalse()
      assertThat(includedDetails.accessibleContext.accessibleName).isEqualTo("View details for Included Plugin")
      val recommendedDetails = detailsButton(recommendedRow)
      assertThat(recommendedDetails.accessibleContext.accessibleName).isEqualTo("View details for Recommended Plugin")
      val buttonSize = includedDetails.preferredSize
      val idleBorder = includedDetails.border
      assertThat(includedDetails.presentation.icon).isSameAs(EmptyIcon.ICON_16)
      val hover = HoverListener.getAll(includedRow).single()
      hover.mouseEntered(includedRow, 1, 1)
      assertThat(includedDetails.presentation.icon).isSameAs(AllIcons.Actions.Show)
      assertThat(includedDetails.preferredSize).isEqualTo(buttonSize)
      assertThat(recommendedDetails.presentation.icon).isSameAs(EmptyIcon.ICON_16)
      hover.mouseExited(includedRow)
      assertThat(includedDetails.presentation.icon).isSameAs(EmptyIcon.ICON_16)
      val gained = FocusEvent(includedDetails, FocusEvent.FOCUS_GAINED, false, null, FocusEvent.Cause.TRAVERSAL_FORWARD)
      includedDetails.focusListeners.forEach { it.focusGained(gained) }
      assertThat(includedDetails.presentation.icon).isSameAs(AllIcons.Actions.Show)
      assertThat(includedDetails.border).isNotSameAs(idleBorder)
      val lost = FocusEvent(includedDetails, FocusEvent.FOCUS_LOST)
      includedDetails.focusListeners.forEach { it.focusLost(lost) }
      assertThat(includedDetails.presentation.icon).isSameAs(EmptyIcon.ICON_16)
      assertThat(includedDetails.border).isSameAs(idleBorder)

      hover.mouseEntered(includedRow, 1, 1)
      includedDetails.size = buttonSize
      includedDetails.dispatchEvent(MouseEvent(includedDetails, MouseEvent.MOUSE_ENTERED, 0, 0, 1, 1, 0, false))
      val buttonImage = BufferedImage(buttonSize.width, buttonSize.height, BufferedImage.TYPE_INT_ARGB)
      val buttonGraphics = buttonImage.createGraphics()
      try {
        includedDetails.paint(buttonGraphics)
      }
      finally {
        buttonGraphics.dispose()
      }
      val fillAlpha = Color(buttonImage.getRGB(buttonSize.width / 2, JBUI.scale(2)), true).alpha
      assertThat(fillAlpha).isPositive()
      assertThat(Color(buttonImage.getRGB(0, 0), true).alpha).isLessThan(fillAlpha)
      overview.viewport.viewPosition = Point(0, JBUI.scale(28))
      val position = overview.viewport.viewPosition
      assertThat(position.y).isPositive()
      includedDetails.dispatchEvent(MouseEvent(includedDetails, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK,
                                               1, 1, 1, false, MouseEvent.BUTTON1))
      includedDetails.dispatchEvent(MouseEvent(includedDetails, MouseEvent.MOUSE_RELEASED, 0, 0, 1, 1, 1, false, MouseEvent.BUTTON1))
      assertThat(backLink().isFocusable).isTrue()
      assertThat(focusManager.requestedComponents.last()).isSameAs(bundleRow)
      assertPluginDetails(included.model.pluginId)
      backLink().doClick()
      assertThat(overview.isVisible).isTrue()
      assertThat(overview.viewport.viewPosition).isEqualTo(position)
      assertThat(focusManager.requestedComponents.last()).isSameAs(includedRow)

      val space = KeyEvent(recommendedDetails, KeyEvent.KEY_RELEASED, 0, 0, KeyEvent.VK_SPACE, ' ')
      recommendedDetails.keyListeners.forEach { it.keyReleased(space) }
      assertPluginDetails(recommended.model.pluginId)
      assertThat(focusManager.requestedComponents.last()).isSameAs(backLink())
      backLink().doClick()
      assertThat(overview.isVisible).isTrue()
      assertThat(focusManager.requestedComponents.last()).isSameAs(recommendedRow)

      val enter = KeyEvent(recommendedRow, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, KeyEvent.CHAR_UNDEFINED)
      recommendedRow.keyListeners.forEach { it.keyPressed(enter) }
      assertThat(enter.isConsumed).isTrue()
      assertPluginDetails(recommended.model.pluginId)
      assertThat(focusManager.requestedComponents.last()).isSameAs(backLink())
      bundleRow.doClick()
      assertThat(bundleRow.isSelected).isTrue()
      assertThat(overview.isVisible).isTrue()
      assertThat(focusManager.requestedComponents.last()).isSameAs(recommendedRow)
    }
    finally {
      Disposer.dispose(session)
    }
  }

  // @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
  @Test
  fun `bundle members show completed installs from different sources before Apply`(@TempDir directory: Path): Unit = uiTest {
    val customId = PluginId.getId("test.bundle.mixed.custom")
    val marketplaceId = PluginId.getId("test.bundle.mixed.marketplace")
    val descriptor = directory.resolve("mixed.json")
    withContext(Dispatchers.IO) {
      descriptor.writeText("""
        {"id":"mixed","name":"Mixed Sources","vendor":"JetBrains","version":"1.0",
         "description":"","included":["${customId.idString}","${marketplaceId.idString}"]}
      """.trimIndent())
    }
    val catalogEntry = PluginBundleRepositoryEntry(
      id = PluginBundleId("mixed"),
      name = "Mixed Sources",
      vendor = null,
      version = "1.0",
      buildRange = null,
      included = listOf(customId, marketplaceId),
      recommended = emptyList(),
      replaces = null,
      repositoryUrl = null,
      descriptorUri = descriptor.toUri(),
    )
    val repository = CustomPluginRepository("https://example.com/plugins.xml", PluginSource.LOCAL)
    val customMember = PluginDto("Custom Member", customId).apply { repositoryName = repository.id }
    val marketplaceMember = PluginDto("Marketplace Member", marketplaceId).apply { isFromMarketplace = true }
    val marketplaceInstall = PluginDto("Marketplace Member", marketplaceId).apply {
      isFromMarketplace = true
      detailsLoaded = true
    }
    val session = createSession(
      null,
      marketplaceProvider = FixedMarketplaceDataProvider(
        bundleMembers = listOf(marketplaceMember),
        marketplaceBundleCatalog = { listOf(catalogEntry) },
      ),
      repositoryProvider = FixedRepositoryDataProvider(listOf(repository), mapOf(repository.id to listOf(customMember))),
      bundleRegistry = PluginBundleRegistry(directory),
    )
    try {
      val content = session.getComponent()
      fun bundleRow() = componentsOfType(content, JToggleButton::class.java)
        .singleOrNull { it.accessibleContext.accessibleName == "Mixed Sources, JetBrains, 2 included plugins" }
      waitUntilAssertSucceeds { assertThat(bundleRow()).isNotNull() }
      checkNotNull(bundleRow()).doClick()
      val details = componentsOfType(content, JScrollPane::class.java)
        .single { it.accessibleContext.accessibleName == "Mixed Sources bundle" }
      fun memberRows() = componentsOfType(details, ListPluginComponent::class.java)
      waitUntilAssertSucceeds {
        val rows = memberRows()
        assertThat(rows.map { it.getPluginModel() }).containsExactly(customMember, marketplaceMember)
        rows.forEach { assertThat(it.myInstallButton?.isEnabled).isTrue() }
      }
      val model = memberRows().first().getModelFacade().getModel()
      for (plugin in listOf(customMember, marketplaceInstall)) {
        val operation = PluginOperationContext.create(plugin.pluginId, PluginSource.LOCAL, PluginOperationKind.INSTALL)
        model.operationStarted(operation, plugin)
        waitUntilAssertSucceeds {
          val row = memberRows().single { it.getPluginModel().pluginId == plugin.pluginId }
          assertThat(row.underProgress()).isTrue()
        }
        model.operationTargetFinished(operation, PluginSource.LOCAL, PluginOperationTerminalResult.SUCCEEDED)
        model.operationFinished(operation)
      }
      waitUntilAssertSucceeds {
        val rows = memberRows()
        assertThat(rows.map { it.getPluginModel() }).containsExactly(customMember, marketplaceMember)
        for (row in rows) {
          val button = checkNotNull(row.myInstallButton)
          assertThat(button.text).isEqualTo(IdeBundle.message("plugin.status.installed"))
          assertThat(button.isEnabled).isFalse()
          assertThat(button.isVisible).isTrue()
        }
      }
    }
    finally {
      Disposer.dispose(session)
    }
  }

  // @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
  @Test
  fun `bundle starts plugin install and uninstall before Apply`(@TempDir directory: Path, @TestDisposable disposable: Disposable): Unit =
    uiTest {
      val pluginId = PluginId.getId("test.bundle.lifecycle.member")
      val bundleId = PluginBundleId("first-install")
      TestDialogManager.setTestDialog(TestDialog.OK, disposable)
      val sources = service<PluginBundleUpdateSources>()
      val session = createBundleInstallSession(directory, bundleId, pluginId)
      val content = session.getComponent()
      val installedFile = directory.resolve("plugin-bundles/first-install.json")
      fun bundleAction(text: String): JButton? = componentsOfType(content, JButton::class.java).firstOrNull { it.text == text }
      try {
        selectLifecycleBundle(content)
        val install = checkNotNull(bundleAction("Install Bundle"))
        install.doClick()
        waitUntilAssertSucceeds {
          assertThat(InstalledPluginsState.getInstance().wasInstalledWithoutRestart(pluginId)).isTrue()
          assertThat(componentsOfType(content, JLabel::class.java).any { it.text == "Apply to finish installing." }).isTrue()
          assertThat(session.isModified()).isTrue()
          assertThat(PluginManagerCore.isPluginInstalled(pluginId)).isFalse()
          assertThat(installedFile).doesNotExist()
        }
        session.apply()
        waitUntilAssertSucceeds {
          assertThat(installedFile).exists()
          assertThat(PluginManagerCore.isPluginInstalled(pluginId)).isTrue()
          assertThat(sources[bundleId]?.repositoryUrl).isEqualTo(directory.resolve("repo.xml").toUri().toString())
          assertThat(bundleAction("Uninstall Bundle")?.isEnabled).isTrue()
          assertThat(componentsOfType(content, JLabel::class.java).any {
            it.isVisible && it.toolTipText == sources[bundleId]?.repositoryUrl && it.text.startsWith("From ")
          }).isTrue()
        }
        withContext(Dispatchers.IO) {
          assertThat(installedFile.readText()).isEqualTo(directory.resolve("bundle.json").readText())
        }

        checkNotNull(bundleAction("Uninstall Bundle")).doClick()
        waitUntilAssertSucceeds(timeout = 4.seconds) {
          assertThat(session.isModified()).isTrue()
          assertThat(componentsOfType(content, JLabel::class.java).any { it.text == "Apply to uninstall." }).isTrue()
          assertThat(InstalledPluginsState.getInstance().wasUninstalledWithoutRestart(pluginId)).isTrue()
          val details = componentsOfType(content, JScrollPane::class.java)
            .first { it.accessibleContext.accessibleName == "Lifecycle bundle" }
          assertThat(componentsOfType(details, JButton::class.java).filterNot { it.isEnabled }.map { it.text })
            .contains("Uninstalled")
          assertThat(installedFile).exists()
          assertThat(PluginManagerCore.isPluginInstalled(pluginId)).isTrue()
        }
        session.apply()
        waitUntilAssertSucceeds {
          assertThat(installedFile).doesNotExist()
          assertThat(sources[bundleId]).isNull()
          assertThat(bundleAction("Install Bundle")?.isEnabled).isTrue()
          assertThat(PluginManagerCore.isPluginInstalled(pluginId)).isFalse()
        }
      }
      finally {
        Disposer.dispose(session)
        sources.remove(bundleId)
        PluginManagerCore.getPluginSet().findInstalledPlugin(pluginId)?.let(PluginInstaller::uninstallDynamicPlugin)
      }
    }

  // @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
  @Test
  fun `Restart IDE saves the bundle after applying its member install`(@TempDir directory: Path, @TestDisposable disposable: Disposable): Unit =
    uiTest {
      val pluginId = PluginId.getId("test.bundle.restart.member")
      val bundleId = PluginBundleId("restart-install")
      val installedFile = directory.resolve("plugin-bundles/restart-install.json")
      val sources = service<PluginBundleUpdateSources>()
      val savedAtRestart = CompletableDeferred<Boolean>()
      TestDialogManager.setTestDialog(TestDialog { Messages.YES }, disposable)
      ApplicationManager.getApplication().addApplicationListener(object : ApplicationListener {
        override fun canRestartApplication(): Boolean {
          savedAtRestart.complete(installedFile.exists() && sources[bundleId]?.repositoryUrl == directory.resolve("repo.xml").toUri().toString())
          return false
        }
      }, disposable)
      val session = createBundleInstallSession(directory, bundleId, pluginId)
      try {
        val content = session.getComponent()
        val restart = restartButton(session.getCenterComponent(Configurable.TopComponentController.EMPTY))
        selectLifecycleBundle(content)
        componentsOfType(content, JButton::class.java).single { it.text == "Install Bundle" }.doClick()
        waitUntilAssertSucceeds {
          assertThat(componentsOfType(content, JLabel::class.java).any { it.text == "Apply to finish installing." }).isTrue()
        }
        assertThat(installedFile).doesNotExist()

        val member = componentsOfType(content, JScrollPane::class.java).single { it.accessibleContext.accessibleName == "Lifecycle bundle" }
        val model = componentsOfType(member, ListPluginComponent::class.java).single().getModelFacade().getModel()
        val restartPlugin = PluginDto("Plugin Requiring Restart", PluginId.getId("test.bundle.restart.other"))
        val operation = PluginOperationContext.create(restartPlugin.pluginId, PluginSource.LOCAL, PluginOperationKind.INSTALL)
        model.operationStarted(operation, restartPlugin)
        model.operationTargetFinished(operation, PluginSource.LOCAL, PluginOperationTerminalResult.SUCCEEDED, restartRequired = true)
        model.operationFinished(operation)
        waitForButton(restart, "Restart IDE", enabled = true)
        restart.doClick()

        assertThat(savedAtRestart.await()).isTrue()
        assertThat(PluginManagerCore.isPluginInstalled(pluginId)).isTrue()
      }
      finally {
        Disposer.dispose(session)
        sources.remove(bundleId)
        PluginManagerCore.getPluginSet().findInstalledPlugin(pluginId)?.let(PluginInstaller::uninstallDynamicPlugin)
      }
    }

  private suspend fun createBundleInstallSession(directory: Path, bundleId: PluginBundleId, pluginId: PluginId): UnifiedPluginsPageSession {
    val index = directory.resolve("repo.xml")
    withContext(Dispatchers.IO) {
      index.writeText("""
        <plugin-repository>
          <idea-plugin>
            <id>${pluginId.idString}</id><name>Bundle Lifecycle Member</name><version>1.0</version>
            <vendor>JetBrains</vendor><download-url>member.zip</download-url>
          </idea-plugin>
          <bundle id="${bundleId.value}" name="Lifecycle" vendor="JetBrains"
                  version="1.0" download-url="bundle.json"><included-plugin id="${pluginId.idString}"/></bundle>
        </plugin-repository>
      """.trimIndent())
      directory.resolve("bundle.json").writeText("""
        {"id":"${bundleId.value}","name":"Lifecycle","vendor":"JetBrains","version":"1.0",
         "description":"A fixture for the bundle lifecycle.","included":["${pluginId.idString}"]}
      """.trimIndent())
      plugin(pluginId.idString) {
        name = "Bundle Lifecycle Member"
        vendor = "JetBrains"
        version = "1.0"
        depends("com.intellij.modules.platform")
      }.buildZip(directory.resolve("member.zip"))
    }
    val repository = CustomPluginRepository(index.toUri().toString(), PluginSource.LOCAL)
    val provider = object : UnifiedPluginRepositoryDataProvider by DefaultUnifiedPluginRepositoryDataProvider(loadBundles = true) {
      override suspend fun loadCatalog() = UnifiedPluginRepositoryCatalogResult(listOf(repository))
    }
    return UnifiedPluginsPageSession(
      initialNavigation = null,
      openSource = PluginManagerOpenSourceEnum.OTHER,
      repositoryDataProviderFactory = { provider },
      marketplaceDataProviderFactory = { _, _ -> FixedMarketplaceDataProvider() },
      pluginUpdates = emptyFlow(),
      updateCheckInProgress = flowOf(false),
      recalculatePluginUpdates = {},
      customizer = null,
      internalGroupLoader = { null },
      bundleRegistry = PluginBundleRegistry(directory),
      bundleActionsAvailable = { true },
    ).also { showComponent(it.getComponent()) }
  }

  private suspend fun selectLifecycleBundle(content: JComponent) {
    waitUntilAssertSucceeds {
      val row = componentsOfType(content, JToggleButton::class.java)
        .singleOrNull { it.accessibleContext.accessibleName == "Lifecycle, JetBrains, 1 included plugin" }
      assertThat(row).isNotNull()
      checkNotNull(row).doClick()
    }
  }

  // @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
  @Test
  fun `refresh retries the Marketplace bundle catalog and failed descriptors`(
    @TempDir directory: Path,
    @TestDisposable disposable: Disposable,
  ): Unit = uiTest {
    fun catalogEntry(id: String, name: String): PluginBundleRepositoryEntry {
      val result = BundleSearchResult(id, name, "1.0", "https://example.com/$id.json", emptyList(), emptyList())
      return PluginBundleRepository.fromMarketplace(result).copy(descriptorUri = directory.resolve("$id.json").toUri())
    }
    suspend fun writeDescriptor(entry: PluginBundleRepositoryEntry) {
      withContext(Dispatchers.IO) {
        Path.of(entry.descriptorUri).writeText("""
          {"id":"${entry.id.value}","name":"${entry.name}","vendor":"Team","version":"1.0","description":""}
        """.trimIndent())
      }
    }

    val ready = catalogEntry("ready", "Ready Bundle")
    val unavailable = catalogEntry("unavailable", "Unavailable Bundle")
    writeDescriptor(ready)
    val initialRequest = CompletableDeferred<Unit>()
    val descriptorFailed = CompletableDeferred<Unit>()
    val attempts = AtomicInteger()
    val logProcessor = LoggedErrorProcessor.executeWith(object : LoggedErrorProcessor() {
      override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
        if (category == "#${UnifiedPluginBundleSource::class.java.name}" && message == "Cannot load Marketplace bundle 'unavailable'") {
          descriptorFailed.complete(Unit)
          return false
        }
        return true
      }
    })
    Disposer.register(disposable) { logProcessor.finish() }
    val session = createSession(
      null,
      marketplaceProvider = FixedMarketplaceDataProvider(marketplaceBundleCatalog = {
        when (attempts.incrementAndGet()) {
          1 -> {
            initialRequest.complete(Unit)
            throw java.io.IOException("Marketplace unavailable")
          }
          2 -> listOf(ready, unavailable)
          else -> throw java.io.IOException("Marketplace unavailable again")
        }
      }),
      bundleRegistry = PluginBundleRegistry(directory),
    )
    try {
      val content = session.getComponent()
      fun bundleRows() = componentsOfType(content, JToggleButton::class.java)
        .mapNotNull { it.accessibleContext.accessibleName?.substringBefore(',') }

      initialRequest.await()
      session.refresh()
      waitUntilAssertSucceeds { assertThat(bundleRows()).contains("Ready Bundle") }
      descriptorFailed.await()
      assertThat(bundleRows()).doesNotContain("Unavailable Bundle")

      writeDescriptor(unavailable)
      session.refresh()
      waitUntilAssertSucceeds { assertThat(bundleRows()).contains("Ready Bundle", "Unavailable Bundle") }
      assertThat(attempts).hasValue(3)
    }
    finally {
      Disposer.dispose(session)
    }
  }

  @Test
  fun `page refresh recalculates plugin updates`(): Unit =
    uiTest {
      val updateRecalculationCount = AtomicInteger()
      val session = createSession(null, recalculatePluginUpdates = updateRecalculationCount::incrementAndGet)
      try {
        session.refresh()

        assertThat(updateRecalculationCount).hasValue(1)
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `programmatic selection accumulates plugins from separately published sources`(): Unit =
    uiTest {
      val first = CustomPluginRepository("first", PluginSource.LOCAL)
      val second = CustomPluginRepository("second", PluginSource.LOCAL)
      val firstResult = CompletableDeferred<List<PluginUiModel>>()
      val secondResult = CompletableDeferred<List<PluginUiModel>>()
      val firstPlugin = PluginDto("First Plugin", PluginId.getId("first.plugin"))
      val secondPlugin = PluginDto("Second Plugin", PluginId.getId("second.plugin"))
      val repositoryProvider = DeferredRepositoryDataProvider(
        repositories = listOf(first, second),
        results = mapOf(first.id to firstResult, second.id to secondResult),
      )
      val session = createSession(null, repositoryProvider = repositoryProvider)
      try {
        val content = session.getComponent()
        session.enableSearch("Plugin")!!.run()
        session.select(listOf(firstPlugin.pluginId, secondPlugin.pluginId))

        firstResult.complete(listOf(firstPlugin))
        waitForPluginIds(content, setOf("first.plugin"))
        waitForSelectedPluginIds(content, setOf("first.plugin"))

        secondResult.complete(listOf(secondPlugin))
        waitForPluginIds(content, setOf("first.plugin", "second.plugin"))
        waitForSelectedPluginIds(content, setOf("first.plugin", "second.plugin"))
      }
      finally {
        Disposer.dispose(session)
      }
    }

  @Test
  fun `programmatic selection waits for the Internal descriptor`() =
    uiTest {
      val internalGroup = CompletableDeferred<UnifiedPluginInternalGroup?>()
      val localPlugin = inventoryItem("local.plugin", "Local Plugin")
      val internalPlugin = PluginDto("Internal Plugin", PluginId.getId("internal.plugin"))
      val session = createSession(
        searchQuery = null,
        provider = FixedLocalDataProvider(UnifiedPluginInventory(listOf(localPlugin), emptyList())),
        internalGroupLoader = { internalGroup.await() },
        internalLoadingDelay = 10.seconds,
      )
      try {
        val content = session.getComponent()
        waitForPluginIds(content, setOf("local.plugin"))

        session.select(listOf(internalPlugin.pluginId))
        internalGroup.complete(UnifiedPluginInternalGroup("Internal plugins", listOf(internalPlugin)))

        waitForPluginIds(content, setOf("local.plugin", "internal.plugin"))
        waitForSelectedPluginIds(content, setOf("internal.plugin"))
      }
      finally {
        Disposer.dispose(session)
      }
    }

  private suspend fun assertDiskInstallRevealsPlugin(searchQuery: String?, pluginId: String) {
    val existing = inventoryItem("existing.plugin", "Existing Plugin")
    val provider = FixedLocalDataProvider(UnifiedPluginInventory(listOf(existing), emptyList()))
    val installed = inventoryItem(pluginId, "Disk Plugin").model
    val session = createSession(searchQuery, provider)
    try {
      val content = session.getComponent()
      waitForSelectedPluginIds(content, setOf(existing.model.pluginId.idString))
      val center = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
      val install = checkNotNull(snapshot(center)[PluginManagerConfigurable.PLUGIN_INSTALL_CALLBACK_DATA_KEY])
      install.accept(PluginInstallCallbackData(file = null, pluginDescriptor = installed.getDescriptor(), restartNeeded = true))

      waitForSelectedPluginIds(content, setOf(pluginId))
      assertThat(searchField(session).text).isEmpty()
    }
    finally {
      Disposer.dispose(session)
    }
  }

  private fun uiTest(action: suspend CoroutineScope.() -> Unit) {
    withForcedRespectIsShowingClientProperty {
      timeoutRunBlocking(context = Dispatchers.UiWithModelAccess, action = action)
    }
  }

  private fun createSession(
    searchQuery: String?,
    provider: UnifiedPluginLocalDataProvider = FixedLocalDataProvider(UnifiedPluginInventory(emptyList(), emptyList())),
    marketplaceProvider: UnifiedPluginMarketplaceDataProvider = FixedMarketplaceDataProvider(),
    repositoryProvider: UnifiedPluginRepositoryDataProvider = FixedRepositoryDataProvider(),
    pluginStatesReadiness: suspend () -> Unit = {},
    sessionInitializationReadiness: suspend (LegacyPluginUiHost) -> Unit = { it.awaitSessionInitialization() },
    pluginUpdates: Flow<PluginUpdatesEvent> = emptyFlow(),
    updateCheckInProgress: Flow<Boolean> = flowOf(false),
    recalculatePluginUpdates: () -> Unit = {},
    internalGroupLoader: suspend () -> UnifiedPluginInternalGroup? = { null },
    internalLoadingDelay: Duration = 100.milliseconds,
    updateAllExecutor: UnifiedPluginUpdateAllExecutor = UnifiedPluginUpdateAllExecutor { _, _ -> },
    unifiedSearchLogger: (UnifiedPluginSearchStatistics, Int) -> Unit = { _, _ -> },
    showPage: Boolean = true,
    initialNavigation: PluginsPageInitialNavigation? = null,
    bundleRegistry: PluginBundleRegistry? = null,
    bundleActionsAvailable: () -> Boolean = { false },
  ): UnifiedPluginsPageSession {
    val session = UnifiedPluginsPageSession(
      initialNavigation,
      PluginManagerOpenSourceEnum.OTHER,
      localDataProviderFactory = { provider },
      repositoryDataProviderFactory = { repositoryProvider },
      marketplaceDataProviderFactory = { _, _ -> marketplaceProvider },
      pluginUpdates = pluginUpdates,
      updateCheckInProgress = updateCheckInProgress,
      recalculatePluginUpdates = recalculatePluginUpdates,
      customizer = null,
      pluginStatesReadiness = pluginStatesReadiness,
      sessionInitializationReadiness = sessionInitializationReadiness,
      internalGroupLoader = internalGroupLoader,
      internalLoadingDelay = internalLoadingDelay,
      updateAllExecutorFactory = { _, _ -> updateAllExecutor },
      unifiedSearchLogger = unifiedSearchLogger,
      bundleRegistry = bundleRegistry,
      bundleActionsAvailable = bundleActionsAvailable,
    )
    if (showPage) showComponent(session.getComponent())
    if (searchQuery != null) session.enableSearch(searchQuery)?.run()
    return session
  }

  private fun showComponent(component: JComponent) {
    val container = JPanel()
    ComponentUtil.forceMarkAsShowing(container, true)
    withShowingChanged { container.add(component) }
  }

  private fun setMarketplaceUrl(disposable: Disposable, url: () -> String) {
    val customization = object : MarketplaceCustomizationService by MarketplaceCustomizationService.getInstance() {
      override fun getPluginManagerUrl(): String = url()
    }
    ExtensionTestUtil.maskExtensions(MarketplaceCustomizationService.EP, listOf(customization), disposable)
  }

  private class SpotlightSearchCaller : SpotlightPainter(JPanel(), {}) {
    fun applySearch(session: UnifiedPluginsPageSession, query: String) {
      session.enableSearch(query)?.run()
    }
  }

  @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
  private class RecordingIdeFocusManager(private val delegate: IdeFocusManager) : IdeFocusManager() {
    val requestedComponents = mutableListOf<Component>()

    override fun requestFocus(component: Component, forced: Boolean): ActionCallback {
      requestedComponents.add(component)
      return ActionCallback.DONE
    }

    override fun getFocusTargetFor(component: JComponent): JComponent? = delegate.getFocusTargetFor(component)

    override fun doWhenFocusSettlesDown(runnable: Runnable) = delegate.doWhenFocusSettlesDown(runnable)

    override fun doWhenFocusSettlesDown(runnable: Runnable, modality: ModalityState) =
      delegate.doWhenFocusSettlesDown(runnable, modality)

    override fun doWhenFocusSettlesDown(runnable: ExpirableRunnable) = delegate.doWhenFocusSettlesDown(runnable)

    override fun getFocusedDescendantFor(component: Component): Component? = delegate.getFocusedDescendantFor(component)

    override fun isFocusTransferEnabled(): Boolean = delegate.isFocusTransferEnabled

    override fun getFocusOwner(): Component? = delegate.focusOwner

    override fun runOnOwnContext(context: DataContext, runnable: Runnable) = delegate.runOnOwnContext(context, runnable)

    override fun getLastFocusedFor(frame: Window?): Component? = delegate.getLastFocusedFor(frame)

    override fun getLastFocusedFrame(): IdeFrame? = delegate.lastFocusedFrame

    override fun getLastFocusedIdeWindow(): Window? = delegate.lastFocusedIdeWindow

    override fun toFront(component: JComponent) = delegate.toFront(component)
  }

  private suspend fun waitForPluginIds(content: Component, expected: Set<String>) {
    withTimeout(5.seconds) {
      while (true) {
        val actual = componentsOfType(content, ListPluginComponent::class.java)
          .mapTo(HashSet()) { it.getPluginModel().pluginId.idString }
        if (actual == expected) return@withTimeout
        delay(10.milliseconds)
      }
    }
  }

  private suspend fun waitForSearchControlCount(searchComponent: JComponent, expected: Int) {
    withTimeout(5.seconds) {
      while (visibleSearchControlCount(searchComponent) != expected) {
        delay(10.milliseconds)
      }
    }
  }

  private suspend fun waitForSearchCount(searches: List<*>, expected: Int) {
    withTimeout(5.seconds) {
      while (searches.size != expected) {
        yield()
      }
    }
  }

  private suspend fun waitForSearchQuery(searchField: SearchTextField, query: String) {
    withTimeout(5.seconds) {
      while (searchField.text != query) {
        yield()
      }
    }
  }

  private fun searchField(session: UnifiedPluginsPageSession): SearchTextField {
    return componentsOfType(
      session.getCenterComponent(Configurable.TopComponentController.EMPTY),
      SearchTextField::class.java,
    ).single()
  }

  private fun filterActions(session: UnifiedPluginsPageSession): Array<AnAction> {
    val header = session.getCenterComponent(Configurable.TopComponentController.EMPTY)
    val searchComponent = componentsOfType(header, SearchFieldWithExtension::class.java).single()
    val filterGroup = componentsOfType(searchComponent, ActionButton::class.java).last().action as ActionGroup
    return filterGroup.getChildren(TestActionEvent.createTestEvent())
  }

  private fun visibleSearchControlCount(searchComponent: JComponent): Int {
    return componentsOfType(searchComponent, ActionButton::class.java).count(ActionButton::isVisible)
  }

  private fun assertAdaptiveSearchWidth(header: JComponent, searchComponent: JComponent) {
    val updateAllButton = updateAllButton(header).apply { isVisible = true }
    val settingsToolbar = header.components.single { it !== searchComponent && it !is JButton && it !is JLabel }
    val layout = header.layout as GridBagLayout
    val searchConstraints = layout.getConstraints(searchComponent)
    val updateAllConstraints = layout.getConstraints(updateAllButton)
    val settingsConstraints = layout.getConstraints(settingsToolbar)
    val maximumWidth = JBUI.scale(340)
    assertThat(settingsConstraints.gridx).isEqualTo(searchConstraints.gridx + 1)
    assertThat(updateAllConstraints.gridx).isEqualTo(settingsConstraints.gridx + 1)
    assertThat(searchConstraints.fill).isEqualTo(GridBagConstraints.HORIZONTAL)
    assertThat(searchComponent.minimumSize.width).isLessThan(maximumWidth)
    assertThat(searchComponent.preferredSize.width).isEqualTo(maximumWidth)
    assertThat(searchComponent.maximumSize.width).isEqualTo(maximumWidth)
    for (extraWidth in listOf(0, 200)) {
      header.setSize(header.preferredSize.width + extraWidth, header.preferredSize.height)
      header.doLayout()

      assertThat(searchComponent.width).isEqualTo(maximumWidth)
    }

    val narrowWidth = (header.minimumSize.width + header.preferredSize.width) / 2
    header.setSize(narrowWidth, header.preferredSize.height)
    header.doLayout()

    assertThat(searchComponent.width).isLessThan(maximumWidth)
    assertThat(updateAllButton.x + updateAllButton.width).isLessThanOrEqualTo(header.width)

    val historyToolbar = JPanel().apply {
      preferredSize = Dimension(JBUI.scale(88), header.preferredSize.height)
      minimumSize = preferredSize
    }
    val settingsHeader = JPanel(GridBagLayout()).apply {
      add(header, GridBagConstraints().apply {
        gridx = 0
        fill = GridBagConstraints.HORIZONTAL
        weightx = 1.0
      })
      add(historyToolbar, GridBagConstraints().apply {
        gridx = 1
      })
    }
    val expectedNarrowSearchWidth = JBUI.scale(80)
    settingsHeader.setSize(
      header.minimumSize.width + expectedNarrowSearchWidth + historyToolbar.preferredSize.width,
      header.preferredSize.height,
    )
    settingsHeader.doLayout()
    header.doLayout()

    assertThat(searchComponent.width).isEqualTo(expectedNarrowSearchWidth)
    assertThat(settingsToolbar.x - searchComponent.run { x + width }).isEqualTo(JBUI.scale(4))
    assertThat(updateAllButton.x - settingsToolbar.run { x + width }).isEqualTo(JBUI.scale(4))
    assertThat(updateAllButton.x + updateAllButton.width).isLessThanOrEqualTo(header.width)
  }

  private fun updateAllButton(header: JComponent): JButton {
    return header.components.filterIsInstance<JButton>().single { it.icon !== AllIcons.Actions.Restart }
  }

  private fun restartButton(header: JComponent): JButton {
    return header.components.filterIsInstance<JButton>().single { it.icon === AllIcons.Actions.Restart }
  }

  private suspend fun waitForButton(button: JButton, text: String, enabled: Boolean) {
    withTimeout(5.seconds) {
      while (!button.isVisible || button.text != text || button.isEnabled != enabled) {
        delay(10.milliseconds)
      }
    }
  }

  private class RecordingUpdateAllExecutor : UnifiedPluginUpdateAllExecutor {
    val requests = mutableListOf<UnifiedPluginUpdateAllRequest>()
    val callbacks = mutableListOf<UnifiedPluginUpdateAllCallback>()

    override fun execute(request: UnifiedPluginUpdateAllRequest, callback: UnifiedPluginUpdateAllCallback) {
      requests.add(request)
      callbacks.add(callback)
    }
  }

  private suspend fun waitForSelectedPluginIds(content: Component, expected: Set<String>) {
    withTimeout(5.seconds) {
      while (true) {
        val actual = componentsOfType(content, ListPluginComponent::class.java)
          .filter { it.getSelection() == SelectionType.SELECTION }
          .mapTo(HashSet()) { it.getPluginModel().pluginId.idString }
        if (actual == expected) return@withTimeout
        delay(10.milliseconds)
      }
    }
  }

  private class FixedLocalDataProvider(
    private val inventory: UnifiedPluginInventory,
    private val onInventoryLoaded: () -> Unit = {},
    private val onEnrich: () -> Unit = {},
    private val enrichmentReadiness: suspend () -> Unit = {},
    private val onEnrichmentRequested: () -> Unit = {},
    private val errors: Map<PluginId, List<HtmlChunk>> = emptyMap(),
    private val enabledStates: Map<PluginId, Boolean> = emptyMap(),
    private val installationStates: Map<PluginId, PluginInstallationState> = emptyMap(),
  ) : UnifiedPluginLocalDataProvider {
    override suspend fun loadInventory(): UnifiedPluginInventory {
      onInventoryLoaded()
      return inventory
    }

    override suspend fun enrich(
      inventory: UnifiedPluginInventory,
      updates: PluginUpdatesEvent?,
      contentRevision: Long,
    ): UnifiedPluginLocalSnapshot {
      onEnrichmentRequested()
      enrichmentReadiness()
      onEnrich()
      val plugins = inventory.installedPlugins + inventory.bundledPlugins
      return buildLocalSnapshot(
        inventory = inventory,
        updates = updates,
        contentRevision = contentRevision,
        enabledStates = plugins.associate { it.model.pluginId to (enabledStates[it.model.pluginId] ?: true) },
        errors = errors,
        installationStates = installationStates,
        restrictions = emptyMap(),
      )
    }
  }

  private class FixedMarketplaceDataProvider(
    private val suggested: List<PluginUiModel> = emptyList(),
    private val searches: Map<String, List<PluginUiModel>> = emptyMap(),
    private val onSearch: (String) -> Unit = {},
    private val onEnrich: () -> Unit = {},
    private val bundleMembers: List<PluginUiModel> = emptyList(),
    private val marketplaceBundleCatalog: suspend () -> List<PluginBundleRepositoryEntry> = { emptyList() },
  ) : UnifiedPluginMarketplaceDataProvider {
    val searchQueries = mutableListOf<String>()
    var suggestedLoadCount = 0

    override fun loadSuggested(): Flow<UnifiedPluginMarketplaceFetchResult> = flow {
      suggestedLoadCount++
      emit(UnifiedPluginMarketplaceFetchResult(suggested))
    }

    override suspend fun searchMarketplace(query: String): UnifiedPluginMarketplaceFetchResult {
      searchQueries.add(query)
      onSearch(query)
      return UnifiedPluginMarketplaceFetchResult(searches[query].orEmpty())
    }

    override suspend fun loadBundleMembers(ids: Set<PluginId>): List<PluginItemState> =
      enrich(bundleMembers.filter { it.pluginId in ids }, updates = null, contentRevision = 0).items

    override suspend fun loadMarketplaceBundles(): List<PluginBundleRepositoryEntry> = marketplaceBundleCatalog()

    override suspend fun enrich(
      models: List<PluginUiModel>,
      updates: PluginUpdatesEvent?,
      contentRevision: Long,
    ): UnifiedPluginMarketplaceSnapshot {
      onEnrich()
      return buildMarketplaceSnapshot(
        models = models,
        updates = updates,
        contentRevision = contentRevision,
        installedModels = emptyMap(),
        enabledStates = emptyMap(),
        errors = emptyMap(),
        installationStates = emptyMap(),
        restrictions = emptyMap(),
      )
    }
  }

  private class FixedRepositoryDataProvider(
    private val repositories: List<CustomPluginRepository> = emptyList(),
    private val plugins: Map<String, List<PluginUiModel>> = emptyMap(),
  ) : UnifiedPluginRepositoryDataProvider {
    private val repositoryLoadCounter = AtomicInteger()
    val repositoryLoadCount: Int
      get() = repositoryLoadCounter.get()

    override suspend fun loadCatalog(): UnifiedPluginRepositoryCatalogResult {
      return UnifiedPluginRepositoryCatalogResult(repositories)
    }

    override suspend fun loadRepository(repository: CustomPluginRepository): CustomPluginRepositoryLoadResult {
      repositoryLoadCounter.incrementAndGet()
      return CustomPluginRepositoryLoadResult(plugins[repository.id].orEmpty())
    }
  }

  private class DeferredRepositoryDataProvider(
    private val repositories: List<CustomPluginRepository>,
    private val results: Map<String, CompletableDeferred<List<PluginUiModel>>>,
  ) : UnifiedPluginRepositoryDataProvider {
    override suspend fun loadCatalog(): UnifiedPluginRepositoryCatalogResult {
      return UnifiedPluginRepositoryCatalogResult(repositories)
    }

    override suspend fun loadRepository(repository: CustomPluginRepository): CustomPluginRepositoryLoadResult {
      return CustomPluginRepositoryLoadResult(results.getValue(repository.id).await())
    }
  }

  private fun inventoryItem(id: String, name: String, bundled: Boolean = false, version: String? = null): UnifiedPluginInventoryItem {
    val model = PluginDto(name, PluginId.getId(id)).apply {
      source = PluginSource.LOCAL
      this.version = version
    }
    return UnifiedPluginInventoryItem(
      model = model,
      runtimeOn = PluginSource.LOCAL,
      stagedOn = null,
      bundledOn = PluginSource.LOCAL.takeIf { bundled },
    )
  }

  private fun <T : Component> componentsOfType(root: Component, type: Class<T>): List<T> {
    val result = ArrayList<T>()
    fun visit(component: Component) {
      if (type.isInstance(component)) result.add(type.cast(component))
      if (component is Container) component.components.forEach(::visit)
    }
    visit(root)
    return result
  }

  private fun snapshot(component: Component): CollectingDataSink {
    val sink = CollectingDataSink()
    (component as UiDataProvider).uiDataSnapshot(sink)
    return sink
  }

  private class CollectingDataSink : DataSink {
    private val data = HashMap<String, Any>()

    @Suppress("UNCHECKED_CAST")
    operator fun <T : Any> get(key: DataKey<T>): T? = data[key.name] as? T

    override fun dataSnapshot(provider: DataSnapshotProvider) = provider.dataSnapshot(this)

    override fun uiDataSnapshot(provider: DataProvider): Unit = error("Not used in this test")

    override fun uiDataSnapshot(provider: UiDataProvider) = provider.uiDataSnapshot(this)

    override fun <T : Any> setNull(key: DataKey<T>) {
      data.remove(key.name)
    }

    override fun <T : Any> set(key: DataKey<T>, data: T?) {
      if (data == null) this.data.remove(key.name) else this.data[key.name] = data
    }

    override fun <T : Any> lazyValue(key: DataKey<T>, data: (DataMap) -> T?): Unit = error("Not used in this test")

    override fun <T : Any> lazyNull(key: DataKey<T>): Unit = error("Not used in this test")
  }
}
