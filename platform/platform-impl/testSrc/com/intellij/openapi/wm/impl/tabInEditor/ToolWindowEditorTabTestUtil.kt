// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.tabInEditor

import com.intellij.ide.util.treeView.findCachedImageIcon
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.KeyedExtensionCollector
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.RegisterToolWindowTaskData
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.openapi.wm.impl.ToolWindowImpl
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.platform.util.coroutines.childScope
import com.intellij.toolWindow.InternalDecoratorImpl
import com.intellij.toolWindow.ToolWindowButtonManager
import com.intellij.toolWindow.ToolWindowDefaultLayoutManager
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import com.intellij.toolWindow.ToolWindowPaneOldButtonManager
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.content.ContentManager
import com.intellij.ui.icons.createCachedIcon
import com.intellij.ui.scale.ScaleContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import org.jdom.Element

/**
 * A configurable [ToolWindowEditorTabSupport] used by the `tabInEditor` tests.
 *
 * [presentationFlow] drives the tab presentation, [canClose] controls the default
 * [filterTabsToClose] behavior, and [filterTabsToCloseAction] can emulate partial close decisions.
 * [filterTabsToCloseInvocations] records the [Content] groups passed to [filterTabsToClose].
 *
 * [canBeMovedToEditorAction] decides per [Content] whether it may be moved to the editor and
 * defaults to accepting everything. [presentationFlowRequests] records contents passed to [getTabPresentationFlow],
 * so tests can assert that the presentation flow is requested only for accepted contents.
 *
 * [createContentForSplitAction] creates the content for an editor split. Without it, the support keeps the default
 * and forbids the split. [splitRequests] records the contents passed to [createContentForSplit].
 * [canCreateContentForSplitAction] replaces the answer of [canCreateContentForSplit].
 */
internal class FakeToolWindowEditorTabSupport(
  private val presentationFlow: Flow<ToolWindowEditorTabPresentation>,
  private val canClose: Boolean = true,
  private val filterTabsToCloseAction: ((List<Content>) -> List<Content>)? = null,
  private val canBeMovedToEditorAction: ((Content) -> Boolean)? = null,
  private val createContentForSplitAction: ((Content) -> Content?)? = null,
  private val canCreateContentForSplitAction: ((Content) -> Boolean)? = null,
) : ToolWindowEditorTabSupport {
  val filterTabsToCloseInvocations: MutableList<List<Content>> = mutableListOf()
  val presentationFlowRequests: MutableList<Content> = mutableListOf()
  val splitRequests: MutableList<Content> = mutableListOf()

  override fun filterTabsToClose(project: Project, contents: List<Content>): List<Content> {
    filterTabsToCloseInvocations += contents
    return filterTabsToCloseAction?.invoke(contents) ?: if (canClose) contents else emptyList()
  }

  override fun canBeMovedToEditor(content: Content): Boolean {
    return canBeMovedToEditorAction?.invoke(content) ?: true
  }

  override fun getTabPresentationFlow(project: Project, content: Content): Flow<ToolWindowEditorTabPresentation> {
    presentationFlowRequests += content
    return presentationFlow
  }

  override fun canCreateContentForSplit(content: Content): Boolean {
    return canCreateContentForSplitAction?.invoke(content) ?: (createContentForSplitAction != null)
  }

  override fun createContentForSplit(project: Project, content: Content): Content? {
    splitRequests += content
    return createContentForSplitAction?.invoke(content)
  }
}

/**
 * A configurable [ToolWindowEditorTabPersistenceProvider] used by the `tabInEditor` tests.
 *
 * [canSerializeResult] controls the [canSerialize] behavior. A test can change it after a tab is created
 * to emulate content that can no longer be serialized. [canClosePendingStates] controls [filterPendingStatesToClose].
 * [serializeAction] and [deserializeAction] can emulate specific conversion logic and return custom results.
 * [serializeInvocations], [deserializeInvocations] and [releasePendingStateInvocations] record the arguments passed to the provider,
 * allowing tests to verify that the platform attempts to save/restore the correct contents.
 */
