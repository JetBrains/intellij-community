// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.util

import com.intellij.collaboration.async.ComputedListChange
import com.intellij.collaboration.async.changesFlow
import com.intellij.collaboration.async.collectScoped
import com.intellij.collaboration.ui.ComboBoxWithActionsModel
import com.intellij.collaboration.ui.setContentPreservingFocus
import com.intellij.collaboration.ui.setHtmlBody
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.CollectionListModel
import com.intellij.ui.MutableCollectionComboBoxModel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.panels.Wrapper
import com.intellij.ui.dsl.builder.Cell
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.launchOnShow
import com.intellij.vcs.ui.ProgressStripe
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.BorderLayout
import java.awt.Color
import javax.swing.Action
import javax.swing.ComboBoxModel
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JToggleButton
import javax.swing.ListModel
import javax.swing.border.Border
import javax.swing.event.ChangeEvent
import javax.swing.event.ChangeListener
import javax.swing.event.ListDataEvent
import javax.swing.event.ListDataListener
import javax.swing.text.JTextComponent

private val VISIBLE_BINDING: Key<Job> = Key.create("Collaboration.Binding.Visible")
private val ENABLED_BINDING: Key<Job> = Key.create("Collaboration.Binding.Enabled")
private val BORDER_BINDING: Key<Job> = Key.create("Collaboration.Binding.Border")
private val BACKGROUND_BINDING: Key<Job> = Key.create("Collaboration.Binding.Background")
private val TOOLTIP_TEXT_BINDING: Key<Job> = Key.create("Collaboration.Binding.TooltipText")
private val TEXT_BINDING: Key<Job> = Key.create("Collaboration.Binding.Text")
private val ICON_BINDING: Key<Job> = Key.create("Collaboration.Binding.Icon")
private val CONTENT_BINDING: Key<Job> = Key.create("Collaboration.Binding.Content")
private val PROGRESS_BINDING: Key<Job> = Key.create("Collaboration.Binding.Progress")
private val BUSY_BINDING: Key<Job> = Key.create("Collaboration.Binding.Busy")
private val SELECTED_BINDING: Key<Job> = Key.create("Collaboration.Binding.Selected")

/**
 * Binds the items and the selected item of the combo box model to [selection],
 * and gives each item that the user selects to [onSelected].
 * The model shows the items in the order of the items of [selection].
 * A change that the binding applies does not go to [onSelected].
 */
@RequiresEdt
fun <T : Any> MutableCollectionComboBoxModel<T>.bindIn(
  scope: CoroutineScope,
  selection: StateFlow<ListWithSelection<T>>,
  onSelected: (T) -> Unit,
) {
  bindListSelectionIn(scope, selection, { if (items != it) replaceAll(it) }, onSelected)
}

/**
 * Binds the items and the selected item of the combo box model to [selection].
 * [setItems] puts the items into the model at the same indices,
 * so the binding finds the selected item of the model by its index in the applied items.
 * Each item that the user selects goes to [onSelected]. A change that the binding applies does not go to [onSelected].
 */
private fun <T> ComboBoxModel<*>.bindListSelectionIn(
  scope: CoroutineScope,
  selection: StateFlow<ListWithSelection<T>>,
  setItems: (List<T>) -> Unit,
  onSelected: (T) -> Unit,
) {
  val model = this
  scope.launchUiBindingCoroutine {
    var applied = ListWithSelection.simple(emptyList<T>(), null)
    val listener = object : ListDataListener {
      var isActive = true

      override fun contentsChanged(e: ListDataEvent) {
        if (!isActive || e.index0 != -1 || e.index1 != -1) return
        val selected = model.selectedItem ?: return
        val index = (0 until model.size).firstOrNull { model.getElementAt(it) == selected } ?: return
        applied.items.getOrNull(index)?.let(onSelected)
      }

      override fun intervalAdded(e: ListDataEvent) {}
      override fun intervalRemoved(e: ListDataEvent) {}
    }
    addListDataListener(listener)
    try {
      selection.collect {
        listener.isActive = false
        try {
          setItems(it.items)
          selectedItem = if (it.selectedIndex in it.items.indices) getElementAt(it.selectedIndex) else null
          applied = it
        }
        finally {
          listener.isActive = true
        }
      }
    }
    finally {
      removeListDataListener(listener)
    }
  }
}

