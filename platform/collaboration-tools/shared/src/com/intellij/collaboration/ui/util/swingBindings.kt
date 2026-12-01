// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.util

import com.intellij.collaboration.async.ComputedListChange
import com.intellij.collaboration.async.changesFlow
import com.intellij.collaboration.async.collectScoped
import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.ui.ComboBoxWithActionsModel
import com.intellij.collaboration.ui.setContentPreservingFocus
import com.intellij.collaboration.ui.setHtmlBody
import com.intellij.collaboration.ui.setItems
import com.intellij.openapi.application.EdtImmediate
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.CollectionListModel
import com.intellij.ui.MutableCollectionComboBoxModel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBTextField
import com.intellij.ui.components.panels.Wrapper
import com.intellij.ui.dsl.builder.Cell
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.launchOnShow
import com.intellij.vcs.ui.ProgressStripe
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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
import javax.swing.JTextField
import javax.swing.JToggleButton
import javax.swing.ListModel
import javax.swing.border.Border
import javax.swing.event.ChangeEvent
import javax.swing.event.ChangeListener
import javax.swing.event.ListDataEvent
import javax.swing.event.ListDataListener
import javax.swing.text.JTextComponent

/**
 * Binds the state of the combo box model with the given items and selection states,
 * and gives each new selection of the model to [onSelected].
 */
@RequiresEdt
fun <T : Any> MutableCollectionComboBoxModel<T>.bindIn(
  scope: CoroutineScope,
  items: StateFlow<Collection<T>>,
  selectionState: StateFlow<T?>,
  sortComparator: Comparator<T>,
  onSelected: (T?) -> Unit,
) {
  scope.launchNow {
    items.collect {
      setItems(it.sortedWith(sortComparator))
    }
  }
  addSelectionChangeListenerIn(scope) {
    @Suppress("UNCHECKED_CAST")
    onSelected(selectedItem as? T)
  }
  scope.launchNow {
    selectionState.collect { item ->
      if (selectedItem != item) {
        selectedItem = item
      }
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
  scope.launchNow {
    items.collect {
      val sortedItems = it.sortedWith(sortComparator)
      this@bindIn.items = sortedItems
      if (!sortedItems.contains(selectionState.value)) {
        onSelected(sortedItems.firstOrNull())
      }
    }
  }
  addSelectionChangeListenerIn(scope) {
    onSelected(selectedItem?.wrappee)
  }
  scope.launchNow {
    selectionState.collect { item ->
      if (selectedItem?.wrappee != item) {
        selectedItem = item?.let { ComboBoxWithActionsModel.Item.Wrapper(it) }
      }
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

  scope.launchNow {
    actions.collect {
      this@bindIn.actions = it
    }
  }
}

private fun <T> ComboBoxModel<T>.addSelectionChangeListenerIn(scope: CoroutineScope, listener: () -> Unit) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    visibilityFlow.collect {
      isVisible = it
    }
  }
}

@RequiresEdt
fun JComponent.bindEnabledIn(scope: CoroutineScope, enabledFlow: StateFlow<Boolean>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    enabledFlow.collect {
      isEnabled = it
    }
  }
}

@RequiresEdt
fun JComponent.bindDisabledIn(scope: CoroutineScope, disabledFlow: StateFlow<Boolean>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    disabledFlow.collect {
      isEnabled = !it
    }
  }
}

@RequiresEdt
fun JComponent.bindBorderIn(scope: CoroutineScope, borderFlow: StateFlow<Border>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    borderFlow.collect {
      border = it
    }
  }
}

@RequiresEdt
fun JComponent.bindBackgroundIn(scope: CoroutineScope, backgroundFlow: StateFlow<Color>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    backgroundFlow.collect {
      background = it
    }
  }
}

@RequiresEdt
fun JComponent.bindTooltipTextIn(scope: CoroutineScope, tooltipTextFlow: StateFlow<@Nls String>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    tooltipTextFlow.collect {
      toolTipText = it
    }
  }
}

@RequiresEdt
fun JTextComponent.bindTextIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    textFlow.collect {
      if (text != it) {
        text = it
      }
    }
  }
}

@RequiresEdt
fun JTextComponent.bindTextIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>, onTextChange: (String) -> Unit) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    textFlow.collect {
      text = it
      // JDK bug JBR-2256 - need to force height recalculation
      setSize(Int.MAX_VALUE / 2, Int.MAX_VALUE / 2)
    }
  }
}

