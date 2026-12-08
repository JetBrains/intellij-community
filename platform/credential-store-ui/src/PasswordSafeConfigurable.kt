// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.credentialStore

import com.intellij.credentialStore.gpg.Pgp
import com.intellij.credentialStore.gpg.PgpKey
import com.intellij.credentialStore.kdbx.IncorrectMainPasswordException
import com.intellij.credentialStore.keePass.DB_FILE_NAME
import com.intellij.credentialStore.keePass.KeePassFileManager
import com.intellij.credentialStore.keePass.MainKeyFileStorage
import com.intellij.credentialStore.keePass.UnsupportedKdbxFileException
import com.intellij.credentialStore.keePass.getDefaultDbFile
import com.intellij.credentialStore.keePass.getDefaultMainPasswordFile
import com.intellij.ide.IdeBundle
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.ide.passwordSafe.impl.BasePasswordSafe
import com.intellij.ide.passwordSafe.impl.createPersistentCredentialStore
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.ConfigurableBase
import com.intellij.openapi.options.ConfigurableUi
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.SystemInfo
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.ui.CollectionComboBoxModel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.COLUMNS_MEDIUM
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.actionsButton
import com.intellij.ui.dsl.builder.bind
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.ui.layout.selected
import com.intellij.util.text.nullize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.io.File
import java.nio.file.Paths
import java.util.concurrent.CancellationException
import javax.swing.JCheckBox
import javax.swing.JPanel
import javax.swing.JRadioButton
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

private val LOG: Logger
  get() = logger<PasswordSafeConfigurable>()

/**
 * API note: use [CredentialStoreUiService] instead of using this `.class` to show settings dialog
 */
@ApiStatus.Internal
class PasswordSafeConfigurable : ConfigurableBase<PasswordSafeConfigurableUi, PasswordSafeSettings>("application.passwordSafe",
                                                                                                    CredentialStoreBundle.passwordSafeConfigurable,
                                                                                                    "reference.ide.settings.password.safe") {
  private val settings = service<PasswordSafeSettings>()

  override fun getSettings() = settings

  override fun createUi() = PasswordSafeConfigurableUi(settings)
}

@ApiStatus.Internal
class PasswordSafeConfigurableUi(private val settings: PasswordSafeSettings) : ConfigurableUi<PasswordSafeSettings> {
  private lateinit var panel: DialogPanel
  private lateinit var usePgpKey: JCheckBox
  private lateinit var pgpKeyCombo: ComboBox<PgpKey>
  private lateinit var keepassRadioButton: JRadioButton
  private var keePassDbFile: TextFieldWithBrowseButton? = null

  private val pgpListModel = CollectionComboBoxModel<PgpKey>()

  private val pgp by lazy { Pgp() }

  // https://youtrack.jetbrains.com/issue/IDEA-200188
  // reuse to avoid delays - on Linux SecureRandom is quite slow
  private val secureRandom = lazy { createSecureRandom() }

  override fun reset(settings: PasswordSafeSettings) {
    // The key list arrives asynchronously. Show the saved key id at once,
    // so the checkbox and the combo open in a consistent state.
    val savedKeyId = settings.state.pgpKeyId
    if (savedKeyId != null && pgpListModel.items.none { it.keyId == savedKeyId }) {
      pgpListModel.add(PgpKey(savedKeyId, savedKeyId))
      usePgpKey.text = usePgpKeyText()
    }

    panel.reset()

    keePassDbFile?.text = settings.keepassDb ?: getDefaultDbFile().toString()

    // listKeys starts the gpg process. Run it in the background to keep the EDT free (IJPL-254062).
    ApplicationManager.getApplication().executeOnPooledThread {
      val secretKeys = pgp.listKeys()
      ApplicationManager.getApplication().invokeLater(
        {
          val selectedKeyId = (pgpKeyCombo.selectedItem as? PgpKey)?.keyId
          pgpListModel.replaceAll(secretKeys)
          usePgpKey.text = usePgpKeyText()
          // reselect by the key id: the placeholder left the model, and the user could change the selection
          pgpKeyCombo.selectedItem = secretKeys.firstOrNull { it.keyId == selectedKeyId }
                                     ?: getSelectedPgpKey()
                                     ?: pgpListModel.items.firstOrNull()
        },
        ModalityState.stateForComponent(panel))
    }
  }

  override fun isModified(settings: PasswordSafeSettings): Boolean {
    if (panel.isModified()) return true

    if (keePassDbFile == null) {
      return false
    }
    return isKeepassFileLocationChanged(settings)
  }

  private fun isKeepassFileLocationChanged(settings: PasswordSafeSettings): Boolean {
    return keepassRadioButton.isSelected && getNewDbFileAsString() != settings.keepassDb
  }

