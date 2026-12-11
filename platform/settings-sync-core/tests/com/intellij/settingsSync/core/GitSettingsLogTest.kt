package com.intellij.settingsSync.core

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.settingsSync.core.SettingsSnapshot.AppInfo
import com.intellij.settingsSync.core.communicator.SettingsSyncUserData
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.registerExtension
import com.intellij.util.io.createParentDirectories
import com.intellij.util.io.write
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.lib.Config
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.storage.file.FileBasedConfig
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.util.FS
import org.eclipse.jgit.util.SystemReader
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText


@TestApplication
internal class GitSettingsLogTest {

  private val tempDirFixture = tempPathFixture()

  @TestDisposable
  lateinit var disposable: Disposable

  private lateinit var configDir: Path
  private lateinit var settingsSyncStorage: Path
  private var userData: SettingsSyncUserData? = null
  private val defaultSystemReader: SystemReader = SystemReader.getInstance()

  @BeforeEach
  fun setUp() {
    val mainDir = tempDirFixture.get()
    configDir = mainDir.resolve("rootconfig").createDirectories()
    settingsSyncStorage = configDir.resolve("settingsSync")
    userData = null
  }

  @AfterEach
  fun tearDown() {
    // SystemReader is global. A test that replaces it must not leak the replacement into the next test.
    SystemReader.setInstance(defaultSystemReader)
  }

  @Test
  fun `copy files initially`() {
    val keymapContent = "keymapContent"
    val keymapsFolder = configDir / "keymaps"
    (keymapsFolder / "mykeymap.xml").createParentDirectories().createFile().writeText(keymapContent)
    val editorContent = "editorContent"
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText(editorContent)

    val settingsLog = initializeGitSettingsLog(keymapsFolder, editorXml)

    settingsLog.collectCurrentSnapshot().assertSettingsSnapshot {
      fileState("keymaps/mykeymap.xml", keymapContent)
      fileState("options/editor.xml", editorContent)
    }
  }

  @Test
  fun `merge conflict should be resolved as last modified`() {
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")
    val settingsLog = initializeGitSettingsLog(editorXml)

    settingsLog.applyIdeState(
      settingsSnapshot {
        fileState("options/editor.xml", "ideEditorContent")
      }, "Local changes"
    )
    settingsLog.applyCloudState(
      settingsSnapshot {
        fileState("options/editor.xml", "cloudEditorContent")
      }, "Remote changes"
    )

    settingsLog.advanceMaster()

    assertEquals("cloudEditorContent", (settingsSyncStorage / "options" / "editor.xml").readText(), "Incorrect content")
    assertMasterIsMergeOfIdeAndCloud()
  }

  @Test
  fun `delete-modify merge conflict should be resolved as last modified`() {
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")
    val settingsLog = initializeGitSettingsLog(editorXml)

    settingsLog.applyIdeState(
      settingsSnapshot {
        fileState(FileState.Deleted("options/editor.xml"))
      }, "Local changes"
    )
    settingsLog.applyCloudState(
      settingsSnapshot {
        fileState("options/editor.xml", "cloudEditorContent")
      }, "Remote changes"
    )
    settingsLog.advanceMaster()

    assertEquals("cloudEditorContent", (settingsSyncStorage / "options" / "editor.xml").readText(), "Incorrect content")
    assertMasterIsMergeOfIdeAndCloud()

  }

  @Test
  fun `modify-delete merge conflict should be resolved as last modified`() {
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")
    val settingsLog = initializeGitSettingsLog(editorXml)

    settingsLog.applyCloudState(
      settingsSnapshot {
        fileState("options/editor.xml", "moreCloudEditorContent")
      }, "Remote changes"
    )
    settingsLog.applyIdeState(
      settingsSnapshot {
        fileState(FileState.Deleted("options/editor.xml"))
      }, "Local changes"
    )
    settingsLog.advanceMaster()

    assertEquals(DELETED_FILE_MARKER, (settingsSyncStorage / "options" / "editor.xml").readText(), "Incorrect deleted file content")
    assertMasterIsMergeOfIdeAndCloud()
  }