internal class FakeToolWindowEditorTabPersistenceProvider(
  var canSerializeResult: Boolean = true,
  private val serializeAction: ((Content) -> Element)? = null,
  private val deserializeAction: ((Project, Element) -> Content?)? = null,
) : ToolWindowEditorTabPersistenceProvider {

  val serializeInvocations: MutableList<Content> = mutableListOf()
  val deserializeInvocations: MutableList<Element> = mutableListOf()
  val releasePendingStateInvocations: MutableList<Element> = mutableListOf()
  var canClosePendingStates: Boolean = true
  val filterPendingStatesToCloseInvocations: MutableList<List<Element>> = mutableListOf()

  override fun canSerialize(content: Content): Boolean {
    return canSerializeResult
  }

  override fun serialize(content: Content): Element {
    serializeInvocations += content
    return serializeAction?.invoke(content) ?: Element("fake-state")
  }

  override fun deserialize(project: Project, element: Element): Content? {
    deserializeInvocations += element
    return deserializeAction?.invoke(project, element)
  }

  override fun releasePendingState(project: Project, element: Element) {
    releasePendingStateInvocations += element
  }

  override fun filterPendingStatesToClose(project: Project, states: List<Element>): List<Element> {
    filterPendingStatesToCloseInvocations += states
    return if (canClosePendingStates) states else emptyList()
  }
}

/**
 * Registers [support] for [toolWindowId] on the `com.intellij.toolWindowEditorTabSupport` keyed
 * extension point so that [ToolWindowEditorTabSupportUtil.getSupport] resolves it.
 *
 * The point uses a [com.intellij.util.KeyedLazyInstanceEP] bean that instantiates its
 * implementation by FQN (which cannot carry a pre-built instance), and the backing collector is
 * private, so the test registers the live instance through [KeyedExtensionCollector.addExplicitExtension].
 */
internal fun registerFakeToolWindowEditorTabSupport(
  toolWindowId: String,
  support: ToolWindowEditorTabSupport,
  disposable: Disposable,
) {
  ToolWindowEditorTabSupportUtil.registerForTest(toolWindowId, support, disposable)
}

internal fun registerFakeToolWindowEditorTabPersistenceProvider(
  toolWindowId: String,
  provider: ToolWindowEditorTabPersistenceProvider,
  disposable: Disposable,
) {
  ToolWindowEditorTabPersistenceProviderUtil.registerForTest(toolWindowId, provider, disposable)
}

internal fun createTabContent(component: JComponent = JPanel(), displayName: String = "tab"): Content =
  ContentFactory.getInstance().createContent(component, displayName, false)

/**
 * A tool window backed by a real [ContentManager]. The headless [ToolWindowHeadlessManagerImpl.MockToolWindow]
 * reports an empty id and uses a mock content manager, so the tests override both.
 */
internal open class FakeToolWindow(
  project: Project,
  private val id: String,
  disposable: Disposable,
) : ToolWindowHeadlessManagerImpl.MockToolWindow(project) {
  private val contentManager: ContentManager = ContentFactory.getInstance().createContentManager(false, project).also {
    Disposer.register(disposable, it)
  }

  override fun getId(): String = id

  override fun getContentManager(): ContentManager = contentManager
}

/**
 * Adds a new content named [displayName] to the tool window and returns it.
 */
internal fun ToolWindow.addTabContent(displayName: String = "tab"): Content {
  val content = createTabContent(displayName = displayName)
  contentManager.addContent(content)
  return content
}

internal fun FileEditorManager.openTabFiles(): List<ToolWindowEditorTabFile> = openFiles.filterIsInstance<ToolWindowEditorTabFile>()

internal fun FileEditorManager.openTabFile(): ToolWindowEditorTabFile = openTabFiles().single()

/**
 * A [ToolWindowEditorTabActionBase] that records what the base class hands to its subclass and shows itself for a tab
 * with content. A restored tab without content keeps the default behavior of the base class, which hides the action.
 */
internal open class RecordingEditorTabAction : ToolWindowEditorTabActionBase() {
  val updatedToolWindows: MutableList<ToolWindow> = mutableListOf()
  val updatedContents: MutableList<Content> = mutableListOf()
  val performedContents: MutableList<Content> = mutableListOf()

  override fun actionPerformed(e: AnActionEvent, content: Content) {
    performedContents += content
  }

  override fun update(e: AnActionEvent, toolWindow: ToolWindow, content: Content) {
    updatedToolWindows += toolWindow
    updatedContents += content
    e.presentation.isEnabledAndVisible = true
  }
}

/**
 * A [RecordingEditorTabAction] that also shows itself for a restored tab whose content is not created yet.
 */
internal class PendingContentEditorTabAction : RecordingEditorTabAction() {
  override fun updateForPendingContent(e: AnActionEvent, toolWindow: ToolWindow) {
    e.presentation.isEnabledAndVisible = true
  }
}

/**
 * Creates an icon that can be serialized, as the platform icons in the IDE can.
 * The platform icons in unit tests cannot be serialized, because the tests do not activate the icon manager.
 */