@RequiresEdt
internal fun <T> ComboBoxWithActionsModel<T>.bindIn(
  scope: CoroutineScope,
  items: StateFlow<Collection<T>>,
  selectionState: StateFlow<T?>,
  sortComparator: Comparator<T>,
  onSelected: (T?) -> Unit,
) {
  scope.launchUiBinding(items) {
    val sortedItems = it.sortedWith(sortComparator)
    this@bindIn.items = sortedItems
    if (!sortedItems.contains(selectionState.value)) {
      onSelected(sortedItems.firstOrNull())
    }
  }
  addSelectionChangeListenerIn(scope) {
    onSelected(selectedItem?.wrappee)
  }
  scope.launchUiBinding(selectionState) { item ->
    if (selectedItem?.wrappee != item) {
      selectedItem = item?.let { ComboBoxWithActionsModel.Item.Wrapper(it) }
    }
  }
}

@ApiStatus.Internal
@RequiresEdt
fun <T> ComboBoxWithActionsModel<T>.bindIn(
  scope: CoroutineScope,
  items: StateFlow<Collection<T>>,
  selectionState: StateFlow<T?>,
  actions: StateFlow<List<Action>>,
  sortComparator: Comparator<T>,
  onSelected: (T?) -> Unit,
) {
  bindIn(scope, items, selectionState, sortComparator, onSelected)

  scope.launchUiBinding(actions) {
    this@bindIn.actions = it
  }
}

private fun <T> ComboBoxModel<T>.addSelectionChangeListenerIn(scope: CoroutineScope, listener: () -> Unit) {
  scope.launchUiBindingCoroutine {
    val dataListener = object : ListDataListener {
      override fun contentsChanged(e: ListDataEvent) {
        if (e.index0 == -1 && e.index1 == -1) listener()
      }

      override fun intervalAdded(e: ListDataEvent) {}
      override fun intervalRemoved(e: ListDataEvent) {}
    }
    try {
      addListDataListener(dataListener)
      awaitCancellation()
    }
    finally {
      removeListDataListener(dataListener)
    }
  }
}

@RequiresEdt
fun JComponent.bindVisibilityIn(scope: CoroutineScope, visibilityFlow: StateFlow<Boolean>) {
  scope.launchPropertyBinding(this, VISIBLE_BINDING, visibilityFlow) {
    isVisible = it
  }
}

@RequiresEdt
fun JComponent.bindEnabledIn(scope: CoroutineScope, enabledFlow: StateFlow<Boolean>) {
  scope.launchPropertyBinding(this, ENABLED_BINDING, enabledFlow) {
    isEnabled = it
  }
}

@RequiresEdt
fun JComponent.bindDisabledIn(scope: CoroutineScope, disabledFlow: StateFlow<Boolean>) {
  scope.launchPropertyBinding(this, ENABLED_BINDING, disabledFlow) {
    isEnabled = !it
  }
}

@RequiresEdt
fun JComponent.bindBorderIn(scope: CoroutineScope, borderFlow: StateFlow<Border>) {
  scope.launchPropertyBinding(this, BORDER_BINDING, borderFlow) {
    border = it
  }
}

@RequiresEdt
fun JComponent.bindBackgroundIn(scope: CoroutineScope, backgroundFlow: StateFlow<Color>) {
  scope.launchPropertyBinding(this, BACKGROUND_BINDING, backgroundFlow) {
    background = it
  }
}

@RequiresEdt
fun JComponent.bindTooltipTextIn(scope: CoroutineScope, tooltipTextFlow: StateFlow<@Nls String>) {
  scope.launchPropertyBinding(this, TOOLTIP_TEXT_BINDING, tooltipTextFlow) {
    toolTipText = it
  }
}

@RequiresEdt
fun JTextComponent.bindTextIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>) {
  scope.launchPropertyBinding(this, TEXT_BINDING, textFlow) {
    if (text != it) {
      text = it
    }
  }
}