  @Test
  fun `date of the snapshot`() {
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")
    val settingsLog = initializeGitSettingsLog(editorXml)

    val instant = Instant.ofEpochSecond(100500)
    settingsLog.applyCloudState(
      settingsSnapshot(SettingsSnapshot.MetaInfo(instant, AppInfo(UUID.randomUUID(), null, "FULL_NAME", "", "", "" ))) {
        fileState("options/editor.xml", "moreCloudEditorContent")
      }, "Remote changes"
    )
    settingsLog.advanceMaster()

    val snapshot = settingsLog.collectCurrentSnapshot()
    assertEquals(instant, snapshot.metaInfo.dateCreated, "The date of the snapshot incorrect")
  }

  @Test
  fun `setBranchPosition should reset the working tree as well`() {
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")
    val settingsLog = initializeGitSettingsLog(editorXml)

    val masterPosition = settingsLog.getMasterPosition()

    settingsLog.applyCloudState(
      settingsSnapshot(SettingsSnapshot.MetaInfo(Instant.ofEpochSecond(100500), AppInfo(UUID.randomUUID(), null,"FULL_NAME", "", "", ""))) {
        fileState("options/editor.xml", "moreCloudEditorContent")
      }, "Remote changes"
    )
    settingsLog.setCloudPosition(masterPosition)

    assertEquals(masterPosition,
                 settingsLog.getCloudPosition()) // this is just a safety-check that setCloudPosition set the label correctly
    assertEquals("editorContent",
                 (settingsSyncStorage / "options" / "editor.xml").readText()) // this is real test that the cloud changes have gone away
  }

  @Test
  fun `collectCurrentSnapshot should take the master content`() {
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")
    val settingsLog = initializeGitSettingsLog(editorXml)

    val editorXmlFileState = "options/editor.xml"
    settingsLog.applyCloudState(
      settingsSnapshot(SettingsSnapshot.MetaInfo(Instant.ofEpochSecond(100500), AppInfo(UUID.randomUUID(), null,"FULL_NAME", "", "", ""))) {
        fileState(editorXmlFileState, "moreCloudEditorContent")
      }, "Remote changes"
    )

    val snapshot = settingsLog.collectCurrentSnapshot()
    val actualFileState = snapshot.fileStates.find { it.file == editorXmlFileState } as FileState.Modified
    assertEquals("editorContent", String(actualFileState.content))
  }

  @Test
  fun `do not fail if commit signature is requested in global config`() {
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")
    val settingsLog = initializeGitSettingsLog(editorXml)

    writeGpgSigningOptionToGitConfig()

    settingsLog.forceWriteToMaster(
      settingsSnapshot {
        fileState("options/editor.xml", "ideEditorContent")
      }, "Local changes"
    )
    settingsLog.collectCurrentSnapshot().assertSettingsSnapshot {
      fileState("options/editor.xml", "ideEditorContent")
    }
  }

  @Test
  fun `do not fail on merge if commit signature is requested in global config`() {
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")
    val settingsLog = initializeGitSettingsLog(editorXml)

    writeGpgSigningOptionToGitConfig()

    // make a non-conflicting merge
    settingsLog.applyCloudState(settingsSnapshot {
      fileState("options/editor.xml", "Cloud Editor")
    }, "Local changes")
    settingsLog.applyIdeState(settingsSnapshot {
      fileState("options/laf.xml", "IDE LaF")
    }, "Local changes")

    settingsLog.advanceMaster()

    settingsLog.collectCurrentSnapshot().assertSettingsSnapshot {
      fileState("options/editor.xml", "Cloud Editor")
      fileState("options/laf.xml", "IDE LaF")
    }
  }

  private fun writeGpgSigningOptionToGitConfig() {
    (settingsSyncStorage / ".git" / "config").writeText("""
        [commit]
            gpgsign = true
        [user]
            signingkey = KEYHERE
        [gpg]
          program = /opt/homebrew/bin/gpg""".trimIndent())
  }