  override fun apply(settings: PasswordSafeSettings) {
    // When an outside cancellation stops the modal task, stop the apply quietly.
    // The page stays modified, so the user can apply again.
    ignoreCancellation { doApply(settings) }
  }

  private fun doApply(settings: PasswordSafeSettings) {
    val pgpKeyChanged = getNewPgpKey()?.keyId != this.settings.state.pgpKeyId
    val oldProviderType = this.settings.providerType

    panel.apply()
    // the checkbox and combo bindings can race with the asynchronous reset, so persist the final value explicitly
    this.settings.state.pgpKeyId = getNewPgpKey()?.keyId
    val providerType = this.settings.providerType
    val passwordSafe = PasswordSafe.instance as BasePasswordSafe

    // close if any, it is more reliable just close current store and later it will be recreated lazily with a new settings
    passwordSafe.closeCurrentStore(isSave = false, isEvenMemoryOnly = providerType != ProviderType.MEMORY_ONLY)

    if (oldProviderType != providerType) {
      when (providerType) {
        ProviderType.MEMORY_ONLY -> {
          // nothing else is required to setup
        }

        ProviderType.KEYCHAIN -> {
          // create here to ensure that user will get any error during native store creation
          try {
            val store = runUnderModalProgress { createPersistentCredentialStore() }
            if (store == null) {
              throw ConfigurationException(IdeBundle.message("settings.password.internal.error.no.available.credential.store.implementation"))
            }
            passwordSafe.currentProvider = store
          }
          catch (e: UnsatisfiedLinkError) {
            LOG.warn(e)
            if (SystemInfo.isLinux) {
              throw ConfigurationException(IdeBundle.message("settings.password.package.libsecret.1.0.is.not.installed"))
            }
            else {
              throw ConfigurationException(e.message)
            }
          }
        }

        ProviderType.KEEPASS -> createAndSaveKeePassDatabaseWithNewOptions(settings)
        else -> throw ConfigurationException(IdeBundle.message("settings.password.unknown.provider.type", providerType))
      }
    }
    else if (isKeepassFileLocationChanged(settings)) {
      createAndSaveKeePassDatabaseWithNewOptions(settings)
    }
    else if (providerType == ProviderType.KEEPASS && pgpKeyChanged) {
      try {
        // not our business in this case, if there is no db file, do not require not null KeePassFileManager
        createKeePassFileManager()?.let { fileManager ->
          runUnderModalProgress { fileManager.saveMainKeyToApplyNewEncryptionSpec() }
        }
      }
      catch (e: ConfigurationException) {
        throw e
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (e: Exception) {
        LOG.error(e)
        throw ConfigurationException(CredentialStoreBundle.message("settings.password.internal.error", e.message ?: e.toString()))
      }
    }

    // not in createAndSaveKeePassDatabaseWithNewOptions (as logically should be) because we want to force users to set custom master passwords even if some another setting (not path) was changed
    // (e.g. PGP key)
    if (providerType == ProviderType.KEEPASS) {
      createKeePassFileManager()?.let { fileManager ->
        runUnderModalProgress { fileManager.setCustomMainPasswordIfNeeded(getDefaultDbFile()) }
      }
    }

    settings.providerType = providerType
  }

  // existing in-memory KeePass database is not used, the same as if switched to KEYCHAIN
  // for KeePass not clear - should we append in-memory credentials to existing database or not
  // (and if database doesn't exist, should we append or not), so, wait first user request (prefer to keep implementation simple)
  private fun createAndSaveKeePassDatabaseWithNewOptions(settings: PasswordSafeSettings) {
    val newDbFile = getNewDbFile() ?: throw ConfigurationException(
      CredentialStoreBundle.message("settings.password.keepass.database.path.is.empty"))
    if (newDbFile.isDirectory()) {
      // we do not normalize as we do on file choose because if user decoded to type path manually,
      // it should be valid path and better to avoid any magic here
      throw ConfigurationException(CredentialStoreBundle.message("settings.password.keepass.database.file.is.directory."))
    }
    if (!newDbFile.fileName.toString().endsWith(".kdbx")) {
      throw ConfigurationException(CredentialStoreBundle.message("settings.password.keepass.database.file.should.ends.with.kdbx"))
    }

    settings.keepassDb = newDbFile.toString()

    try {
      val fileManager = KeePassFileManager(newDbFile, getDefaultMainPasswordFile(), getEncryptionSpec(), secureRandom)
      runUnderModalProgress { fileManager.useExisting() }
    }
    catch (e: IncorrectMainPasswordException) {
      throw ConfigurationException(CredentialStoreBundle.message("settings.password.master.password.for.keepass.database.is.not.correct"))
    }
    catch (e: UnsupportedKdbxFileException) {
      LOG.warn(e)
      throw ConfigurationException(CredentialStoreBundle.message("kee.pass.dialog.message.unsupported.file", e.file.fileName))
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Exception) {
      LOG.error(e)
      throw ConfigurationException(CredentialStoreBundle.message("settings.password.internal.error", e.message ?: e.toString()))
    }
  }

  // The main key encryption and decryption call an external process (gpg) or a native API.
  // Run them in the background to keep the EDT free (IJPL-255686).
  // The task is not cancellable: the blocking work cannot stop mid-way,
  // so a Cancel button would only hide an operation that still completes.
  private fun <T> runUnderModalProgress(
    @NlsContexts.ModalProgressTitle title: String = CredentialStoreBundle.message("progress.title.applying.password.settings"),
    compute: () -> T,
  ): T {
    return runWithModalProgressBlocking(ModalTaskOwner.component(panel), title, TaskCancellation.nonCancellable()) {
      withContext(Dispatchers.IO) {
        compute()
      }
    }
  }

  // The modal task is not cancellable by the user, but an outside cancellation, for example on the application exit,
  // can still stop it. The exception is control flow: do not log it, stop the operation, and return null.
  private inline fun <T> ignoreCancellation(block: () -> T): T? {
    return try {
      block()
    }
    catch (@Suppress("IncorrectCancellationExceptionHandling") _: CancellationException) {
      null
    }
  }

  private fun getNewDbFile() = getNewDbFileAsString()?.let { Paths.get(it) }

  private fun getNewDbFileAsString() = keePassDbFile!!.text.trim().nullize()

  override fun getComponent(): JPanel {
    panel = panel {
      buttonsGroup(CredentialStoreBundle.message("passwordSafeConfigurable.save.password")) {
        row {
          radioButton(CredentialStoreBundle.message("passwordSafeConfigurable.in.native.keychain"), ProviderType.KEYCHAIN)
        }.visible(CredentialStoreManager.getInstance().isSupported(ProviderType.KEYCHAIN))

        row {
          @Suppress("DialogTitleCapitalization") // KeePass is a proper noun
          keepassRadioButton = radioButton(CredentialStoreBundle.message("passwordSafeConfigurable.in.keepass"), ProviderType.KEEPASS).component
        }.visible(CredentialStoreManager.getInstance().isSupported(ProviderType.KEEPASS))

        indent {
          row(CredentialStoreBundle.message("settings.password.database")) {
            val fileChooserDescriptor = FileChooserDescriptorFactory.createSingleLocalFileDescriptor()
              .withTitle(CredentialStoreBundle.message("passwordSafeConfigurable.keepass.database.file"))
              .withExtensionFilter("kdbx")
            keePassDbFile = textFieldWithBrowseButton(fileChooserDescriptor, fileChosen = {
              val path = if (it.isDirectory) "${it.path}${File.separator}${DB_FILE_NAME}" else it.path
              return@textFieldWithBrowseButton File(path).path
            })
              .resizableColumn()
              .align(AlignX.FILL)
              .gap(RightGap.SMALL)
              .apply {
                if (!SystemInfo.isWindows) comment(CredentialStoreBundle.message("passwordSafeConfigurable.weak.encryption"))
              }.component
            actionsButton(
              ClearKeePassDatabaseAction(),
              ImportKeePassDatabaseAction(),
              ChangeKeePassDatabaseMasterPasswordAction()
            )
          }
          row {
            usePgpKey = checkBox(usePgpKeyText())
              // the getter must not read pgpListModel: the list arrives asynchronously,
              // and a getter that changes over time breaks the modified state of the panel
              .bindSelected({ settings.state.pgpKeyId != null },
                            { if (!it) settings.state.pgpKeyId = null })
              .gap(RightGap.SMALL)
              .component

            pgpKeyCombo = comboBox<PgpKey>(pgpListModel, renderer = textListCellRenderer {
              // the placeholder from reset() carries the key id in both fields
              it?.let { if (it.userId == it.keyId) it.keyId else "${it.userId} (${it.keyId})" }
            }).bindItem({ getSelectedPgpKey() ?: pgpListModel.items.firstOrNull() },
                        { settings.state.pgpKeyId = if (usePgpKey.isSelected) it?.keyId else null })
              .columns(COLUMNS_MEDIUM)
              .enabledIf(usePgpKey.selected)
              .component
          }
        }
          .enabledIf(keepassRadioButton.selected)
          .visible(CredentialStoreManager.getInstance().isSupported(ProviderType.KEEPASS))

        row {
          radioButton(CredentialStoreBundle.message("passwordSafeConfigurable.do.not.save"), ProviderType.MEMORY_ONLY)
        }.visible(CredentialStoreManager.getInstance().isSupported(ProviderType.MEMORY_ONLY))

      }.bind(settings::providerType)
    }
    return panel
  }

  @NlsContexts.Checkbox
  private fun usePgpKeyText(): String {
    return if (pgpListModel.isEmpty) CredentialStoreBundle.message("passwordSafeConfigurable.protect.master.password.using.pgp.key.no.keys")
    else CredentialStoreBundle.message("passwordSafeConfigurable.protect.master.password.using.pgp.key")
  }

  private fun getSelectedPgpKey(): PgpKey? {
    val currentKeyId = settings.state.pgpKeyId ?: return null
    return (pgpListModel.items.firstOrNull { it.keyId == currentKeyId })
           ?: pgpListModel.items.firstOrNull()
  }

  private fun createKeePassFileManager(): KeePassFileManager? {
    return KeePassFileManager(getNewDbFile() ?: return null, getDefaultMainPasswordFile(), getEncryptionSpec(), secureRandom)
  }

  private fun getEncryptionSpec(): EncryptionSpec {
    return when (val pgpKey = getNewPgpKey()) {
      null -> EncryptionSpec(type = getDefaultEncryptionType(), pgpKeyId = null)
      else -> EncryptionSpec(type = EncryptionType.PGP_KEY, pgpKeyId = pgpKey.keyId)
    }
  }

  // the combo keeps the last selection even when the user turns the checkbox off, so check the checkbox too
  private fun getNewPgpKey(): PgpKey? = if (usePgpKey.isSelected) pgpKeyCombo.selectedItem as? PgpKey else null

  private inner class ClearKeePassDatabaseAction : DumbAwareAction(CredentialStoreBundle.message("action.text.password.safe.clear")) {
    override fun actionPerformed(event: AnActionEvent) {
      if (!MessageDialogBuilder.yesNo(CredentialStoreBundle.message("passwordSafeConfigurable.clear.passwords"),
                                      CredentialStoreBundle.message("passwordSafeConfigurable.are.you.sure")).yesText(
          CredentialStoreBundle.message("passwordSafeConfigurable.remove.passwords")).ask(event.project)) {
        return
      }

      LOG.info("Passwords cleared", Error())
      val fileManager = createKeePassFileManager()
      ignoreCancellation {
        runUnderModalProgress(CredentialStoreBundle.message("progress.title.updating.keepass.database")) {
          closeCurrentStore()
          fileManager?.clear()
        }
      }
    }

    override fun update(e: AnActionEvent) {
      e.presentation.isEnabled = getNewDbFile()?.exists() ?: false
    }

    override fun getActionUpdateThread() = ActionUpdateThread.BGT
  }

  private inner class ImportKeePassDatabaseAction : DumbAwareAction(CredentialStoreBundle.message("action.text.password.safe.import")) {
    override fun actionPerformed(event: AnActionEvent) {
      ignoreCancellation {
        runUnderModalProgress(CredentialStoreBundle.message("progress.title.updating.keepass.database")) {
          closeCurrentStore()
        }
      } ?: return

      val descriptor = FileChooserDescriptorFactory.singleFile().withExtensionFilter("kdbx")
      val file = FileChooser.chooseFile(descriptor, event.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT), event.project, null)
      if (file != null) {
        val fileManager = createKeePassFileManager()
        val dbFile = file.toNioPath()
        ignoreCancellation {
          runUnderModalProgress(CredentialStoreBundle.message("progress.title.updating.keepass.database")) {
            fileManager?.import(dbFile, event)
          }
        }
      }
    }
  }

