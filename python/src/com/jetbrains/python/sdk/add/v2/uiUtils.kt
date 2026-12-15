// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2

import com.intellij.python.sdk.backend.PythonInterpreterDetails
import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.observable.properties.AtomicBooleanProperty
import com.intellij.openapi.observable.properties.AtomicProperty
import com.intellij.openapi.observable.properties.ObservableMutableProperty
import com.intellij.openapi.observable.properties.ObservableProperty
import com.intellij.openapi.observable.properties.PropertyGraph
import com.intellij.openapi.observable.util.transform
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.ui.validation.DialogValidationRequestor
import com.intellij.openapi.ui.validation.WHEN_PROPERTY_CHANGED
import com.intellij.openapi.ui.validation.and
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.python.community.impl.installer.CondaInstallManager
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.fields.ExtendableTextComponent
import com.intellij.ui.components.fields.ExtendableTextField
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.RowsRange
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.components.ValidationType
import com.intellij.ui.dsl.builder.components.validationTooltip
import com.intellij.ui.dsl.builder.impl.CollapsibleTitledSeparatorImpl
import com.intellij.util.SystemProperties
import com.intellij.util.ui.JBUI
import com.jetbrains.python.PyBundle.message
import com.jetbrains.python.errorProcessing.ErrorSink
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.errorProcessing.emit
import com.jetbrains.python.onFailure
import com.jetbrains.python.parser.icons.PythonParserIcons
import com.jetbrains.python.sdk.add.v2.PythonInterpreterSelectionMethod.CREATE_NEW
import com.jetbrains.python.sdk.add.v2.PythonInterpreterSelectionMethod.SELECT_EXISTING
import com.jetbrains.python.sdk.add.v2.PythonInterpreterSelectionMode.CUSTOM
import com.jetbrains.python.sdk.add.v2.PythonSupportedEnvironmentManagers.VIRTUALENV
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnv
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvIdentity
import com.jetbrains.python.ui.badgeIcon
import kotlinx.coroutines.plus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import java.awt.Component
import java.awt.Dimension
import java.nio.file.InvalidPathException
import java.nio.file.Path
import javax.swing.JList
import javax.swing.JTextField
import javax.swing.plaf.basic.BasicComboBoxEditor
import kotlin.io.path.Path


internal fun <T> PropertyGraph.booleanProperty(dependency: ObservableProperty<T>, value: T) =
  lazyProperty { dependency.get() == value }.apply { dependsOn(dependency) { dependency.get() == value } }

class PythonNewEnvironmentDialogNavigator {
  var selectionMode: ObservableMutableProperty<PythonInterpreterSelectionMode>? = null
  lateinit var selectionMethod: ObservableMutableProperty<PythonInterpreterSelectionMethod>
  lateinit var newEnvManager: ObservableMutableProperty<PythonEnvironmentManager>
  lateinit var existingEnvManager: ObservableMutableProperty<PythonEnvironmentManager>
  lateinit var environmentManagers: () -> Collection<PythonEnvironmentManager>

  fun navigateTo(
    newMode: PythonInterpreterSelectionMode? = null,
    newMethod: PythonInterpreterSelectionMethod? = null,
    newManager: PythonEnvironmentManager? = null,
  ) {
    newMode?.let { selectionMode?.set(it) }
    newMethod?.let { method ->
      selectionMethod.set(method)
    }
    newManager?.let {
      when (newMethod) {
        CREATE_NEW -> newEnvManager.set(it)
        SELECT_EXISTING -> existingEnvManager.set(it)
        null -> null
      }
    }
  }

  // todo think about whether i need to save state in regular dialog
  fun saveLastState() {
    val properties = PropertiesComponent.getInstance()

    val mode = selectionMode?.let {
      val mode = selectionMode!!.get()
      properties.setValue(FAV_MODE, it.get().toString())
      mode
    } ?: VIRTUALENV

    if (mode == CUSTOM) {
      val method = selectionMethod.get()
      val manager = if (method == CREATE_NEW) newEnvManager.get() else existingEnvManager.get()
      properties.setValue(FAV_METHOD, method.toString())
      properties.setValue(FAV_MANAGER, if (manager is PythonSupportedEnvironmentManagers) manager.name else manager.tool.fusId.value)
    }
    else {
      // restore defaults
      properties.setValue(FAV_METHOD, CREATE_NEW.toString())
      properties.setValue(FAV_MANAGER, VIRTUALENV.toString())
    }
  }