  @Test
  fun `do not fail if unknown gpg option is written in global config`() {
    val userHomeDefault = System.getProperty("user.home")
    try {
      val userHome = Files.createTempDirectory("gitSettingsLogTest")
      System.setProperty("user.home", userHome.absolutePathString())

      arrayOf<FileAttribute<*>>()
      val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
      editorXml.writeText("editorContent")
      (userHome / ".gitconfig").writeText("""
      [commit]
          gpgsign = true
      [user]
          signingkey = KEYHERE
      [gpg]
	        format = ssh
      [gpg "ssh"]
        allowedSignersFile = ~/.config/git/allowed_signers""".trimIndent())
      val settingsLog = initializeGitSettingsLog(editorXml)

      settingsLog.forceWriteToMaster(
        settingsSnapshot {
          fileState("options/editor.xml", "ideEditorContent")
        }, "Local changes"
      )
      settingsLog.collectCurrentSnapshot().assertSettingsSnapshot {
        fileState("options/editor.xml", "ideEditorContent")
      }
    }
    finally {
      System.setProperty("user.home", userHomeDefault)
    }
  }

  @Test
  @TestFor(issues = ["IJPL-156917"])
  fun `should not attempt to read global configs`() {
    val userHomeDefault = System.getProperty("user.home")
    try {
      val userHome = Files.createTempDirectory("gitSettingsLogTest")
      System.setProperty("user.home", userHome.absolutePathString())

      arrayOf<FileAttribute<*>>()
      val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
      editorXml.writeText("editorContent")
      val config1 = userHome / "config.1"
      val config2 = userHome / "config.2"
      val config3 = userHome / "config.3"
      val settingsLog = initializeGitSettingsLog(editorXml)
      val actualSystemReader = SystemReader.getInstance()
      val userConfigRead = AtomicBoolean(false)
      val systemConfigRead = AtomicBoolean(false)
      val jgitConfigRead = AtomicBoolean(false)
      SystemReader.setInstance(object : SystemReader() {
        override fun getHostname() = actualSystemReader.hostname
        override fun getenv(variable: String?) = actualSystemReader.getenv(variable)
        override fun getProperty(key: String?) = actualSystemReader.getProperty(key)

        override fun openUserConfig(parent: Config?, fs: FS?): FileBasedConfig {
          userConfigRead.set(true)
          return FileBasedConfig(config1.toFile(), fs)
        }

        override fun openSystemConfig(parent: Config?, fs: FS?): FileBasedConfig {
          systemConfigRead.set(true)
          return FileBasedConfig(config2.toFile(), fs)
        }

        override fun openJGitConfig(parent: Config?, fs: FS?): FileBasedConfig {
          jgitConfigRead.set(true)
          return FileBasedConfig(config3.toFile(), fs)
        }

        override fun getCurrentTime() = actualSystemReader.currentTime

        override fun getTimezone(`when`: Long) = actualSystemReader.getTimezone(`when`)
      })
      settingsLog.forceWriteToMaster(
        settingsSnapshot {
          fileState("options/editor.xml", "ideEditorContent")
        }, "Local changes"
      )
      settingsLog.collectCurrentSnapshot().assertSettingsSnapshot {
        fileState("options/editor.xml", "ideEditorContent")
      }
      assertFalse(jgitConfigRead.get())
      assertFalse(systemConfigRead.get())
      assertFalse(userConfigRead.get())
    }
    finally {
      System.setProperty("user.home", userHomeDefault)
    }

  }