@RequiresEdt
fun JTextComponent.bindTextIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>, onTextChange: (String) -> Unit) {
  scope.launchPropertyBindingCoroutine(this, TEXT_BINDING) {
    val document = this@bindTextIn.document
    val listener = object : javax.swing.event.DocumentListener {
      override fun insertUpdate(e: javax.swing.event.DocumentEvent?) = onUpdate()
      override fun removeUpdate(e: javax.swing.event.DocumentEvent?) = onUpdate()
      override fun changedUpdate(e: javax.swing.event.DocumentEvent?) = onUpdate()
      private fun onUpdate() {
        onTextChange(this@bindTextIn.text ?: "")
      }
    }
    document.addDocumentListener(listener)
    try {
      textFlow.collect {
        if (text != it) {
          text = it
        }
      }
    }
    finally {
      document.removeDocumentListener(listener)
    }
  }
}

@RequiresEdt
fun JEditorPane.bindTextIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>) {
  scope.launchPropertyBinding(this, TEXT_BINDING, textFlow) {
    text = it
    // JDK bug JBR-2256 - need to force height recalculation
    setSize(Int.MAX_VALUE / 2, Int.MAX_VALUE / 2)
  }
}

@RequiresEdt
fun JEditorPane.bindTextHtmlIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>) {
  scope.launchPropertyBinding(this, TEXT_BINDING, textFlow) {
    setHtmlBody(it)
  }
}

@RequiresEdt
fun JLabel.bindTextIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>) {
  scope.launchPropertyBinding(this, TEXT_BINDING, textFlow) {
    text = it
  }
}

@RequiresEdt
fun JLabel.bindIconIn(scope: CoroutineScope, iconFlow: StateFlow<Icon?>) {
  scope.launchPropertyBinding(this, ICON_BINDING, iconFlow) {
    icon = it
  }
}

@RequiresEdt
fun JButton.bindTextIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>) {
  scope.launchPropertyBinding(this, TEXT_BINDING, textFlow) {
    text = it
  }
}

@RequiresEdt
fun Action.bindTextIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>) {
  scope.launchUiBinding(textFlow) {
    putValue(Action.NAME, it)
  }
}

@RequiresEdt
fun Document.bindTextIn(cs: CoroutineScope, textFlow: StateFlow<String>, setter: (String) -> Unit) {
  val backSyncListener = object : DocumentListener {
    var isActive = true

    override fun documentChanged(event: DocumentEvent) {
      if (isActive) {
        setter(text)
      }
    }
  }

  @RequiresEdt
  fun doSetText(newText: String) {
    backSyncListener.isActive = false
    try {
      WriteIntentReadAction.run {
        if (text != newText) {
          val noCr = newText.filter { it != '\r' }
          WriteAction.run<Throwable> {
            setText(noCr)
          }
        }
      }
    }
    finally {
      backSyncListener.isActive = true
    }
  }
  cs.launchUiBindingCoroutine(BindingAccess.MODEL, CoroutineName("Text binding for $this")) {
    val listenerDisposable = Disposer.newDisposable()
    addDocumentListener(backSyncListener, listenerDisposable)
    try {
      textFlow.collect { newText ->
        doSetText(newText)
      }
    }
    finally {
      Disposer.dispose(listenerDisposable)
    }
  }
}

@RequiresEdt
fun Action.bindEnabledIn(scope: CoroutineScope, enabledFlow: StateFlow<Boolean>) {
  scope.launchUiBinding(enabledFlow) {
    isEnabled = it
  }
}

@RequiresEdt
fun Wrapper.bindContentIn(scope: CoroutineScope, contentFlow: StateFlow<JComponent?>) {
  scope.launchPropertyBinding(this, CONTENT_BINDING, contentFlow) {
    setContent(it)
    repaint()
  }
}

@ApiStatus.Internal
@RequiresEdt
fun <D> Wrapper.bindContentIn(
  scope: CoroutineScope,
  dataFlow: StateFlow<D>,
  defaultComponent: JComponent,
  componentFactory: CoroutineScope.(D) -> JComponent?,
) {
  scope.launchPropertyBindingCoroutine(this, CONTENT_BINDING, BindingAccess.MODEL) {
    bindContentImpl(dataFlow, defaultComponent, componentFactory)
  }
}

