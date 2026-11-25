// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.move.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.util.DirectoryChooser
import com.intellij.ide.util.TreeJavaClassChooserDialog
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.observable.properties.AtomicBooleanProperty
import com.intellij.openapi.observable.properties.AtomicProperty
import com.intellij.openapi.observable.properties.MutableBooleanProperty
import com.intellij.openapi.observable.properties.ObservableProperty
import com.intellij.openapi.observable.properties.PropertyGraph
import com.intellij.openapi.observable.util.and
import com.intellij.openapi.observable.util.equalsTo
import com.intellij.openapi.observable.util.operation
import com.intellij.openapi.observable.util.transform
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDirectory
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.ui.PackageNameReferenceEditorCombo
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.RecentsManager
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.bind
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.toMutableProperty
import com.intellij.util.concurrency.AppExecutorUtil
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.base.util.projectScope
import org.jetbrains.kotlin.idea.base.util.restrictToKotlinSources
import org.jetbrains.kotlin.idea.core.getImplicitPackagePrefix
import org.jetbrains.kotlin.idea.core.isInSourceWithoutDirectoryPackage
import org.jetbrains.kotlin.idea.core.util.toPsiDirectory
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveTargetDescriptor
import org.jetbrains.kotlin.idea.refactoring.ui.KotlinDestinationFolderComboBox
import org.jetbrains.kotlin.idea.refactoring.ui.KotlinFileChooserDialog
import org.jetbrains.kotlin.idea.util.sourceRoot
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import javax.swing.JComponent
import javax.swing.event.DocumentEvent