  @Test
  @TestFor(issues = ["IJPL-251529"])
  fun `should not adopt the work tree from the environment`() {
    // git-gui and git mergetool export GIT_DIR and GIT_WORK_TREE, and the IDE inherits them.
    // The settings log must never write into the directory these variables point to.
    val projectDir = (tempDirFixture.get() / "project").createDirectories()
    val projectFile = (projectDir / "main.py").createFile()
    projectFile.writeText("print('my precious sources')")

    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")

    // The settings log already has a history, as it does for a user who has synchronized settings before.
    initializeGitSettingsLog(editorXml).also { Disposer.dispose(it) }

    SystemReader.setInstance(object : SystemReader() {
      override fun getHostname() = defaultSystemReader.hostname

      override fun getenv(variable: String?): String? = when (variable) {
        "GIT_DIR" -> (projectDir / ".git").absolutePathString()
        "GIT_WORK_TREE" -> projectDir.absolutePathString()
        else -> defaultSystemReader.getenv(variable)
      }

      override fun getProperty(key: String?) = defaultSystemReader.getProperty(key)
      override fun openUserConfig(parent: Config?, fs: FS?) = defaultSystemReader.openUserConfig(parent, fs)
      override fun openSystemConfig(parent: Config?, fs: FS?) = defaultSystemReader.openSystemConfig(parent, fs)
      override fun openJGitConfig(parent: Config?, fs: FS?) = defaultSystemReader.openJGitConfig(parent, fs)
      override fun getCurrentTime() = defaultSystemReader.currentTime
      override fun getTimezone(`when`: Long) = defaultSystemReader.getTimezone(`when`)
    })

    val settingsLog = initializeGitSettingsLog(editorXml)
    settingsLog.applyIdeState(
      settingsSnapshot {
        fileState("options/editor.xml", "ideEditorContent")
      }, "Local changes"
    )
    settingsLog.advanceMaster()

    assertTrue(projectFile.exists(), "The settings log has deleted a file of the project")
    assertFalse((projectDir / "options").exists(), "The settings log has written the settings into the project")
    assertFalse((projectDir / ".gitignore").exists(), "The settings log has committed a file of the project")
    // The settings log must still work, otherwise the assertions above pass for the wrong reason.
    settingsLog.collectCurrentSnapshot().assertSettingsSnapshot {
      fileState("options/editor.xml", "ideEditorContent")
    }
  }

  @Test
  fun `plugins state is written to the settings log`() {
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")
    val settingsLog = initializeGitSettingsLog(editorXml)

    val id = "com.jetbrains.plugin"
    val dependencies = setOf("com.intellij.modules.lang")
    settingsLog.forceWriteToMaster(settingsSnapshot {
      plugin(id, enabled = true, category = SettingsCategory.UI, dependencies = dependencies)
    }, "Install plugin")

    val snapshot = settingsLog.collectCurrentSnapshot()
    snapshot.assertSettingsSnapshot {
      fileState("options/editor.xml", "editorContent")
      plugin(id, enabled = true, SettingsCategory.UI, dependencies)
    }
  }

  @Test
  fun `merge conflict in plugins-json should be resolved smartly`() {
    val editorXml = (configDir / "options" / "editor.xml").write("Editor Initial")
    val settingsLog = initializeGitSettingsLog(editorXml)

    settingsLog.applyIdeState(
      settingsSnapshot {
        plugin("A", true)
      }, "Local"
    )
    settingsLog.applyCloudState(
      settingsSnapshot {
        plugin("B", true)
      }, "Remote"
    )
    settingsLog.applyIdeState(
      settingsSnapshot {
        fileState("options/editor.xml", "Editor IDE")
      }, "Local"
    )
    settingsLog.applyCloudState(
      settingsSnapshot {
        fileState("options/laf.xml", "LaF Cloud")
      }, "Remote"
    )

    settingsLog.advanceMaster()

    val snapshot = settingsLog.collectCurrentSnapshot()
    snapshot.assertSettingsSnapshot {
      fileState("options/editor.xml", "Editor IDE")
      fileState("options/laf.xml", "LaF Cloud")
      plugin("A", true)
      plugin("B", true)
    }
  }

  @Test
  @TestFor(issues = ["IJPL-264647"])
  fun `merge conflict in plugins-json should be resolved against the common state`() {
    val editorXml = (configDir / "options" / "editor.xml").write("Editor Initial")
    val settingsLog = initializeGitSettingsLog(editorXml)
    settingsLog.applyIdeState(
      settingsSnapshot {
        plugin("A", true)
        plugin("B", true)
      }, "Local"
    )
    settingsLog.setCloudPosition(settingsLog.advanceMaster())

    settingsLog.applyIdeState(
      settingsSnapshot {
        plugin("B", false)
      }, "Local"
    )
    settingsLog.applyCloudState(
      settingsSnapshot {
        plugin("A", true)
        plugin("B", true)
        plugin("C", true)
      }, "Remote"
    )

    settingsLog.advanceMaster()

    settingsLog.collectCurrentSnapshot().assertSettingsSnapshot {
      fileState("options/editor.xml", "Editor Initial")
      // The common state holds A, and only the IDE removed it. With no common state, A comes back from the cloud.
      plugin("B", false)
      plugin("C", true)
    }
  }

