// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.codeInspection.options.OptGroup
import com.intellij.codeInspection.options.OptMultiSelector
import com.intellij.model.SymbolPointer
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.vfs.CharsetToolkit
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.encoding.EncodingProjectManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.file.UpdateAddedFileProcessor
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.listeners.RefactoringEventData
import com.intellij.refactoring.listeners.RefactoringEventListener
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions
import com.intellij.refactoring.modplan.copy.ModPlanCopyProvider
import com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring
import com.intellij.refactoring.modplan.copy.impl.ModPlanCopyFilesQuestion
import com.intellij.refactoring.modplan.copy.impl.ModPlanCopyFlow
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.ModPlanTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.PathUtil
import java.nio.charset.StandardCharsets

/**
 * The copy of files and directories on the ModPlan engine: the generic provider, and test providers that own files by their first letter.
 */
class ModPlanCopyRefactoringTest : BasePlatformTestCase() {
  fun `test copies a directory into a directory that does not exist`() {
    val source = myFixture.addFileToProject("source/a.txt", "a").containingDirectory
    myFixture.addFileToProject("source/nested/b.txt", "b")
    myFixture.tempDirFixture.findOrCreateDir("source/empty")
    val root = source.virtualFile.parent

    copy(listOf(source), optionsTo(root.url + "/target/deep"))

    assertEquals("a", textOf(root.findFileByRelativePath("target/deep/source/a.txt")!!))
    assertEquals("b", textOf(root.findFileByRelativePath("target/deep/source/nested/b.txt")!!))
    assertNotNull(root.findFileByRelativePath("target/deep/source/empty"))
    assertEquals("a", textOf(source.virtualFile.findChild("a.txt")!!))
  }

  /** As in the legacy copy, an empty directory is copied too. */
  fun `test copies an empty directory`() {
    val source = myFixture.tempDirFixture.findOrCreateDir("source/empty")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    copy(listOf(PsiManager.getInstance(project).findDirectory(source)!!), optionsTo(target.url))

    assertNotNull(target.findChild("empty"))
  }

  /** Two files of one name from different directories go to one target directory: the copy writes one of them and does not fail. */
  /** The last copy wins, as the legacy copy overwrites the first copy with the default answer of its question. */
  fun `test two files of one name copied into one directory`() {
    val first = myFixture.addFileToProject("a/x.txt", "a")
    val second = myFixture.addFileToProject("b/x.txt", "b")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    copy(listOf(first, second), optionsTo(target.url))

    assertEquals("b", textOf(target.findChild("x.txt")!!))
  }

  fun `test copies one file under a new name`() {
    val file = myFixture.addFileToProject("source/a.txt", "a")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    copy(listOf(file), optionsTo(target.url).with(ModPlanCopyOptions.NEW_NAME, "b.txt"))

    assertEquals("a", textOf(target.findChild("b.txt")!!))
  }

  fun `test overwrites the chosen existing files and skips the others`() {
    val first = myFixture.addFileToProject("source/first.txt", "new first")
    val second = myFixture.addFileToProject("source/second.txt", "new second")
    val existingFirst = myFixture.addFileToProject("target/first.txt", "old first").virtualFile
    val existingSecond = myFixture.addFileToProject("target/second.txt", "old second").virtualFile
    val optionValues = optionsTo(existingFirst.parent.url)
      .withChosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES, listOf(existingFirst.path, existingSecond.path), listOf(existingFirst.path))

    copy(listOf(first, second), optionValues)