@RequiresEdt
fun <D> Wrapper.bindContentIn(
  scope: CoroutineScope, dataFlow: StateFlow<D>,
  componentFactory: CoroutineScope.(D) -> JComponent?,
) {
  scope.launchPropertyBindingCoroutine(this, CONTENT_BINDING, BindingAccess.MODEL) {
    bindContentImpl(dataFlow, null, componentFactory)
  }
}

private suspend fun <D> Wrapper.bindContentImpl(
  dataFlow: Flow<D>,
  defaultComponent: JComponent?,
  componentFactory: CoroutineScope.(D) -> JComponent?,
): Nothing {
  try {
    dataFlow.collectScoped {
      val component = componentFactory(it)
      setContentPreservingFocus(component)
      awaitCancellation()
    }
    awaitCancellation()
  }
  finally {
    setContentPreservingFocus(defaultComponent)
  }
}

@RequiresEdt
fun ProgressStripe.bindProgressIn(scope: CoroutineScope, loadingFlow: StateFlow<Boolean>) {
  scope.launchPropertyBinding(this, PROGRESS_BINDING, loadingFlow) {
    if (it) startLoadingImmediately() else stopLoading()
  }
}

@RequiresEdt
fun <T> JBList<T>.bindBusyIn(scope: CoroutineScope, busyFlow: StateFlow<Boolean>) {
  scope.launchPropertyBinding(this, BUSY_BINDING, busyFlow) { isBusy ->
    setPaintBusy(isBusy)
  }
}

@RequiresEdt
fun <D> JPanel.bindChildIn(
  scope: CoroutineScope, dataFlow: StateFlow<D>,
  constraints: Any? = null, index: Int? = null,
  componentFactory: CoroutineScope.(D) -> JComponent?,
) {
  scope.launchUiBindingCoroutine(BindingAccess.MODEL) {
    dataFlow.collectScoped {
      val component = componentFactory(it) ?: return@collectScoped
      if (index != null) {
        add(component, constraints, index)
      }
      else {
        add(component, constraints)
      }
      validate()
      repaint()

      try {
        awaitCancellation()
      }
      finally {
        remove(component)
        revalidate()
        repaint()
      }
    }
  }
}

/**
 * Binds a group of child components of the panel to [dataFlow].
 * For each value, the components of the previous value are removed,
 * and the components that [componentsFactory] creates are added at the end of the panel.
 * The scope of [componentsFactory] is cancelled when its components are removed.
 */
@ApiStatus.Internal
@RequiresEdt
fun <D> JPanel.bindChildrenIn(
  scope: CoroutineScope, dataFlow: StateFlow<D>,
  componentsFactory: CoroutineScope.(D) -> List<JComponent>,
) {
  scope.launchUiBindingCoroutine(BindingAccess.MODEL) {
    dataFlow.collectScoped {
      val components = componentsFactory(it)
      for (component in components) {
        add(component)
      }
      validate()
      repaint()

      try {
        awaitCancellation()
      }
      finally {
        for (component in components) {
          remove(component)
        }
        revalidate()
        repaint()
      }
    }
  }
}

/**
 * Binds the selection of the button to [isSelected] and gives each other change of the selection to [onSelected].
 * A change that the binding applies does not go to [onSelected].
 */
@RequiresEdt
fun JToggleButton.bindSelectedIn(scope: CoroutineScope, isSelected: StateFlow<Boolean>, onSelected: (selected: Boolean) -> Unit) {
  scope.launchPropertyBindingCoroutine(this, SELECTED_BINDING) {
    val listener = object : ChangeListener {
      var isActive = true

      override fun stateChanged(e: ChangeEvent) {
        if (isActive) {
          onSelected(model.isSelected)
        }
      }
    }
    model.addChangeListener(listener)

    try {
      isSelected.collect {
        try {
          listener.isActive = false
          model.isSelected = it
        }
        finally {
          listener.isActive = true
        }
      }
    }
    finally {
      model.removeChangeListener(listener)
    }
  }
}