  @Test
  @TestFor(issues = ["IJPL-264647"])
  fun `merge conflict in the file of a settings provider should be resolved against the common state`() {
    val provider = registerNamedValuesProvider()
    val editorXml = (configDir / "options" / "editor.xml").write("Editor Initial")
    val settingsLog = initializeGitSettingsLog(editorXml)
    val commonState = mapOf("a" to "common", "b" to "common", "c" to "common")
    settingsLog.applyIdeState(
      settingsSnapshot {
        provided(provider.id, commonState)
      }, "Local"
    )
    settingsLog.setCloudPosition(settingsLog.advanceMaster())

    // Both sides change b, so the merge of the file as text has a conflict.
    settingsLog.applyIdeState(
      settingsSnapshot {
        provided(provider.id, mapOf("a" to "ide", "b" to "ide", "c" to "common"))
      }, "Local"
    )
    settingsLog.applyCloudState(
      settingsSnapshot {
        provided(provider.id, mapOf("a" to "common", "b" to "cloud", "c" to "cloud"))
      }, "Remote"
    )

    settingsLog.advanceMaster()

    assertEquals(listOf<Map<String, String>?>(commonState), provider.mergeBases, "The provider must get the common state as the base")
    settingsLog.collectCurrentSnapshot().assertSettingsSnapshot {
      fileState("options/editor.xml", "Editor Initial")
      provided(provider.id, mapOf("a" to "ide", "b" to "ide", "c" to "cloud"))
    }
  }

  @Test
  @TestFor(issues = ["IJPL-264647"])
  fun `merge conflict in the file of a settings provider has no base when the common state has no such file`() {
    val provider = registerNamedValuesProvider()
    val editorXml = (configDir / "options" / "editor.xml").write("Editor Initial")
    val settingsLog = initializeGitSettingsLog(editorXml)

    settingsLog.applyIdeState(
      settingsSnapshot {
        provided(provider.id, mapOf("a" to "ide"))
      }, "Local"
    )
    settingsLog.applyCloudState(
      settingsSnapshot {
        provided(provider.id, mapOf("a" to "cloud", "b" to "cloud"))
      }, "Remote"
    )

    settingsLog.advanceMaster()

    assertEquals(listOf<Map<String, String>?>(null), provider.mergeBases)
    settingsLog.collectCurrentSnapshot().assertSettingsSnapshot {
      fileState("options/editor.xml", "Editor Initial")
      provided(provider.id, mapOf("a" to "ide", "b" to "cloud"))
    }
  }

  private fun registerNamedValuesProvider(): NamedValuesSettingsProvider {
    val provider = NamedValuesSettingsProvider()
    ApplicationManager.getApplication().registerExtension(SettingsProvider.SETTINGS_PROVIDER_EP, provider, disposable)
    return provider
  }

  @Test
  fun `merge conflict should be resolved as last modified for the particular file`() {
    val editorXml = (configDir / "options" / "editor.xml").write("Editor Initial")
    val lafXml = (configDir / "options" / "laf.xml").write("LaF Initial")
    val generalXml = (configDir / "options" / "ide.general.xml").write("General Initial")
    val diffXml = (configDir / "options" / "diff.xml").write("Diff Initial")

    val settingsLog = initializeGitSettingsLog(lafXml, editorXml, generalXml)

    settingsLog.applyIdeState(
      settingsSnapshot {
        fileState("options/editor.xml", "Editor Ide")
        fileState("options/ide.general.xml", "General Ide")
      }, "Local changes"
    )
    settingsLog.applyCloudState(
      settingsSnapshot {
        fileState("options/laf.xml", "LaF Cloud")
        fileState("options/diff.xml", "Diff Cloud")
      }, "Remote changes"
    )
    settingsLog.applyCloudState(
      settingsSnapshot {
        fileState("options/editor.xml", "Editor Cloud")
      }, "Remote changes"
    )
    settingsLog.applyIdeState(
      settingsSnapshot {
        fileState("options/laf.xml", "LaF Ide")
      }, "Local changes"
    )

    settingsLog.advanceMaster()

    assertEquals("Editor Cloud", (settingsSyncStorage / "options" / "editor.xml").readText(), "Incorrect content")
    assertEquals("LaF Ide", (settingsSyncStorage / "options" / "laf.xml").readText(), "Incorrect content")
    assertEquals("Diff Cloud", (settingsSyncStorage / "options" / "diff.xml").readText(), "Incorrect content")
    assertEquals("General Ide", (settingsSyncStorage / "options" / "ide.general.xml").readText(), "Incorrect content")
    assertMasterIsMergeOfIdeAndCloud()
  }