  private inner class ChangeKeePassDatabaseMasterPasswordAction : DumbAwareAction(
    if (MainKeyFileStorage(getDefaultMainPasswordFile()).isAutoGenerated()) CredentialStoreBundle.message("action.set.password.text")
    else CredentialStoreBundle.message("action.change.password.text")
  ) {
    override fun actionPerformed(event: AnActionEvent) {
      val fileManager = createKeePassFileManager()
      // even if current provider is not KEEPASS, all actions for db file must be applied immediately (show error if new master password not applicable for existing db file)
      val changed = ignoreCancellation {
        runUnderModalProgress(CredentialStoreBundle.message("progress.title.updating.keepass.database")) {
          closeCurrentStore()
          fileManager?.askAndSetMainKey(event) == true
        }
      } == true
      if (changed) {
        templatePresentation.text = CredentialStoreBundle.message("settings.password.change.master.password")
      }
    }

    override fun update(e: AnActionEvent) {
      e.presentation.isEnabled = getNewDbFileAsString() != null
    }

    override fun getActionUpdateThread() = ActionUpdateThread.BGT
  }
}

// we must save and close opened KeePass database before any action that can modify KeePass database files
private fun closeCurrentStore() {
  (PasswordSafe.instance as BasePasswordSafe).closeCurrentStore(isSave = true, isEvenMemoryOnly = false)
}