    assertEquals("new first", textOf(existingFirst))
    assertEquals("old second", textOf(existingSecond))
  }

  fun `test the existing files that the owner can append to are asked for the append and the others only for the overwrite`() {
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, listOf(TestProvider("a", "appended", appends = true)), testRootDisposable)
    val appended = myFixture.addFileToProject("source/a.txt", "new a")
    val overwritten = myFixture.addFileToProject("source/b.txt", "new b")
    val existingAppended = myFixture.addFileToProject("target/a.txt", "old a").virtualFile
    val existingOverwritten = myFixture.addFileToProject("target/b.txt", "old b").virtualFile
    val questions = ArrayList<ModPlanQuestion>()

    inBackground {
      val request = request(listOf(appended, overwritten), optionsTo(existingAppended.parent.url))
      val chain = { chainBuilder: ModPlanChainBuilder -> ModPlanCopyRefactoring.getInstance().chain(chainBuilder) }
      ModPlanTestUtil.runAnswering(request, chain) { question, values -> values.also { questions.add(question) } }
    }

    val form = assertInstanceOf(questions.single(), ModPlanQuestion.Form::class.java)
    assertEquals(listOf(ModPlanCopyOptions.APPENDED_FILES, ModPlanCopyOptions.OVERWRITTEN_FILES), form.options)
    val choicesById = form.pane.components().flatMap { (it as OptGroup).children() }.filterIsInstance<OptMultiSelector>()
      .associate { selector -> selector.bindId() to selector.elements().map { it.text } }
    assertEquals(listOf(existingAppended.presentableUrl), choicesById[ModPlanCopyOptions.APPENDED_FILES.id])
    assertEquals(listOf(existingAppended.presentableUrl, existingOverwritten.presentableUrl),
                 choicesById[ModPlanCopyOptions.OVERWRITTEN_FILES.id])
  }

  fun `test the append wins over the overwrite, and an existing file chosen for neither is skipped`() {
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, listOf(TestProvider("a", "appended", appends = true)), testRootDisposable)
    val appended = myFixture.addFileToProject("source/a1.txt", "new a1")
    val overwritten = myFixture.addFileToProject("source/a2.txt", "new a2")
    val skipped = myFixture.addFileToProject("source/a3.txt", "new a3")
    val existingAppended = myFixture.addFileToProject("target/a1.txt", "old a1").virtualFile
    val existingOverwritten = myFixture.addFileToProject("target/a2.txt", "old a2").virtualFile
    val existingSkipped = myFixture.addFileToProject("target/a3.txt", "old a3").virtualFile
    val existingPaths = listOf(existingAppended.path, existingOverwritten.path, existingSkipped.path)
    val optionValues = optionsTo(existingAppended.parent.url)
      .withChosenKeys(ModPlanCopyOptions.APPENDED_FILES, existingPaths, listOf(existingAppended.path))
      .withChosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES, existingPaths, listOf(existingAppended.path, existingOverwritten.path))

    copy(listOf(appended, overwritten, skipped), optionValues)

    assertEquals("old a1appended:new a1", textOf(existingAppended))
    assertEquals("appended:new a2", textOf(existingOverwritten))
    assertEquals("old a3", textOf(existingSkipped))
  }

  fun `test a copy into the copied directory is refused`() {
    val source = myFixture.addFileToProject("source/a.txt", "a").containingDirectory

    val request = request(listOf(source), optionsTo(source.virtualFile.url + "/inner"))
    val plan = inBackground { ModPlanCopyRefactoring.getInstance().plan(request) }

    val refusedPlan = assertInstanceOf(plan, ModPlan.RefusedPlan::class.java)
    assertEquals("Cannot place directory into itself.", refusedPlan.message)
  }

  fun `test a copy into a subdirectory of the copied directory is refused as in the legacy copy`() {
    val source = myFixture.addFileToProject("source/inner/a.txt", "a").containingDirectory.parentDirectory!!

    val request = request(listOf(source), optionsTo(source.virtualFile.url + "/inner"))
    val plan = inBackground { ModPlanCopyRefactoring.getInstance().plan(request) }

    val refusedPlan = assertInstanceOf(plan, ModPlan.RefusedPlan::class.java)
    assertEquals("Cannot place directory into its subdirectory.", refusedPlan.message)
  }

  fun `test a copy of a file onto itself is refused`() {
    val file = myFixture.addFileToProject("source/a.txt", "a")

    val plan = inBackground { ModPlanCopyRefactoring.getInstance().plan(request(listOf(file), optionsTo(file.virtualFile.parent.url))) }

    val refusedPlan = assertInstanceOf(plan, ModPlan.RefusedPlan::class.java)
    val expectedMessage = RefactoringBundle.message("dialog.message.file.already.exists.in.directory", "a.txt",
                                                    file.virtualFile.parent.presentableUrl)
    assertEquals(expectedMessage, refusedPlan.message)
  }

  fun `test the first provider in the extension order owns the file`() {
    val first = TestProvider("a", "first")
    val second = TestProvider("a", "second")
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, listOf(first, second), testRootDisposable)
    val file = myFixture.addFileToProject("source/a.txt", "text")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    copy(listOf(file), optionsTo(target.url))

    assertEquals("first:text", textOf(target.findChild("a.txt")!!))
    assertTrue(second.analyzedNames.isEmpty())
  }

  fun `test a file that no provider owns is copied as it is`() {
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, listOf(TestProvider("a", "owned")), testRootDisposable)
    val file = myFixture.addFileToProject("source/b.txt", "text")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    copy(listOf(file), optionsTo(target.url))

    assertEquals("text", textOf(target.findChild("b.txt")!!))
  }

  fun `test a file that its owner is legacy only for goes to the legacy copy`() {
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, listOf(TestProvider("a", "owned", legacyOnly = true)), testRootDisposable)
    val file = myFixture.addFileToProject("source/a.txt", "text")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    assertFalse(isSupported(listOf(file)))
    assertFalse(ModPlanCopyFlow.start(project, arrayOf(file), PsiManager.getInstance(project).findDirectory(target), false))
    assertNull(target.findChild("a.txt"))
  }

  /** As the legacy copy needs a dumb-aware copy handler, the owner of each file is dumb aware in dumb mode. */
  fun `test a directory with a file of an owner that is not dumb aware goes to the legacy copy in dumb mode`() {
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, listOf(TestProvider("a", "owned")), testRootDisposable)
    val source = myFixture.addFileToProject("source/a.txt", "a").containingDirectory
    myFixture.addFileToProject("source/b.txt", "b")

    assertTrue(isSupported(listOf(source)))
    assertFalse(DumbModeTestUtils.computeInDumbModeSynchronously(project) { isSupported(listOf(source)) })
  }

  fun `test a file that no provider owns is copied in dumb mode`() {
    val file = myFixture.addFileToProject("source/a.txt", "a")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    DumbModeTestUtils.runInDumbModeSynchronously(project) { copy(listOf(file), optionsTo(target.url)) }

    assertEquals("a", textOf(target.findChild("a.txt")!!))
  }

  fun `test a file that an update processor of the legacy copy updates is not supported`() {
    val processor = object : UpdateAddedFileProcessor() {
      override fun canProcessElement(element: PsiFile): Boolean = element.name == "updated.txt"

      override fun update(element: PsiFile, originalElement: PsiFile?) {
      }
    }
    ExtensionTestUtil.maskExtensions(ExtensionPointName.create("com.intellij.updateAddedFileProcessor"), listOf(processor),
                                     testRootDisposable)
    val updated = myFixture.addFileToProject("source/updated.txt", "text")
    val plain = myFixture.addFileToProject("source/plain.txt", "text")

    assertFalse(isSupported(listOf(updated)))
    assertFalse(isSupported(listOf(updated.containingDirectory)))
    assertTrue(isSupported(listOf(plain)))
  }

  fun `test the owner of the only file decides the target`() {
    val target = myFixture.tempDirFixture.findOrCreateDir("target")
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME,
                                     listOf(TestProvider("a", "owned", preparedTarget = ModPlanCopyProvider.Target(target.url, null, "c.txt"))),
                                     testRootDisposable)
    val file = myFixture.addFileToProject("source/a.txt", "text")

    copy(listOf(file), ModPlanOptionValues.EMPTY)

    assertEquals("owned:text", textOf(target.findChild("c.txt")!!))
  }

  fun `test the owner of a file of a directory decides the target and names its only file`() {
    val target = myFixture.tempDirFixture.findOrCreateDir("target")
    val preparedTarget = ModPlanCopyProvider.Target(target.url, null, "c.txt")
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, listOf(TestProvider("a", "owned", preparedTarget = preparedTarget)),
                                     testRootDisposable)
    val source = myFixture.addFileToProject("source/nested/a.txt", "text").containingDirectory.parentDirectory!!

    copy(listOf(source), ModPlanOptionValues.EMPTY)

    assertEquals("owned:text", textOf(target.findFileByRelativePath("source/nested/c.txt")!!))
  }

  fun `test the new file name is not applied to a directory with several files`() {
    val target = myFixture.tempDirFixture.findOrCreateDir("target")
    val preparedTarget = ModPlanCopyProvider.Target(target.url, null, "c.txt")
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, listOf(TestProvider("a", "owned", preparedTarget = preparedTarget)),
                                     testRootDisposable)
    val source = myFixture.addFileToProject("source/a.txt", "a").containingDirectory
    myFixture.addFileToProject("source/b.txt", "b")

    copy(listOf(source), ModPlanOptionValues.EMPTY)

    assertEquals("owned:a", textOf(target.findFileByRelativePath("source/a.txt")!!))
    assertEquals("b", textOf(target.findFileByRelativePath("source/b.txt")!!))
    assertNull(target.findFileByRelativePath("source/c.txt"))
  }

  fun `test the new name of the question of the files names the only directory`() {
    val source = myFixture.addFileToProject("source/a.txt", "a").containingDirectory
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    copy(listOf(source), optionsTo(target.url).with(ModPlanCopyOptions.NEW_NAME, "renamed"))

    assertEquals("a", textOf(target.findFileByRelativePath("renamed/a.txt")!!))
  }

  fun `test a null target of the owner refuses the copy`() {
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, listOf(TestProvider("a", "owned", prepares = true)), testRootDisposable)
    val file = myFixture.addFileToProject("source/a.txt", "text")

    val plan = inBackground { ModPlanCopyRefactoring.getInstance().plan(request(listOf(file), ModPlanOptionValues.EMPTY)) }

    assertInstanceOf(plan, ModPlan.RefusedPlan::class.java)
  }

  fun `test the question of the files asks the target of several files`() {
    val first = myFixture.addFileToProject("source/first.txt", "first")
    val second = myFixture.addFileToProject("source/second.txt", "second")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")
    val questions = ArrayList<ModPlanQuestion>()
    var answers = ModPlanOptionValues.EMPTY

    val plan = inBackground {
      val request = request(listOf(first, second), ModPlanOptionValues.EMPTY)
      val chain = { chainBuilder: ModPlanChainBuilder -> ModPlanCopyRefactoring.getInstance().chain(chainBuilder) }
      val step = ModPlanTestUtil.runAnswering(request, chain) { question, values ->
        questions.add(question)
        values.with(ModPlanCopyOptions.TARGET_PATH, target.url).also { answers = it }
      }
      step.run(ModPlanChain.withOptionValues(request, answers))
    }

    assertInstanceOf(questions.single(), ModPlanCopyFilesQuestion::class.java)
    assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute((plan as ModPlan.AcceptedPlan).execution, true))
    assertEquals("first", textOf(target.findChild("first.txt")!!))
    assertEquals("second", textOf(target.findChild("second.txt")!!))
  }

  fun `test the question of the files starts in the common parent directory of the subjects`() {
    val nested = myFixture.addFileToProject("source/nested/first.txt", "first")
    val second = myFixture.addFileToProject("source/second.txt", "second")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")
    val questions = ArrayList<ModPlanQuestion>()

    inBackground {
      val request = request(listOf(nested, second), ModPlanOptionValues.EMPTY)
      val chain = { chainBuilder: ModPlanChainBuilder -> ModPlanCopyRefactoring.getInstance().chain(chainBuilder) }
      ModPlanTestUtil.runAnswering(request, chain) { question, values ->
        questions.add(question)
        values.with(ModPlanCopyOptions.TARGET_PATH, target.url)
      }
    }

    val question = questions.single() as ModPlanCopyFilesQuestion
    val initialValues = question.fallback().storage()!!.load(ModPlanOptionValues.EMPTY)
    // The temporary directory of the light test is not local, so its path is its URL.
    assertEquals(second.virtualFile.parent.url, initialValues.get(ModPlanCopyOptions.TARGET_PATH))
  }

  /** As the dialog of the files, the fallback form of one file starts with its name; the form of two files has no new name. */
  fun `test the new name of the fallback form of the files starts with the name of the only file`() {
    val first = myFixture.addFileToProject("source/first.txt", "first")
    val second = myFixture.addFileToProject("source/second.txt", "second")
    val directoryUrl = first.virtualFile.parent.url

    val (oneFileValues, twoFilesValues) = inBackground {
      val oneFile = ModPlanCopyFilesQuestion(listOf(SymbolPointer.of(first)), directoryUrl)
      val twoFiles = ModPlanCopyFilesQuestion(listOf(SymbolPointer.of(first), SymbolPointer.of(second)), directoryUrl)
      oneFile.fallback().storage()!!.load(ModPlanOptionValues.EMPTY) to twoFiles.fallback().storage()!!.load(ModPlanOptionValues.EMPTY)
    }

    assertEquals("first.txt", oneFileValues.get(ModPlanCopyOptions.NEW_NAME))
    assertFalse(twoFilesValues.has(ModPlanCopyOptions.NEW_NAME))
  }

  fun `test the path of the fallback form of the files answers the target`() {
    val file = myFixture.addFileToProject("source/first.txt", "first")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")
    val questions = ArrayList<ModPlanQuestion>()
    var answers = ModPlanOptionValues.EMPTY

    val plan = inBackground {
      val request = request(listOf(file), ModPlanOptionValues.EMPTY)
      val chain = { chainBuilder: ModPlanChainBuilder -> ModPlanCopyRefactoring.getInstance().chain(chainBuilder) }
      val step = ModPlanTestUtil.runAnswering(request, chain) { question, values ->
        questions.add(question)
        values.with(ModPlanCopyOptions.TARGET_PATH, ModPlanCopyOptions.getTargetPath(project, target.url)).also { answers = it }
      }
      step.run(ModPlanChain.withOptionValues(request, answers))
    }

    assertInstanceOf(questions.single(), ModPlanCopyFilesQuestion::class.java)
    assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute((plan as ModPlan.AcceptedPlan).execution, true))
    assertEquals("first", textOf(target.findChild("first.txt")!!))
  }

  fun `test the target path is relative to the base path of the project`() {
    val basePath = project.basePath!!
    val directoryUrl = VfsUtilCore.pathToUrl("$basePath/src/p")

    assertEquals("src/p", ModPlanCopyOptions.getTargetPath(project, directoryUrl))
    assertEquals(directoryUrl, ModPlanCopyOptions.findTargetDirectoryUrl(project, "src/p"))
    assertEquals("", ModPlanCopyOptions.getTargetPath(project, VfsUtilCore.pathToUrl(basePath)))
    assertEquals(VfsUtilCore.pathToUrl(basePath), ModPlanCopyOptions.findTargetDirectoryUrl(project, ""))
  }

  fun `test the target path out of the project is absolute, and the one of a non-local directory is its URL`() {
    val outsidePath = PathUtil.getParentPath(project.basePath!!) + "/other"
    val outsideUrl = VfsUtilCore.pathToUrl(outsidePath)
    val temporaryUrl = "temp:///src/p"

    assertEquals(outsidePath, ModPlanCopyOptions.getTargetPath(project, outsideUrl))
    assertEquals(outsideUrl, ModPlanCopyOptions.findTargetDirectoryUrl(project, outsidePath))
    assertEquals(temporaryUrl, ModPlanCopyOptions.getTargetPath(project, temporaryUrl))
    assertEquals(temporaryUrl, ModPlanCopyOptions.findTargetDirectoryUrl(project, temporaryUrl))
  }

  fun `test the analysis of each copy gets the qualified names of all copies`() {
    val firstProvider = TestProvider("a", "first")
    val secondProvider = TestProvider("b", "second")
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, listOf(firstProvider, secondProvider), testRootDisposable)
    val first = myFixture.addFileToProject("source/a.txt", "a")
    val second = myFixture.addFileToProject("source/b.txt", "b")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    copy(listOf(first, second), optionsTo(target.url))

    val expectedNames = mapOf("x.a.txt" to "y.a.txt", "x.b.txt" to "y.b.txt")
    assertEquals(expectedNames, firstProvider.analyzedNames.single())
    assertEquals(expectedNames, secondProvider.analyzedNames.single())
  }

  fun `test the plan holds the conflicts of all copies`() {
    ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME,
                                     listOf(TestProvider("a", "first", conflict = "conflict of a"),
                                            TestProvider("b", "second", conflict = "conflict of b")),
                                     testRootDisposable)
    val first = myFixture.addFileToProject("source/a.txt", "a")
    val second = myFixture.addFileToProject("source/b.txt", "b")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    val plan = inBackground { ModPlanCopyRefactoring.getInstance().plan(request(listOf(first, second), optionsTo(target.url))) }

    val conflictMessages = (plan as ModPlan.AcceptedPlan).conflicts.conflicts.map { it.messages }
    assertEquals(listOf(listOf("conflict of a"), listOf("conflict of b")), conflictMessages)
  }

  fun `test the copy is opened in the editor only if the option is on`() {
    TestDialogManager.setTestDialog(TestDialog.OK, testRootDisposable)
    val file = myFixture.addFileToProject("source/a.txt", "a")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    copy(listOf(file), optionsTo(target.url))
    assertEmpty(FileEditorManager.getInstance(project).openFiles)

    copy(listOf(file), optionsTo(target.url + "/second").with(ModPlanCopyOptions.OPEN_IN_EDITOR, true))
    val opened = FileEditorManager.getInstance(project).openFiles.single()
    assertEquals("a.txt", opened.name)
    assertEquals("second", opened.parent.name)
  }

  /** As the legacy copy, the copy of a binary file, also in a directory, writes its bytes. */
  fun `test a directory with a binary file is copied with the bytes`() {
    val source = myFixture.addFileToProject("source/a.txt", "a").containingDirectory
    val bytes = byteArrayOf(-119, 80, 78, 71)
    addFile("source/image.png", bytes)
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    copy(listOf(source), optionsTo(target.url))

    assertEquals("a", textOf(target.findFileByRelativePath("source/a.txt")!!))
    assertEquals(bytes.toList(), target.findFileByRelativePath("source/image.png")!!.contentsToByteArray().toList())
  }

  /** No edit replaces the bytes of a file, so the copy deletes the overwritten file and creates it again, as the legacy copy does. */
  fun `test the copy of a binary file overwrites the chosen existing file`() {
    val image = addFile("source/image.png", byteArrayOf(1, 2, 3))
    val existing = addFile("target/image.png", byteArrayOf(4)).virtualFile
    val target = existing.parent
    val optionValues = optionsTo(target.url)
      .withChosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES, listOf(existing.path), listOf(existing.path))

    copy(listOf(image), optionValues)

    assertEquals(listOf<Byte>(1, 2, 3), target.findChild("image.png")!!.contentsToByteArray().toList())
  }

  /** The navigation finds the copy by its name, as the copy of the bytes creates the overwritten file again. */
  fun `test the overwritten file is opened in the editor`() {
    val file = myFixture.addFileToProject("source/a.txt", "new")
    val existing = myFixture.addFileToProject("target/a.txt", "old").virtualFile
    val optionValues = optionsTo(existing.parent.url)
      .withChosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES, listOf(existing.path), listOf(existing.path))
      .with(ModPlanCopyOptions.OPEN_IN_EDITOR, true)

    copy(listOf(file), optionValues)

    assertEquals(existing, FileEditorManager.getInstance(project).openFiles.single())
  }

  /** LSP creates only text files, so it asks whether the copy writes bytes. */
  fun `test a copy of a directory with a binary file has binary copies, a copy of text files has not`() {
    val textDirectory = myFixture.addFileToProject("text/a.txt", "a").containingDirectory
    val binaryDirectory = myFixture.addFileToProject("binary/a.txt", "a").containingDirectory
    addFile("binary/image.png", byteArrayOf(1))

    assertFalse(hasBinaryCopies(listOf(textDirectory)))
    assertTrue(hasBinaryCopies(listOf(binaryDirectory)))
  }

  /** Unlike the legacy copy, which publishes no refactoring event, the write of the copy publishes its start and its end, with no data. */
  fun `test the write publishes the refactoring events with no data`() {
    val file = myFixture.addFileToProject("source/a.txt", "a")
    val target = myFixture.tempDirFixture.findOrCreateDir("target")
    val events = ArrayList<String>()
    project.messageBus.connect(testRootDisposable).subscribe(RefactoringEventListener.REFACTORING_EVENT_TOPIC, object : RefactoringEventListener {
      override fun refactoringStarted(refactoringId: String, beforeData: RefactoringEventData?) {
        events.add("started $refactoringId $beforeData")
      }

      override fun refactoringDone(refactoringId: String, afterData: RefactoringEventData?) {
        events.add("done $refactoringId $afterData")
      }
    })

    val plan = inBackground { ModPlanCopyRefactoring.getInstance().plan(request(listOf(file), optionsTo(target.url))) }
    val acceptedPlan = plan as ModPlan.AcceptedPlan
    assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(acceptedPlan.execution, true, acceptedPlan.writeEvents))

    assertEquals(listOf("started refactoring.copyClass null", "done refactoring.copyClass null"), events)
  }

  /** The copy of the text would lose the BOM, so the copy writes the bytes, as the legacy copy does. */
  fun `test a file with a BOM is copied with the BOM`() {
    val bytes = CharsetToolkit.UTF8_BOM + "a".toByteArray()
    val file = addFile("source/a.txt", bytes)
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    copy(listOf(file), optionsTo(target.url))

    assertEquals(bytes.toList(), target.findChild("a.txt")!!.contentsToByteArray().toList())
  }

  /** The legacy copy saves the document first, so a document with unsaved changes is copied as its save writes it, with the BOM. */
  fun `test an unsaved document of a file with a BOM is copied with the BOM and its new text`() {
    val file = addFile("source/a.txt", CharsetToolkit.UTF8_BOM + "a".toByteArray())
    val document = FileDocumentManager.getInstance().getDocument(file.virtualFile)!!
    WriteCommandAction.runWriteCommandAction(project) { document.setText("b") }
    val target = myFixture.tempDirFixture.findOrCreateDir("target")

    copy(listOf(file), optionsTo(target.url))

    assertEquals((CharsetToolkit.UTF8_BOM + "b".toByteArray()).toList(), target.findChild("a.txt")!!.contentsToByteArray().toList())
  }

  /** The copy of the text would get the encoding of a new file, so the copy writes the bytes, as the legacy copy does. */
  fun `test a file of a directory in another encoding than a new file is copied with its bytes`() {
    val bytes = "é".toByteArray(StandardCharsets.ISO_8859_1)
    val file = addFile("source/a.txt", bytes)
    val encodingManager = EncodingProjectManager.getInstance(project)
    encodingManager.setEncoding(file.virtualFile, StandardCharsets.ISO_8859_1)
    try {
      val target = myFixture.tempDirFixture.findOrCreateDir("target")

      copy(listOf(file.containingDirectory), optionsTo(target.url))

      assertEquals(bytes.toList(), target.findFileByRelativePath("source/a.txt")!!.contentsToByteArray().toList())
    }
    finally {
      encodingManager.setEncoding(file.virtualFile, null)
    }
  }

  private fun addFile(path: String, bytes: ByteArray): PsiFile {
    val virtualFile = myFixture.tempDirFixture.createFile(path)
    runWriteAction { virtualFile.setBinaryContent(bytes) }
    return PsiManager.getInstance(project).findFile(virtualFile)!!
  }

  private fun isSupported(elements: List<PsiElement>): Boolean =
    inBackground { ModPlanCopyRefactoring.getInstance().isSupported(request(elements, ModPlanOptionValues.EMPTY)) }

  private fun hasBinaryCopies(elements: List<PsiElement>): Boolean =
    inBackground { ModPlanCopyRefactoring.getInstance().hasBinaryCopies(request(elements, ModPlanOptionValues.EMPTY)) }

  private fun optionsTo(directoryUrl: String): ModPlanOptionValues =
    ModPlanOptionValues.EMPTY.with(ModPlanCopyOptions.TARGET_PATH, directoryUrl)

  private fun request(elements: List<PsiElement>, optionValues: ModPlanOptionValues): ModPlanRequest =
    inBackground { ModPlanRequest(project, elements.map { SymbolPointer.of(it) }, optionValues) }

  private fun copy(elements: List<PsiElement>, optionValues: ModPlanOptionValues) {
    val request = request(elements, optionValues)
    val plan = inBackground {
      assertTrue(ModPlanCopyRefactoring.getInstance().isSupported(request))
      ModPlanCopyRefactoring.getInstance().plan(request)
    }
    val execution = (plan as ModPlan.AcceptedPlan).execution
    assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(execution, true))
  }

  private fun textOf(file: VirtualFile): String = FileDocumentManager.getInstance().getDocument(file)!!.text

  /**
   * Owns the files whose names start with [ownedPrefix], and writes [label] before the text of the copy; if [appends], an appended copy
   * writes it after the text of the existing file.
   *
   * @property analyzedNames the qualified names that each analysis got
   */
  private class TestProvider(
    private val ownedPrefix: String,
    private val label: String,
    private val legacyOnly: Boolean = false,
    private val prepares: Boolean = false,
    private val preparedTarget: ModPlanCopyProvider.Target? = null,
    private val conflict: String? = null,
    private val appends: Boolean = false,
  ) : ModPlanCopyProvider {
    val analyzedNames = ArrayList<Map<String, String>>()

    override fun isOwner(file: PsiFile): Boolean = file.name.startsWith(ownedPrefix)

    override fun isLegacyOnly(file: PsiFile): Boolean = legacyOnly

    override fun canAppendTo(copy: ModPlanCopyProvider.Copy): Boolean = appends

    override fun prepareRequest(chainBuilder: ModPlanChainBuilder): ModPlanChain<ModPlanCopyProvider.Target?> {
      return if (prepares || preparedTarget != null) {
        chainBuilder.passValue(preparedTarget)
      }
      else {
        super.prepareRequest(chainBuilder)
      }
    }

    override fun getCopiedQualifiedNames(copy: ModPlanCopyProvider.Copy): Map<String, String> =
      mapOf("x.${copy.original.element!!.name}" to "y.${copy.target.name}")

    override fun analyze(
      chainBuilder: ModPlanChainBuilder,
      copy: ModPlanCopyProvider.Copy,
      newQualifiedNames: Map<String, String>,
    ): ModPlanChain<ModPlanFinalStep<ModPlanAnalysisResult>> {
      return chainBuilder.finish {
        analyzedNames.add(newQualifiedNames)
        val original = copy.original.element!!
        val conflicts = conflict?.let { ModPlanConflicts.builder().broken(original, it).build() } ?: ModPlanConflicts.EMPTY
        val existingText = if (copy.isAppendedToTarget) original.manager.findFile(copy.target)!!.text else ""
        ModPlanAnalysisResult.Found(listOf(copy.writeText("$existingText$label:${original.text}")!!), conflicts)
      }
    }
  }
}