@RequiresEdt
fun <T> ComboBoxModel<T>.bindSelectedItemIn(scope: CoroutineScope, flow: StateFlow<T?>, onSelected: (T?) -> Unit) {
  @Suppress("UNCHECKED_CAST")
  addSelectionChangeListenerIn(scope) { onSelected(selectedItem as T?) }

  scope.launchUiBinding(flow) {
    selectedItem = it
  }
}

@ApiStatus.Internal
@RequiresEdt
fun <T> StateFlow<Iterable<T>>.toComboBoxModelIn(cs: CoroutineScope): ComboBoxModel<T> =
  MutableCollectionComboBoxModel(mutableListOf<T>()).also { model ->
    model.bindChangesIn(cs, this.changesFlow())
  }

@ApiStatus.Internal
@RequiresEdt
fun <T> StateFlow<Iterable<T>>.toListModelIn(cs: CoroutineScope): ListModel<T> =
  CollectionListModel(mutableListOf<T>()).also { model ->
    model.bindChangesIn(cs, this.changesFlow())
  }

private fun <T> CollectionListModel<T>.bindChangesIn(cs: CoroutineScope, changes: Flow<List<ComputedListChange<T>>>) {
  val model = this
  cs.launchUiBindingCoroutine {
    model.removeAll()
    changes.collect { changes ->
      changes.forEach { change ->
        when (change) {
          is ComputedListChange.Remove -> model.removeRange(change.atIndex, change.atIndex + change.length - 1)
          is ComputedListChange.Insert -> model.addAll(change.atIndex, change.values)
        }
      }
    }
  }
}

@ApiStatus.Internal
interface ValidationBinding<T> {
  val valueFlow: MutableStateFlow<T>
  var value: T
    get() = valueFlow.value
    set(v) {
      valueFlow.value = v
    }

  val validationError: String?
  val validationRequests: Flow<Unit>?
}

@ApiStatus.Internal
fun <T> MutableStateFlow<T>.validationBinding(
  errorFlow: StateFlow<String?>,
): ValidationBinding<T> = validationBinding(validationError = { errorFlow.value }, validationRequests = errorFlow.map { })

@ApiStatus.Internal
fun <T> MutableStateFlow<T>.validationBinding(
  validationError: ((T) -> @NlsContexts.DialogMessage String?)? = null,
  validationRequests: Flow<Unit>? = null,
): ValidationBinding<T> = object : ValidationBinding<T> {
  override var valueFlow: MutableStateFlow<T> = this@validationBinding

  override val validationError: String?
    get() = validationError?.invoke(value)
  override val validationRequests: Flow<Unit>?
    get() = validationRequests
}

@ApiStatus.Internal
@RequiresEdt
fun <JC : JComponent> Cell<JC>.bindValidationOnApplyIn(cs: CoroutineScope, binding: ValidationBinding<*>): Cell<JC> {
  validationOnApply { binding.validationError?.let(::error) }

  if (binding.validationRequests != null)
    validationRequestor { callback -> cs.launchUiBindingCoroutine { binding.validationRequests?.collect { callback() } } }

  return this
}

@ApiStatus.Internal
abstract class DialogWrapperAsync(project: Project?) : DialogWrapper(project) {
  abstract suspend fun CoroutineScope.createCenterPanelAsync(): DialogPanel

  final override fun createCenterPanel(): JComponent? {
    val panel = DialogPanel(BorderLayout())

    panel.launchOnShow("${javaClass.name}#createCenterPanel") {
      val cs = this
      var integratedPanel: DialogPanel? = null
      try {
        val newPanel = cs.createCenterPanelAsync()
        withContext(NonCancellable) {
          panel.registerIntegratedPanel(newPanel)
          panel.add(newPanel, BorderLayout.CENTER)
          integratedPanel = newPanel
        }

        panel.revalidate()
        panel.repaint()

        awaitCancellation()
      }
      finally {
        integratedPanel?.let {
          panel.unregisterIntegratedPanel(it)
          panel.remove(it)
        }
      }
    }

    return panel
  }
}