  /**
   * Loads all fields from storage ([selectionMode] is only loaded when included into `onlyAllowedSelectionModes`)
   */
  internal fun restoreLastState(allowedInterpreterTypes: Collection<PythonInterpreterSelectionMode>) {
    val properties = PropertiesComponent.getInstance()

    val mode = loadSelectionMode(properties, allowedInterpreterTypes) ?: return
    selectionMode?.set(mode)

    if (mode == CUSTOM) {
      restoreCustomModeState(properties)
    }
  }

  private fun loadSelectionMode(
    properties: PropertiesComponent,
    allowedInterpreterTypes: Collection<PythonInterpreterSelectionMode>,
  ): PythonInterpreterSelectionMode? {
    val modeString = properties.getValue(FAV_MODE) ?: return null
    val mode = modeString.toEnumOrNull<PythonInterpreterSelectionMode>() ?: return null
    return mode.takeIf { it in allowedInterpreterTypes }
  }

  private fun restoreCustomModeState(properties: PropertiesComponent) {
    val method = loadSelectionMethod(properties) ?: return
    selectionMethod.set(method)

    val manager = loadEnvironmentManager(properties) ?: return
    when (method) {
      CREATE_NEW -> newEnvManager.set(manager)
      SELECT_EXISTING -> existingEnvManager.set(manager)
    }
  }

  private fun loadSelectionMethod(properties: PropertiesComponent): PythonInterpreterSelectionMethod? {
    val methodString = properties.getValue(FAV_METHOD) ?: return null
    return methodString.toEnumOrNull<PythonInterpreterSelectionMethod>()
  }

  private fun loadEnvironmentManager(properties: PropertiesComponent): PythonEnvironmentManager? {
    val managerString = properties.getValue(FAV_MANAGER) ?: return null
    val managers = environmentManagers()
    return managers.firstOrNull { it is PythonSupportedEnvironmentManagers && it.name == managerString }
           ?: managers.firstOrNull { it.tool.fusId.value == managerString }
  }

  private inline fun <reified T : Enum<T>> String.toEnumOrNull(): T? {
    return try {
      enumValueOf<T>(this)
    }
    catch (_: IllegalArgumentException) {
      thisLogger().debug("Failed to convert '$this' to ${T::class.simpleName}")
      null
    }
  }

  companion object {
    const val FAV_MODE = "python.new.interpreter.fav.mode"
    const val FAV_METHOD = "python.new.interpreter.fav.method"
    const val FAV_MANAGER = "python.new.interpreter.fav.manager"
  }
}