  @Test
  fun `use username from JBA`() {
    val jbaEmail = "some-jba-email@jba-mail.com"
    val jbaName = "JBA Name"

    userData = SettingsSyncUserData("mockId", MOCK_CODE, jbaName, jbaEmail)
    checkUsernameEmail(jbaName, jbaEmail)
  }

  @Test
  @TestFor(issues = ["EA-844607"])
  fun `use empty email if JBA doesn't provide one`() {
    val jbaName = "JBA Name 2"

    userData = SettingsSyncUserData(jbaName, "dummy", jbaName, null)
    checkUsernameEmail(jbaName, "")
  }

  @Test
  @TestFor(issues = ["EA-844607"])
  fun `use empty name if JBA doesn't provide one`() {
    userData = SettingsSyncUserData("empty", "dummy", null, null)
    checkUsernameEmail("", "")
  }

  @Test
  @TestFor(issues = ["IDEA-340175"])
  fun `unlock git refs heads`() {
    val gitSettingsLog = initializeGitSettingsLog()
    Disposer.dispose(gitSettingsLog)
    val headsDir = settingsSyncStorage / ".git" / "refs" / "heads"
    val branchNames = headsDir.listDirectoryEntries().map { it.name }
    assertTrue(branchNames.containsAll(listOf("master", "cloud", "ide")))
    val locks = mutableListOf<Path>()
    branchNames.forEach { branchName ->
      locks.add((headsDir / "$branchName.lock").also { path -> path.createFile() })
    }
    try {
      val newGitSettingsLog = initializeGitSettingsLog()
      fail<Unit>("Should have failed")
    } catch (ex: Exception) {}

    locks.forEach {
      it.setLastModifiedTime(FileTime.fromMillis(System.currentTimeMillis() - 7000L))
    }
    val newGitSettingsLog = initializeGitSettingsLog()
    assertTrue(locks.none {it.exists()})

  }

  @Test
  @TestFor(issues = ["IDEA-305967"])
  fun `unlock git if locked`() {
    val gitSettingsLog = initializeGitSettingsLog()
    Disposer.dispose(gitSettingsLog)
    val indexLock  = settingsSyncStorage / ".git" / "index.lock"
    indexLock.createFile()
    val headLock  = settingsSyncStorage / ".git" / "HEAD.lock"
    headLock.createFile()
    try {
      val newGitSettingsLog = initializeGitSettingsLog()
      fail<Unit>("Should have failed")
    } catch (ex: Exception) {

    }
    indexLock.setLastModifiedTime(FileTime.fromMillis(System.currentTimeMillis() - 7000L))
    try {
      val newGitSettingsLog = initializeGitSettingsLog()
      fail<Unit>("Should have failed")
    } catch (ex: Exception) {

    }
    assertFalse(indexLock.exists())

    headLock.setLastModifiedTime(FileTime.fromMillis(System.currentTimeMillis() - 7000L))
    val newGitSettingsLog = initializeGitSettingsLog()
    assertFalse(headLock.exists())
  }