@RequiresEdt
fun JEditorPane.bindTextHtmlIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    textFlow.collect {
      setHtmlBody(it)
    }
  }
}

@RequiresEdt
fun JLabel.bindTextIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    textFlow.collect {
      text = it
    }
  }
}

@RequiresEdt
fun JLabel.bindIconIn(scope: CoroutineScope, iconFlow: StateFlow<Icon?>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    iconFlow.collect {
      icon = it
    }
  }
}

@RequiresEdt
fun JButton.bindTextIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    textFlow.collect {
      text = it
    }
  }
}

@RequiresEdt
fun Action.bindTextIn(scope: CoroutineScope, textFlow: StateFlow<@Nls String>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    textFlow.collect {
      putValue(Action.NAME, it)
    }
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
  cs.launch(Dispatchers.EdtImmediate + CoroutineName("Text binding for $this")) {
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
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    enabledFlow.collect {
      isEnabled = it
    }
  }
}

@RequiresEdt
fun Wrapper.bindContentIn(scope: CoroutineScope, contentFlow: StateFlow<JComponent?>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    contentFlow.collect {
      setContent(it)
      repaint()
    }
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
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    bindContentImpl(dataFlow, defaultComponent, componentFactory)
  }
}

@RequiresEdt
fun <D> Wrapper.bindContentIn(
  scope: CoroutineScope, dataFlow: StateFlow<D>,
  componentFactory: CoroutineScope.(D) -> JComponent?,
) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    loadingFlow.collect {
      if (it) startLoadingImmediately() else stopLoading()
    }
  }
}

@RequiresEdt
fun <T> JBList<T>.bindBusyIn(scope: CoroutineScope, busyFlow: StateFlow<Boolean>) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    busyFlow.collect { isBusy ->
      setPaintBusy(isBusy)
    }
  }
}

@RequiresEdt
fun <D> JPanel.bindChildIn(
  scope: CoroutineScope, dataFlow: StateFlow<D>,
  constraints: Any? = null, index: Int? = null,
  componentFactory: CoroutineScope.(D) -> JComponent?,
) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
 * Binds the selection of the button to [isSelected] and gives each other change of the selection to [onSelected].
 * A change that the binding applies does not go to [onSelected].
 */
@RequiresEdt
fun JToggleButton.bindSelectedIn(scope: CoroutineScope, isSelected: StateFlow<Boolean>, onSelected: (selected: Boolean) -> Unit) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
fun Cell<JToggleButton>.bindSelectedIn(
  scope: CoroutineScope,
  isSelected: StateFlow<Boolean>,
  onSelected: (selected: Boolean) -> Unit,
): Cell<JToggleButton> =
  applyToComponent {
    bindSelectedIn(scope, isSelected, onSelected)
  }

@RequiresEdt
fun <T> ComboBoxModel<T>.bindSelectedItemIn(scope: CoroutineScope, flow: StateFlow<T?>, onSelected: (T?) -> Unit) {
  @Suppress("UNCHECKED_CAST")
  addSelectionChangeListenerIn(scope) { onSelected(selectedItem as T?) }

  scope.launchNow {
    flow.collect {
      selectedItem = it
    }
  }
}

@RequiresEdt
fun Cell<JBTextField>.bindTextIn(cs: CoroutineScope, flow: StateFlow<String>, onTextChange: (String) -> Unit): Cell<JBTextField> =
  applyToComponent {
    this@applyToComponent.bindTextIn(cs, flow, onTextChange)
  }

@RequiresEdt
fun Cell<ComboBox<String>>.bindComboBoxTextIn(
  cs: CoroutineScope,
  flow: StateFlow<String>,
  onTextChange: (String) -> Unit,
): Cell<ComboBox<String>> =
  applyToComponent {
    val editorField = editor.editorComponent as? JTextField ?: return@applyToComponent
    editorField.bindTextIn(cs, flow, onTextChange)
  }

@RequiresEdt
fun <T> Cell<ComboBox<T>>.bindSelectedItemIn(scope: CoroutineScope, flow: StateFlow<T?>, onSelected: (T?) -> Unit): Cell<ComboBox<T>> =
  applyToComponent {
    model.bindSelectedItemIn(scope, flow, onSelected)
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
  cs.launchNow {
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
    validationRequestor { callback -> cs.launchNow { binding.validationRequests?.collect { callback() } } }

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