internal fun <P : PathHolder> SimpleColoredComponent.customizeForPythonInterpreter(
  isLoading: Boolean,
  interpreter: PythonSelectableInterpreter<P>?,
  validation: ValidationInfo? = null,
) {
  when {
    isLoading -> {
      append(message("sdk.create.custom.hatch.environment.loading"), SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES)
      return
    }
    interpreter == null -> {
      append(message("sdk.create.custom.existing.error.no.interpreters.to.select"), SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES)
      return
    }
  }

  when (interpreter) {
    is DetectedSelectableInterpreter, is ManuallyAddedSelectableInterpreter -> {
      icon = IconLoader.getTransparentIcon(interpreter.ui?.icon ?: PythonParserIcons.PythonFile)
      val title = interpreter.ui?.toolName ?: if (interpreter.isBase) {
        message("sdk.rendering.detected.grey.text.system")
      }
      else {
        message("sdk.rendering.detected.grey.text.venv")
      }
      append(String.format("Python %-4s", interpreter.pythonInfo.languageLevel))
      append(" (" + replaceHomePathToTilde(interpreter.homePath.toStringPossiblyMRFS()) + ") $title", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
    }
    is InstallableSelectableInterpreter -> {
      icon = AllIcons.Actions.Download
      append(interpreter.installableSdk.name)
      append(" " + message("sdk.rendering.installable.grey.text"), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
    }
    is ExistingSelectableInterpreter -> {
      icon = PythonParserIcons.PythonFile
      // A broken interpreter has no recorded version.
      val pythonInterpreter = interpreter.pythonInterpreterWrapper.pythonInterpreter
      append(PythonInterpreterDetails.getInstance(pythonInterpreter.project).version(pythonInterpreter) ?: "broken interpreter")
      append(" " + replaceHomePathToTilde(interpreter.homePath.toStringPossiblyMRFS()), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
    }
  }

  if (validation != null) {
    icon?.let { base -> icon = interpreterBadgeIcon(base, warning = validation.warning) }
  }
}

/**
 * Decorates an interpreter icon with a small corner badge: a warning mark for non-blocking warnings,
 * or an error mark for blocking errors.
 */
private fun interpreterBadgeIcon(icon: javax.swing.Icon, warning: Boolean): javax.swing.Icon =
  badgeIcon(icon, if (warning) AllIcons.General.Warning else AllIcons.General.Error)

private val userHomePath = lazy {
  try {
    Path(SystemProperties.getUserHome()).normalize()
  }
  catch (_: InvalidPathException) {
    null
  }
}

/**
 * Replaces [userHomePath] in  [sdkHomePath] to `~`
 * Use [com.jetbrains.python.PathShortener] instead
 */
@ApiStatus.Internal
@Deprecated("Use PathShorter")
fun replaceHomePathToTilde(sdkHomePath: @NonNls String): @NlsSafe String {
  try {
    val path = Path(sdkHomePath.trim()).normalize()
    userHomePath.value?.let { homePath ->
      if (path.startsWith(homePath)) {
        return "~${homePath.fileSystem.separator}" + homePath.relativize(path).normalize().toString()
      }
    }
    return path.toString()
  }
  catch (_: InvalidPathException) {
    return sdkHomePath.trim()
  }
}


class PythonSdkComboBoxListCellRenderer<P : PathHolder>(
  val isLoading: () -> Boolean,
  private val validator: ((PythonSelectableInterpreter<*>) -> ValidationInfo?)? = null,
) : ColoredListCellRenderer<PythonSelectableInterpreter<P>?>() {

  override fun getListCellRendererComponent(
    list: JList<out PythonSelectableInterpreter<P>?>?,
    value: PythonSelectableInterpreter<P>?,
    index: Int,
    selected: Boolean,
    hasFocus: Boolean,
  ): Component {
    return super.getListCellRendererComponent(list, value, index, selected, hasFocus)
  }

  override fun customizeCellRenderer(
    list: JList<out PythonSelectableInterpreter<P>?>,
    value: PythonSelectableInterpreter<P>?,
    index: Int,
    selected: Boolean,
    hasFocus: Boolean,
  ) {
    val validation = if (value != null) validator?.invoke(value) else null
    customizeForPythonInterpreter(isLoading.invoke(), value, validation)
  }
}

class CondaEnvComboBoxListCellRenderer : ColoredListCellRenderer<PyCondaEnv>() {
  @Suppress("HardCodedStringLiteral")
  override fun customizeCellRenderer(list: JList<out PyCondaEnv>, value: PyCondaEnv?, index: Int, selected: Boolean, hasFocus: Boolean) {
    when (val identity = value?.envIdentity) {
      is PyCondaEnvIdentity.NamedEnv -> append(identity.userReadableName)
      is PyCondaEnvIdentity.UnnamedEnv -> append(identity.envPath)
      else -> append("")
    }
  }
}


class PythonEnvironmentComboBoxRenderer : ColoredListCellRenderer<Any>() {
  override fun customizeCellRenderer(list: JList<out Any>, value: Any, index: Int, selected: Boolean, hasFocus: Boolean) {
    when (value) {
      is PythonEnvironmentManager -> {
        icon = value.icon
        append(value.displayName)
      }
      is PythonInterpreterCreationTargets -> {
        icon = value.icon
        append(message(value.nameKey))
      }
    }

  }
}

internal fun <P : PathHolder> Panel.pythonInterpreterComboBox(
  fileSystem: FileSystem<P>,
  title: @Nls String,
  selectedSdkProperty: ObservableMutableProperty<PythonSelectableInterpreter<P>?>, // todo not sdk
  validationRequestor: DialogValidationRequestor,
  onPathSelected: suspend (P) -> PyResult<PythonSelectableInterpreter<P>>,
  /**
   * Optional extra validation for the selected interpreter, e.g. to reject base pythons the created
   * environment cannot support. Return an error [ValidationInfo] to invalidate the field (which also
   * disables the dialog's action button and badges the icon), a warning ([ValidationInfo.asWarning]) for
   * a non-blocking hint, or `null` if the selection is acceptable. Defaults to no extra check.
   */
  additionalValidation: ((PythonSelectableInterpreter<*>) -> ValidationInfo?)? = null,
  customizer: RowsRange.() -> Unit = {},
): PythonInterpreterComboBox<P> {
  val comboBox = PythonInterpreterComboBox(onPathSelected, fileSystem, ErrorSink(), additionalValidation)
    .apply {
      setBusy(true)
    }

  rowsRange {
    row(title) {
      cell(comboBox)
        .bindItem(selectedSdkProperty)
        .applyToComponent {
          isEditable = true
        }
        .validationRequestor(
          validationRequestor
            and WHEN_PROPERTY_CHANGED(selectedSdkProperty)
            and WHEN_PROPERTY_CHANGED(comboBox.isLoading)
        )
        .validationInfo {
          val selected = selectedSdkProperty.get()
          when {
            !it.isVisible -> null
            it.isLoading.get() -> ValidationInfo(message("python.add.sdk.panel.wait"))
            selected == null -> ValidationInfo("")
            // Only gate the action button here (empty, silent error); the human-readable text is rendered
            // inline below the field via validationTooltip. Warnings don't gate, so return null.
            else -> additionalValidation?.invoke(selected)?.takeIf { vi -> !vi.warning }?.let { ValidationInfo("") }
          }
        }
        .align(Align.FILL)
    }

    if (additionalValidation != null) {
      val errorMessage = AtomicProperty("")
      val warningMessage = AtomicProperty("")
      fun refreshValidationMessages() {
        val info = selectedSdkProperty.get()?.let(additionalValidation)
        errorMessage.set(if (info != null && !info.warning) info.message else "")
        warningMessage.set(if (info != null && info.warning) info.message else "")
      }
      selectedSdkProperty.afterChange { refreshValidationMessages() }
      refreshValidationMessages()

      // An external-link "Learn more" per tooltip (a Swing component can't be shared) opening the supported-versions docs.
      fun versionsHelpLink() = ActionLink(message("sdk.create.python.versions.help.link")) {
        BrowserUtil.browse(message("sdk.create.python.versions.help.url"))
      }.apply { setExternalLinkIcon() }

      row("") {
        validationTooltip(errorMessage, firstActionLink = versionsHelpLink(), validationType = ValidationType.ERROR, inline = true).align(Align.FILL)
      }.visibleIf(errorMessage.transform { it.isNotEmpty() })
      row("") {
        validationTooltip(warningMessage, firstActionLink = versionsHelpLink(), validationType = ValidationType.WARNING, inline = true).align(Align.FILL)
      }.visibleIf(warningMessage.transform { it.isNotEmpty() })
    }
  }.also { customizer(it) }

  return comboBox
}

internal class PythonInterpreterComboBox<P : PathHolder>(
  val onPathSelected: suspend (P) -> PyResult<PythonSelectableInterpreter<P>>,
  val fileSystem: FileSystem<P>,
  private val errorSink: ErrorSink,
  interpreterValidator: ((PythonSelectableInterpreter<*>) -> ValidationInfo?)? = null,
) : ComboBox<PythonSelectableInterpreter<P>?>() {
  val isLoading: ObservableMutableProperty<Boolean> = AtomicBooleanProperty(true)

  /** The directory where the chooser of the browse button opens. Without it, the chooser opens in the home directory of the user. */
  @Volatile
  var browseStartDir: Path? = null

  init {
    renderer = PythonSdkComboBoxListCellRenderer({ isLoading.get() }, interpreterValidator)
    preferredSize = preferredSize.withAdjustedWidth
    val newOnPathSelected: (String) -> Unit = { rawPath ->
      runWithModalProgressBlocking(ModalTaskOwner.guess(), message("python.sdk.validating.environment")) {
        val pathOnFileSystem = fileSystem.parsePath(rawPath).onFailure { error ->
          errorSink.emit(error)
        }.successOrNull

        val interpreter = pathOnFileSystem?.let { selectedPath ->
          val pythonBinaryPath = fileSystem.resolvePythonBinary(selectedPath) ?: selectedPath
          onPathSelected(pythonBinaryPath).onFailure { error -> errorSink.emit(error) }.successOrNull
        }

        interpreter?.let { interpreter ->
          require(isEditable) {
            "works only with editable combobox because it doesn't reject non-listed items (the list will be updated later via coroutine)"
          }
          selectedItem = interpreter
        }
      }
    }
    editor = ComboBoxWithBrowseButtonEditor(this, fileSystem, message("sdk.select.path"), interpreterValidator, { browseStartDir },
                                            newOnPathSelected)
  }

  fun initialize(scope: CoroutineScope, flow: Flow<List<PythonSelectableInterpreter<P>>?>) {
    flow.onEach { interpreters ->
      if (interpreters == null) {
        setBusy(true)
        return@onEach
      }

      val selectedItemReminder = selectedItem
      removeAllItems()
      interpreters.forEach(this::addItem)
      selectedItemReminder?.let { selectedItem = it }

      setBusy(false)
      isLoading.set(false)
    }.launchIn(scope + Dispatchers.EDT)
  }

  // Both these methods are abstraction leakage and should be rewritten

  fun setBusy(busy: Boolean) {
    (editor as ComboBoxWithBrowseButtonEditor<*>).setBusy(busy)
  }

}

/**
 * Note. Here [ExtendableTextComponent.Extension] is used to display animated loader icon. This approach requires [ExtendableTextComponent]
 * to be rendered as the combobox context. When a [ComboBox] is configured as non-editable then an [ComboBox.renderer] is used to render the
 * selected item. And rendering [ComboBox] with [javax.swing.ListCellRenderer] does not support displaying animations. To work this problem
 * around [ComboBox] is made "editable" (and "disabled", what prevents changes) while displaying loader icon, and returned to its initial
 * state afterward.
 *
 * @param makeTemporaryEditable if the property is set then [this] ComboBox is made temporary editable while displaying
 *                              animated loader icon
 */
internal fun ComboBox<*>.displayLoaderWhen(
  loading: Flow<Boolean>,
  makeTemporaryEditable: Boolean = false,
  scope: CoroutineScope,
) {
  scope.launch(start = CoroutineStart.UNDISPATCHED) {
    loading.collectLatest { currentValue ->
      withContext(Dispatchers.EDT) {
        if (currentValue) displayLoader(makeTemporaryEditable) else hideLoader(makeTemporaryEditable)
      }
    }
  }
}

internal fun <T, C : ComboBox<T>> Cell<C>.withExtendableTextFieldEditor(): Cell<C> =
  applyToComponent {
    if (editor.editorComponent !is ExtendableTextField) {
      editor = object : BasicComboBoxEditor() {
        override fun createEditorComponent(): JTextField = ExtendableTextField().apply { border = null }
      }
    }
  }

private fun ComboBox<*>.displayLoader(makeTemporaryEditable: Boolean) {
  if (makeTemporaryEditable) {
    isEditable = true
  }
  isEnabled = false
  (editor.editorComponent as? ExtendableTextComponent)?.installLoadingExtension()
}

private fun ComboBox<*>.hideLoader(restoreNonEditableState: Boolean) {
  if (restoreNonEditableState) {
    isEditable = false
  }
  isEnabled = true
  (editor.editorComponent as? ExtendableTextComponent)?.removeLoadingExtension()
}

private val loaderExtension = ExtendableTextComponent.Extension.create(AnimatedIcon.Default.INSTANCE, null, null)

private fun ExtendableTextComponent.installLoadingExtension() {
  addExtension(loaderExtension)
}

private fun ExtendableTextComponent.removeLoadingExtension() {
  removeExtension(loaderExtension)
}

internal fun <P : PathHolder> createInstallCondaFix(model: PythonAddInterpreterModel<P>): ActionLink? {
  if (!model.fileSystem.isLocal) return null

  return ActionLink(message("sdk.create.custom.venv.install.fix.title", "Miniconda")) {
    CondaInstallManager.installLatest(null)
    runWithModalProgressBlocking(ModalTaskOwner.guess(), message("sdk.create.custom.venv.progress.title.detect.executable")) {
      model.condaViewModel.toolValidator.autodetectExecutable()
    }
  }
}

/**
 * A dimension with adjusted width that fits the container as calculated by [JBUI.size]. The height remains unchanged, not to affect the
 * scaling applied by the zoom setting.
 */
internal val Dimension.withAdjustedWidth: Dimension
  get() =
    Dimension(JBUI.size(this).width, height)

/**
 * The collapsed "Advanced settings" rows of a page that creates an environment. Unlike `collapsibleGroup`, which builds a
 * grid of its own, the rows stay in the grid of this panel, so their labels and fields line up with the rows above.
 */
internal fun Panel.advancedSettings(init: Panel.() -> Unit): RowsRange {
  val separator = CollapsibleTitledSeparatorImpl(message("sdk.create.custom.venv.advanced")).apply { expanded = false }
  row { cell(separator).align(AlignX.FILL) }.topGap(TopGap.MEDIUM)
  return rowsRange(init).visibleIf(separator.expandedProperty)
}