  @Test
  fun `test reset to state`() {
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")
    val settingsLog = initializeGitSettingsLog(editorXml)

    settingsLog.applyIdeState(settingsSnapshot {
      fileState("options/editor.xml", "State 1")
    }, "Local changes")
    val state1Hash = getRepository().headCommit().id.name
    settingsLog.applyIdeState(settingsSnapshot {
      fileState("options/editor.xml", "State 2")
      fileState("options/laf.xml", "Laf State 2")
    }, "Local changes")
    settingsLog.advanceMaster()

    settingsLog.collectCurrentSnapshot().assertSettingsSnapshot {
      fileState("options/editor.xml", "State 2")
      fileState("options/laf.xml", "Laf State 2")
    }

    settingsLog.restoreStateAt(state1Hash.toString())
    settingsLog.collectCurrentSnapshot().assertSettingsSnapshot {
      fileState("options/editor.xml", "State 1")
    }
  }

  @Test
  @TestFor(issues = ["IJPL-13080"])
  fun `drop and reinit settings sync if cannot init`() {
    val size = 16384
    drop_and_reinit_base( {
      val indexFile = getRepository().indexFile
      val zeroBytesArray = ByteArray(size)
      indexFile.writeBytes(zeroBytesArray)
      assertEquals(size.toLong(), indexFile.length())
    }, {
      val indexFile = getRepository().indexFile
      assertNotEquals(size, indexFile.length())
    })
  }

  @Test
  @TestFor(issues = ["IJPL-173307"])
  fun `drop and reinit settings sync if cannot init 2`() {
    drop_and_reinit_base( {
      val dir = getRepository().directory
      val refs = dir.resolve("refs")
      FileUtil.deleteRecursively(refs.toPath())
      assertFalse(refs.exists())
    }, {
      val dir = getRepository().directory
      val refs = dir.resolve("refs")
      assertTrue(refs.exists())
    })
  }

  private fun drop_and_reinit_base(damageAction: ()->Unit, verifyAction: ()->Unit) {
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    val editorContent = "editorContent"
    val state1 = "State 1"

    editorXml.writeText(editorContent)
    val settingsLog = initializeGitSettingsLog(editorXml)

    settingsLog.applyIdeState(settingsSnapshot {
      fileState("options/editor.xml", state1)
    }, "Local changes")
    val editorXmlSync = settingsSyncStorage / "options" / "editor.xml"
    assertEquals(state1, editorXmlSync.readText())


    settingsLog.applyIdeState(settingsSnapshot {
      fileState("options/editor.xml", state1)
    }, "Local changes")

    damageAction()

    try {
      DirCache.read(getRepository())
    }
    catch (ex: Exception) {
    }

    initializeGitSettingsLog(editorXml)
    getRepository().indexFile.length()
    assertTrue(editorXmlSync.exists() && editorXmlSync.readText() == editorContent)

    verifyAction()

    try {
      DirCache.read(getRepository())
    }
    catch (ex: Exception) {
      fail<Unit>("Shouldn't fail: ${ex.message}")
    }

  }

  @Test
  @TestFor(issues = ["IJPL-13061"])
  fun `drop for unfinished modifications`() {
    val editorXml = (configDir / "options" / "editor.xml").write("Editor Initial")
    val lafXml = (configDir / "options" / "laf.xml").write("LaF Initial")
    val generalXml = (configDir / "options" / "ide.general.xml").write("General Initial")

    val settingsLog = initializeGitSettingsLog(lafXml, editorXml)


    settingsLog.applyCloudState(
      settingsSnapshot {
        fileState("options/editor.xml", "Editor Cloud")
        fileState("options/ide.general.xml", "General Cloud")
      }, "Remote changes"
    )
    settingsLog.advanceMaster()

    settingsLog.applyIdeState(
      settingsSnapshot {
        fileState("options/editor.xml", "Editor Ide")
        fileState("options/ide.general.xml", "General Ide")
      }, "Local changes"
    )

    generalXml.write("General Cloud")
    (configDir / "settingsSync" / "options" / "ide.general.xml").write("General New")
    val repository = FileRepositoryBuilder()
      .setGitDir((configDir / "settingsSync"/ ".git").toFile())
      .setAutonomous(true).readEnvironment().build()
    val git = Git(repository)
    val addCommand = git.add()
    addCommand.addFilepattern("options/ide.general.xml")
    addCommand.call()

    initializeGitSettingsLog(lafXml, editorXml, generalXml)
  }