internal fun createSerializableIcon(directory: Path): Icon {
  val file = directory.resolve("icon.svg")
  Files.writeString(file, """<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16"/>""")
  return createCachedIcon(file, ScaleContext.create())
}

internal fun Icon?.serialized(): ByteArray? = findCachedImageIcon(this)?.encodeToByteArray()

/**
 * Builds a transient tool window editor tab with its content already attached, which is the state a tab moved out of a
 * tool window is in. A test that needs a persistent tab moves content to the editor with a
 * [ToolWindowEditorTabPersistenceProvider] registered, or creates the file through [ToolWindowEditorTabFileRegistry].
 *
 * [presentationFlow] drives the tab presentation directly, so a test can both push presentations of its own and get a
 * tab with a session before it registers any [ToolWindowEditorTabSupport].
 */
internal fun createTabFile(
  project: Project,
  toolWindowId: String,
  content: Content = createTabContent(),
  presentationFlow: Flow<ToolWindowEditorTabPresentation> = flowOf(ToolWindowEditorTabPresentation("Tab")),
): ToolWindowEditorTabFile =
  ToolWindowEditorTabManager
    .getInstance(project)
    .createTransientEditorTabFileForTest(
      toolWindowId = toolWindowId,
      content = content,
      presentationFlow = presentationFlow,
    )

/**
 * The state of a tool window editor tab lives in [ToolWindowEditorTabSession], not in the file, so the tests
 * reach it through the owning [ToolWindowEditorTabManager].
 */
internal fun ToolWindowEditorTabFile.session(project: Project): ToolWindowEditorTabSession? =
  ToolWindowEditorTabManager.getInstance(project).getSession(this)

internal fun ToolWindowEditorTabFile.attachedContent(project: Project): Content? = session(project)?.content

internal fun ToolWindowEditorTabFile.tabTitle(project: Project): String? = session(project)?.presentation?.title

internal fun ToolWindowEditorTabFile.tabIcon(project: Project): Icon? = session(project)?.presentation?.icon

internal fun registerLocalToolWindow(
  project: Project,
  toolWindowId: String,
  disposable: Disposable,
  component: JComponent = JPanel(),
): ToolWindowImpl {
  val paneId = WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
  val buttonManager = ToolWindowPaneOldButtonManager(paneId)
  val manager = object : ToolWindowManagerImpl(
    project = project,
    isNewUi = false,
    isEdtRequired = false,
    coroutineScope = (project as ComponentManagerEx).getCoroutineScope(),
  ) {
    override fun getButtonManager(toolWindow: ToolWindow): ToolWindowButtonManager = buttonManager
  }

  val layoutManager = ToolWindowDefaultLayoutManager(isNewUi = false)
  layoutManager.noStateLoaded()
  manager.setLayoutOnInit(layoutManager.getLayoutCopy())
  Disposer.register(disposable, manager)

  return manager.registerToolWindow(
    task = RegisterToolWindowTaskData(
      id = toolWindowId,
      component = component,
    ),
    buttonManager = buttonManager,
  ).toolWindow
}

internal fun findDecorator(content: Content): InternalDecoratorImpl {
  val contentManager = requireNotNull(content.manager) { "Content is not attached to a ContentManager" }
  return requireNotNull(InternalDecoratorImpl.findNearestDecorator(contentManager.component)) {
    "No InternalDecoratorImpl found for content '${content.displayName}'"
  }
}

internal class RecordingFileEditorManager private constructor(
  project: Project,
  private val scope: CoroutineScope,
) : FileEditorManagerImpl(project, scope) {
  constructor(project: Project) : this(
    project,
    (project as ComponentManagerEx).getCoroutineScope().childScope("RecordingFileEditorManager"),
  )

  val closeRequests = mutableListOf<VirtualFile>()
  val closeInWindowRequests = mutableListOf<Pair<VirtualFile, EditorWindow>>()

  // This double opens no editor, so it has no windows.
  override var currentWindow: EditorWindow? = null

  override val windows: Array<EditorWindow>
    get() = emptyArray()

  override fun closeFile(file: VirtualFile) {
    closeRequests += file
  }

  override fun closeFile(file: VirtualFile, window: EditorWindow) {
    closeInWindowRequests += file to window
  }

  override fun dispose() {
    super.dispose()
    // The real dispose() manages editor composites this test double never creates,
    // so only tear down the child scope to avoid leaking it past the test.
    scope.cancel()
  }
}