sealed class K2MoveTargetModel(
    protected val observableUiSettings: ObservableUiSettings
) : K2TargetModelObservableSettings {
    init {
        observableUiSettings.registerK2TargetModelSettings(this)
    }

    abstract val directory: PsiDirectory

    abstract val pkgName: FqName

    abstract val explicitPkgMoveFqName: FqName?

    /**
     * Creates a [K2MoveTargetDescriptor] from this model.
     * @param kmpSourceRoot source KMP directory that corresponds to the base [directory] in a different source set.
     * `null` for non expect-actual moves.
     */
    abstract fun toDescriptor(kmpSourceRoot: PsiDirectory? = null): K2MoveTargetDescriptor

    abstract fun buildPanel(panel: Panel, onError: (String?, JComponent) -> Unit, revalidateButtons: () -> Unit)

    /**
     * The component that gets the focus when the dialog opens.
     * It's used by the main dialog to set focus on the target package when possible.
     */
    internal abstract val preferredFocusedComponent: JComponent?

    @ApiStatus.Internal
    abstract class SourceDirectoryChooser(
        override var pkgName: FqName,
        override var directory: PsiDirectory,
        override val explicitPkgMoveFqName: FqName?,
        observableUiSettings: ObservableUiSettings,
    ) : K2MoveTargetModel(observableUiSettings) {
        private val initialDirectory = directory

        protected lateinit var pkgChooser: PackageNameReferenceEditorCombo

        protected lateinit var destinationChooser: KotlinDestinationFolderComboBox

        private val isPkgWarningShown: MutableBooleanProperty = AtomicBooleanProperty(isMoveToExplicitPackage())

        override val preferredFocusedComponent: JComponent?
            get() = pkgChooser.takeIf { it.isEnabled }?.childComponent

        protected fun Panel.installPkgChooser(onError: (String?, JComponent) -> Unit, revalidateButtons: () -> Unit) {
            val project = directory.project
            row(KotlinBundle.message("label.text.package")) {
                pkgChooser = cell(
                    PackageNameReferenceEditorCombo(
                        "",
                        project,
                        RECENT_PACKAGE_KEY,
                        RefactoringBundle.message("choose.destination.package")
                    )
                ).align(AlignX.FILL).resizableColumn().component.apply {
                    setTextFieldPreferredWidth(PREFERED_TEXT_WIDTH)
                }
                pkgChooser.prependItem(pkgName.asString())
            }
            row("") {
                icon(AllIcons.General.Warning).align(AlignX.LEFT).gap(RightGap.SMALL)
                label(RefactoringBundle.message(
                    "create.explicit.package.warning", explicitPkgMoveFqName?.asString().orEmpty()
                ))
            }.visibleIf(isPkgWarningShown)

            row(KotlinBundle.message("label.text.destination")) {
                destinationChooser = cell(object : KotlinDestinationFolderComboBox() {
                    override fun getTargetPackage(): String {
                        val dirImplicitPackagePrefix = directory.getImplicitPackagePrefix()?.asString().orEmpty()
                        return pkgChooser.text.removePrefix(dirImplicitPackagePrefix).removePrefix(".")
                    }
                }).align(AlignX.FILL).component.apply {
                    setTextFieldPreferredWidth(PREFERED_TEXT_WIDTH)
                }
            }

            destinationChooser.comboBox.addPropertyChangeListener { // Invoked from package chooser update
                if (it.propertyName != "model") return@addPropertyChangeListener
                pkgName = FqName(pkgChooser.text)
                RecentsManager.getInstance(project).registerRecentEntry(RECENT_PACKAGE_KEY, pkgChooser.text)
                updateDirectory(onError, revalidateButtons)
                updateExplicitPackageWarningVisibility()
            }
            destinationChooser.comboBox.addActionListener {
                updateDirectory(onError, revalidateButtons)
                updateExplicitPackageWarningVisibility()
            }
            destinationChooser.setData(project, directory, { s -> onError(s, destinationChooser) }, pkgChooser.childComponent)
        }

        protected open fun updateDirectory(onError: (String?, JComponent) -> Unit, revalidateButtons: () -> Unit) {
            val project = directory.project
            val selected = destinationChooser.comboBox.selectedItem as? DirectoryChooser.ItemWrapper
            if (initialDirectory.isInSourceWithoutDirectoryPackage()) {
                val selectedDirectory = selected?.takeIf { it != DirectoryChooser.ItemWrapper.NULL }?.directory
                ReadAction.nonBlocking<PsiDirectory> {
                    // The chooser builds its items from the package path, so an item in the same source root selects no real directory.
                    val fileIndex = ProjectFileIndex.getInstance(project)
                    val initialSourceRoot = fileIndex.getSourceRootForFile(initialDirectory.virtualFile)
                    selectedDirectory?.takeIf { fileIndex.getSourceRootForFile(it.virtualFile) != initialSourceRoot } ?: initialDirectory
                }.finishOnUiThread(ModalityState.stateForComponent(destinationChooser)) { targetDirectory ->
                    directory = targetDirectory
                }.submit(AppExecutorUtil.getAppExecutorService())
            } else if (selected == null || selected == DirectoryChooser.ItemWrapper.NULL) {
                ReadAction.nonBlocking<PsiDirectory> {
                    val projectIndex = ProjectFileIndex.getInstance(project)
                    projectIndex.getSourceRootForFile(initialDirectory.virtualFile)?.toPsiDirectory(project) ?: initialDirectory
                }.finishOnUiThread(ModalityState.stateForComponent(destinationChooser)) { rootDir ->
                    directory = rootDir
                }.submit(AppExecutorUtil.getAppExecutorService())
            } else {
                directory = selected.directory ?: directory
            }
            revalidateButtons()
        }

        private fun updateExplicitPackageWarningVisibility() {
            isPkgWarningShown.set(isMoveToExplicitPackage())
        }

        private companion object {
            const val RECENT_PACKAGE_KEY = "K2MoveDeclarationsDialog.RECENT_PACKAGE_KEY"

            const val PREFERED_TEXT_WIDTH = 40
        }
    }

    open class SourceDirectory(
        pkgName: FqName,
        directory: PsiDirectory,
        explicitPkgMoveFqName: FqName?,
        observableUiSettings: ObservableUiSettings,
    ) : SourceDirectoryChooser(pkgName, directory, explicitPkgMoveFqName, observableUiSettings) {
        override fun toDescriptor(kmpSourceRoot: PsiDirectory?): K2MoveTargetDescriptor.Directory {
            return K2MoveTargetDescriptor.Directory(
                pkgName = pkgName,
                baseDirectory = kmpSourceRoot ?: directory,
                isMoveToExplicitPackage = isMoveToExplicitPackage(),
            )
        }

        override fun buildPanel(panel: Panel, onError: (String?, JComponent) -> Unit, revalidateButtons: () -> Unit) {
            panel.installPkgChooser(onError, revalidateButtons)
        }

        override val sourceSetSuffix: ObservableProperty<String?>
            get() = ConstantObservableProperty(null)
    }

    @ApiStatus.Internal
    abstract class FileChooser(
        @set:ApiStatus.Internal
        var fileName: String,
        pkg: FqName,
        directory: PsiDirectory,
        explicitPkgMoveFqName: FqName?,
        observableUiSettings: ObservableUiSettings,
    ) : SourceDirectoryChooser(pkg, directory, explicitPkgMoveFqName, observableUiSettings) {

        private var selectedFile: KtFile? = null
        private val mppSuffixObservableProperty: AtomicProperty<String?> =
            AtomicProperty(findSourceSetStemInFileName(fileName))

        override fun updateDirectory(onError: (String?, JComponent) -> Unit, revalidateButtons: () -> Unit) {
            super.updateDirectory(onError, revalidateButtons)
            val selectedFile = selectedFile
            if (selectedFile != null && selectedFile.packageFqName != pkgName) {
                onError("Existing file package does not match selected package", pkgChooser)
            } else {
                onError(null, pkgChooser)
            }
        }

        protected lateinit var fileChooser: TextFieldWithBrowseButton
        protected fun Row.installFileChooser(onError: (String?, JComponent) -> Unit, revalidateButtons: () -> Unit) {
            val project = directory.project
            fileChooser = cell(TextFieldWithBrowseButton()).align(AlignX.FILL).component
            fileChooser.text = fileName
            fileChooser.addActionListener {
                val dialog = KotlinFileChooserDialog(
                    KotlinBundle.message("text.choose.containing.file"),
                    project,
                    project.projectScope().restrictToKotlinSources(),
                    null
                )
                dialog.showDialog()
                selectedFile = if (dialog.isOK) dialog.selected else null
                selectedFile?.let { selectedFile ->
                    fileChooser.text = selectedFile.name
                    pkgChooser.prependItem(selectedFile.packageFqName.asString())
                    ReadAction.nonBlocking<VirtualFile> {
                        ProjectFileIndex.getInstance(project).getSourceRootForFile(selectedFile.virtualFile)
                    }.finishOnUiThread(ModalityState.stateForComponent(destinationChooser)) { root ->
                        destinationChooser.selectRoot(project, root)
                    }.submit(AppExecutorUtil.getAppExecutorService())
                }
            }
            fileChooser.addDocumentListener(object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) {
                    fileName = fileChooser.text
                    if (!fileName.isValidKotlinFile()) {
                        onError(KotlinBundle.message("refactoring.move.non.kotlin.file"), fileChooser)
                    } else {
                        onError(null, fileChooser)
                    }
                    mppSuffixObservableProperty.set(findSourceSetStemInFileName(fileName))
                    revalidateButtons()
                }
            })
        }

        override val sourceSetSuffix: ObservableProperty<String?>
            get() = mppSuffixObservableProperty

        private fun findSourceSetStemInFileName(fileName: String): String? {
            val sourceRootVirtualFile = directory.sourceRoot ?: return null
            val sourceRootPsiDir = sourceRootVirtualFile.toPsiDirectory(directory.project) ?: return null
            val suffix = findSourceSetNameStem(sourceRootPsiDir)
            return if (fileName.endsWith(".$suffix.kt")) suffix else null
        }
    }

    class File(
        fileName: String,
        pkg: FqName,
        directory: PsiDirectory,
        explicitPkgMoveFqName: FqName?,
        observableUiSettings: ObservableUiSettings,
    ) : FileChooser(fileName, pkg, directory, explicitPkgMoveFqName, observableUiSettings) {
        override fun toDescriptor(kmpSourceRoot: PsiDirectory?): K2MoveTargetDescriptor.File =
            K2MoveTargetDescriptor.File(
                fileName = fileName,
                pkgName = pkgName,
                baseDirectory = kmpSourceRoot ?: directory,
                isMoveToExplicitPackage = isMoveToExplicitPackage(),
            )

        override fun buildPanel(panel: Panel, onError: (String?, JComponent) -> Unit, revalidateButtons: () -> Unit) {
            panel.installPkgChooser(onError, revalidateButtons)
            panel.row {
                installFileChooser(onError, revalidateButtons)
            }
        }
    }

    class Declarations(
        defaultDirectory: PsiDirectory,
        defaultPkgName: FqName,
        defaultFileName: String,
        observableUiSettings: ObservableUiSettings,
    ) : FileChooser(defaultFileName, defaultPkgName, defaultDirectory, explicitPkgMoveFqName = null, observableUiSettings) {
        private val propertyGraph = PropertyGraph()

        private val destinationClassProperty = propertyGraph.property<KtClassOrObject?>(null)
        internal var destinationClass: KtClassOrObject? by destinationClassProperty

        private val destinationTargetProperty = propertyGraph.property<MoveTargetType>(MoveTargetType.FILE)
        internal var destinationTargetType: MoveTargetType by destinationTargetProperty

        private lateinit var classChooser: TextFieldWithBrowseButton

        internal enum class MoveTargetType {
            FILE, CLASS
        }

        override fun toDescriptor(kmpSourceRoot: PsiDirectory?): K2MoveTargetDescriptor.Declaration<*> {
            val selectedClass = destinationClass
            return if (destinationTargetType == MoveTargetType.CLASS && selectedClass != null) {
                K2MoveTargetDescriptor.ClassOrObject(selectedClass)
            } else {
                val fileNameWithKmpSuffixHandled = findFileNameWithSourceSetStemSuffix(fileName, kmpSourceRoot)
                K2MoveTargetDescriptor.File(fileNameWithKmpSuffixHandled, pkgName, kmpSourceRoot ?: directory)
            }
        }

        private fun canSelectClass(clazz: PsiClass): Boolean {
            return (clazz as? KtLightClass)?.kotlinOrigin != null
        }

        private fun Row.installClassTargetChooser(onError: (String?, JComponent) -> Unit, revalidateButtons: () -> Unit) {
            val project = directory.project
            classChooser = cell(TextFieldWithBrowseButton()).align(AlignX.FILL).component
            classChooser.isEnabled = destinationTargetType == MoveTargetType.CLASS
            classChooser.text = ""

            classChooser.addActionListener {
                val chooser = TreeJavaClassChooserDialog(
                    RefactoringBundle.message("choose.destination.class"),
                    project,
                    project.projectScope().restrictToKotlinSources(),
                    ::canSelectClass,
                    null,
                    null,
                    true
                )
                chooser.showDialog()
                destinationClass = chooser.selected?.unwrapped as? KtClassOrObject
                classChooser.text = destinationClass?.fqName?.asString() ?: ""
                revalidateButtons()
            }
            classChooser.addDocumentListener(object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) {
                    ReadAction.nonBlocking<PsiClass> {
                        JavaPsiFacade
                            .getInstance(project)
                            .findClass(classChooser.text, project.projectScope())
                    }.finishOnUiThread(ModalityState.stateForComponent(classChooser)) { selectedClass ->
                        destinationClass = selectedClass?.unwrapped as? KtClassOrObject
                        if (selectedClass == null) {
                            onError(KotlinBundle.message("refactoring.cannot.find.target.class"), classChooser)
                        } else {
                            onError(null, classChooser)
                        }
                        revalidateButtons()
                    }.submit(AppExecutorUtil.getAppExecutorService())
                }
            })
        }

        private fun Panel.installTargetFileSelector(
            onError: (String?, JComponent) -> Unit,
            revalidateButtons: () -> Unit,
            installTitleElement: Row.() -> Unit,
        ) {
            val iconInfoObservableProperty = observableUiSettings.mppDeclarationsSetting
                .and(observableUiSettings.sourceSetSuffix.transform { it.isNullOrBlank() })
            val iconWarningObservableProperty = observableUiSettings.mppDeclarationsSetting
                .and(observableUiSettings.sourceSetSuffix.transform { !it.isNullOrBlank() })

            row {
                panel {
                    row {
                        installTitleElement()
                        icon(AllIcons.General.ContextHelp).align(AlignX.RIGHT).gap(RightGap.SMALL).applyToComponent {
                            toolTipText = RefactoringBundle.message("tooltip.text.move.kmp.target.file")
                        }.visibleIf(observableUiSettings.mppDeclarationsSetting)
                    }
                }
                installFileChooser(onError, revalidateButtons)
            }.layout(RowLayout.LABEL_ALIGNED)
            row("") {
                icon(AllIcons.General.Warning).align(AlignX.LEFT).gap(RightGap.SMALL)
                    .visibleIf(iconWarningObservableProperty)
                icon(AllIcons.General.Information).align(AlignX.LEFT).gap(RightGap.SMALL)
                    .visibleIf(iconInfoObservableProperty)
                val warningLabel = label("").bindText(
                    operation(iconInfoObservableProperty, iconWarningObservableProperty) { info, warning ->
                        when {
                            info -> RefactoringBundle.message("move.added.kmp.suffixes.info")
                            warning -> RefactoringBundle.message(
                                "move.added.kmp.suffixes.warning.0",
                                observableUiSettings.sourceSetSuffix.get().orEmpty(),
                            )
                            else -> ""
                        }
                    }
                ).visibleIf(observableUiSettings.mppDeclarationsSetting)
                // placeholder to avoid resizing on changes in the settings
                label("").visibleIf(observableUiSettings.mppDeclarationsSetting.equalsTo(false))
                    .applyToComponent { preferredSize = warningLabel.component.preferredSize }
            }
        }

        private fun Panel.installTargetSelectionRadioGroup(
            onError: (String?, JComponent) -> Unit,
            revalidateButtons: () -> Unit,
        ) {
            buttonsGroup(indent = false) {
                installTargetFileSelector(onError, revalidateButtons) {
                    radioButton(KotlinBundle.message("refactoring.file.destination"), MoveTargetType.FILE)
                        .onChanged {
                            destinationTargetType = MoveTargetType.FILE
                            fileChooser.isEnabled = true
                            pkgChooser.isEnabled = true
                            destinationChooser.isEnabled = true
                            classChooser.isEnabled = false
                            revalidateButtons()
                        }
                }
                row {
                    radioButton(KotlinBundle.message("refactoring.class.destination"), MoveTargetType.CLASS)
                        .onChanged {
                            destinationTargetType = MoveTargetType.CLASS
                            fileChooser.isEnabled = false
                            pkgChooser.isEnabled = false
                            destinationChooser.isEnabled = false
                            classChooser.isEnabled = true
                            revalidateButtons()
                        }
                    installClassTargetChooser(onError, revalidateButtons)
                }.layout(RowLayout.LABEL_ALIGNED)
            }.bind(::destinationTargetType.toMutableProperty())
        }

        override fun buildPanel(
            panel: Panel,
            onError: (String?, JComponent) -> Unit,
            revalidateButtons: () -> Unit
        ) {
            panel.installPkgChooser(onError, revalidateButtons)
            if (Registry.`is`("kotlin.move.show.move.to.class")) {
                panel.installTargetSelectionRadioGroup(onError, revalidateButtons)
            } else {
                panel.installTargetFileSelector(onError, revalidateButtons) {
                    label(KotlinBundle.message("label.text.file"))
                }
            }
        }
    }

    companion object {
        fun File(file: KtFile, observableUiSettings: ObservableUiSettings): File {
            val directory = file.containingDirectory ?: error("No containing directory was found")
            return File(
                fileName = file.name,
                pkg = file.packageFqName,
                directory = directory,
                explicitPkgMoveFqName = null,
                observableUiSettings = observableUiSettings,
            )
        }
    }
}