  private fun checkUsernameEmail(expectedName: String, expectedEmail: String) {
    arrayOf<FileAttribute<*>>()
    val editorXml = (configDir / "options" / "editor.xml").createParentDirectories().createFile()
    editorXml.writeText("editorContent")
    val settingsLog = initializeGitSettingsLog(editorXml)
    (settingsSyncStorage / ".git" / "config").writeText("""
[user]
        name = Gawr Gura
        email = just-email@non-existing.addr
""".trimIndent())
    settingsLog.applyIdeState(
      settingsSnapshot {
        fileState("options/editor.xml", "Editor Ide")
        fileState("options/ide.general.xml", "General Ide")
      }, "Local changes"
    )
    val headCommit = getRepository().headCommit()
    val author = headCommit.authorIdent
    val committer = headCommit.committerIdent
    assertEquals(expectedEmail, author.emailAddress)
    assertEquals(expectedEmail, committer.emailAddress)
    assertEquals(expectedName, author.name)
    assertEquals(expectedName, committer.name)
  }

  private fun initializeGitSettingsLog(vararg filesToCopyInitially: Path): GitSettingsLog {
    val settingsLog = GitSettingsLog(settingsSyncStorage, configDir, disposable, { userData }) {
      val fileStates = collectFileStatesFromFiles(filesToCopyInitially.toSet(), configDir)
      SettingsSnapshot(SettingsSnapshot.MetaInfo(Instant.now(), null), fileStates, plugins = null, emptyMap(), emptySet())
    }
    settingsLog.initialize()
    settingsLog.logExistingSettings()
    val masterPosition = settingsLog.advanceMaster()
    settingsLog.setCloudPosition(masterPosition)
    return settingsLog
  }

  private fun getRepository(): Repository {
    val dotGit = settingsSyncStorage.resolve(".git")
    return FileRepositoryBuilder.create(dotGit.toFile())
  }

  private fun assertMasterIsMergeOfIdeAndCloud() {
    getRepository().use { repository ->
      val walk = RevWalk(repository)
      try {
        val commit: RevCommit = walk.parseCommit(repository.findRef("master").objectId)
        walk.markStart(commit)
        val parents = commit.parents
        assertEquals(2, parents.size)
        val ide = repository.findRef("ide")!!
        val cloud = repository.findRef("cloud")!!
        val (parent1, parent2) = parents
        when (parent1.id) {
          ide.objectId -> {
            assertTrue(parent2.id == cloud.objectId)
          }
          cloud.objectId -> {
            assertTrue(parent2.id == ide.objectId)
          }
          else -> {
            fail<Unit>("Neither ide nor cloud are parents of master")
          }
        }
        walk.dispose()
      }
      finally {
        walk.dispose()
        walk.close()
      }
    }
  }

  /**
   * Stores one value per name, as one `name=value` line each. Its merge takes the value of the side that changed it
   * since the base, so it needs the base to tell which side that is. When both sides changed a value, the newer side wins.
   */
  private class NamedValuesSettingsProvider : SettingsProvider<Map<String, String>> {
    /** Holds the base of each merge, in the order of the calls. */
    val mergeBases = mutableListOf<Map<String, String>?>()

    override val id: String = "testNamedValues"
    override val fileName: String = "values.txt"

    override fun collectCurrentSettings(): Map<String, String>? = null

    override fun applyNewSettings(newSettings: Map<String, String>) {}

    override fun serialize(settings: Map<String, String>): String = settings.entries.joinToString("\n") { "${it.key}=${it.value}" }

    override fun deserialize(text: String): Map<String, String> =
      text.lines().filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=') }

    override fun mergeStates(base: Map<String, String>?, older: Map<String, String>, newer: Map<String, String>): Map<String, String> {
      mergeBases.add(base)
      val result = LinkedHashMap<String, String>()
      for (name in older.keys + newer.keys) {
        val value = if (newer[name] == base?.get(name)) older[name] else newer[name]
        if (value != null) result[name] = value
      }
      return result
    }
  }
}
