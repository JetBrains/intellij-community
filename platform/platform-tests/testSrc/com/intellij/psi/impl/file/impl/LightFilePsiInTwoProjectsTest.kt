// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.lang.xml.XMLLanguage
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.impl.source.resolve.FileContextUtil
import com.intellij.psi.xml.XmlFile
import com.intellij.testFramework.EdtTestUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.EnumSet

/**
 * The behavior when two projects hold PSI of one [LightVirtualFile].
 * `LightFileViewProviderCache.checkLightFileHasNoOtherPsi` reports this state only for PSI with no event system, and each test lets the report pass.
 */
@TestApplication
internal class LightFilePsiInTwoProjectsTest {
  private companion object {
    const val CONFLICT_MESSAGE = "Light files should have PSI only in one project"

    val projectAFixture = projectFixture(openAfterCreation = true)
    val projectBFixture = projectFixture(openAfterCreation = true)
    val tempDirFixture = tempPathFixture()
  }

  private val projectA get() = projectAFixture.get()
  private val projectB get() = projectBFixture.get()
  private var conflicts = 0

  @Test
  fun `a document change reaches the PSI of both projects`() {
    val file = LightVirtualFile("a.txt", PlainTextFileType.INSTANCE, "abc")
    val psiA = findFile(projectA, file)
    val psiB = findFile(projectB, file)
    assertEquals(0, conflicts, "the check does not report PSI with the event system on")
    val document = document(file)

    WriteCommandAction.runWriteCommandAction(projectA) { document.insertString(0, "x") }

    commitAll(projectA)
    commitAll(projectB)
    assertEquals("xabc", text(psiA))
    assertEquals("xabc", text(psiB))
  }

  @Test
  fun `a PSI change in one project reaches the PSI of the other project`() {
    val file = LightVirtualFile("a.xml", XMLLanguage.INSTANCE, "<a/>")
    val psiA = findFile(projectA, file) as XmlFile
    val psiB = findFile(projectB, file)
    assertEquals(0, conflicts, "the check does not report PSI with the event system on")
    val document = document(file)

    WriteCommandAction.runWriteCommandAction(projectA) {
      psiA.rootTag!!.name = "b"
      PsiDocumentManager.getInstance(projectA).doPostponedOperationsAndUnblockDocument(document)
    }
    commitAll(projectB)

    assertEquals("<b/>", runReadActionBlocking { document.text })
    assertEquals("<b/>", text(psiB))
  }

  @Test
  fun `a document loaded after a PSI change keeps the change`() {
    val file = LightVirtualFile("b.xml", XMLLanguage.INSTANCE, "<a/>")
    findFile(projectA, file)
    findFile(projectB, file)
    assertEquals(0, conflicts, "the check does not report PSI with the event system on")
    // FileDocumentManagerBase.loadText takes the text of the light file from this provider
    val textSource = runReadActionBlocking { FileDocumentManager.getInstance().findCachedPsiInAnyProject(file) }
    assertNotNull(textSource)
    val otherProject = if (textSource!!.manager.project === projectA) projectB else projectA
    val otherPsi = findFile(otherProject, file) as XmlFile
    assertEquals(null, runReadActionBlocking { FileDocumentManager.getInstance().getCachedDocument(file) }, "no document before the change")

    WriteCommandAction.runWriteCommandAction(otherProject) { otherPsi.rootTag!!.name = "b" }
    val document = document(file)

    assertEquals("<b/>", text(otherPsi))
    assertEquals("<b/>", runReadActionBlocking { document.text }, "the document keeps the PSI change of the other project")
    commitAll(projectA)
    commitAll(projectB)
    assertEquals("<b/>", text(textSource.getPsi(textSource.baseLanguage)!!), "the PSI of the text source follows the change")
  }

  @Test
  fun `a document loaded after a change of non-physical PSI keeps the change in one project`() {
    val psiFile = createNonPhysicalFile(projectA)
    val file = psiFile.viewProvider.virtualFile

    WriteCommandAction.runWriteCommandAction(projectA) { psiFile.rootTag!!.name = "b" }
    val document = document(file as LightVirtualFile)

    assertEquals(0, conflicts)
    assertEquals("<b/>", text(psiFile))
    assertEquals("<b/>", runReadActionBlocking { document.text })
  }

  @Test
  fun `a document loaded after a change of non-physical PSI loses the change in two projects`() {
    val openProjects = ProjectManager.getInstance().openProjects.filter { it === projectA || it === projectB }
    val (textSourceProject, nonPhysicalProject) = openProjects
    val nonPhysicalPsi = createNonPhysicalFile(nonPhysicalProject)
    val file = nonPhysicalPsi.viewProvider.virtualFile as LightVirtualFile
    val textSourcePsi = findFile(textSourceProject, file)
    assertEquals(1, conflicts, "the check reports PSI with no event system")
    assertSame(textSourceProject, runReadActionBlocking { FileDocumentManager.getInstance().findCachedPsiInAnyProject(file) }!!.manager.project)
    assertEquals(null, runReadActionBlocking { FileDocumentManager.getInstance().getCachedDocument(file) }, "no document before the change")

    WriteCommandAction.runWriteCommandAction(nonPhysicalProject) { nonPhysicalPsi.rootTag!!.name = "b" }
    val document = document(file)

    assertEquals("<b/>", text(nonPhysicalPsi))
    assertEquals("<a/>", text(textSourcePsi))
    assertTrue(runReadActionBlocking { PsiDocumentManager.getInstance(nonPhysicalProject).isCommitted(document) },
               "the project of the change sees a committed document")
    assertEquals("<a/>", runReadActionBlocking { document.text }, "the document takes the text of the PSI of the other project")
  }

  @Test
  fun `a document loaded after a change of PSI with a non-physical host loses the change in two projects`() {
    val (textSourceProject, hostedProject) = ProjectManager.getInstance().openProjects.filter { it === projectA || it === projectB }
    val file = LightVirtualFile("e.xml", XMLLanguage.INSTANCE, "<a/>")
    val hostedPsi = findFile(hostedProject, file) as XmlFile
    val host = createNonPhysicalFile(hostedProject)
    runReadActionBlocking {
      hostedPsi.putUserData(FileContextUtil.INJECTED_IN_ELEMENT, SmartPointerManager.createPointer(host.rootTag!!))
    }
    val textSourcePsi = findFile(textSourceProject, file)
    assertEquals(1, conflicts, "the check reports PSI with a non-physical host")
    assertSame(textSourceProject, runReadActionBlocking { FileDocumentManager.getInstance().findCachedPsiInAnyProject(file) }!!.manager.project)
    assertEquals(null, runReadActionBlocking { FileDocumentManager.getInstance().getCachedDocument(file) }, "no document before the change")

    WriteCommandAction.runWriteCommandAction(hostedProject) { hostedPsi.rootTag!!.name = "b" }
    val document = document(file)

    assertEquals("<b/>", text(hostedPsi))
    assertEquals("<a/>", text(textSourcePsi))
    assertEquals("<a/>", runReadActionBlocking { document.text }, "the document takes the text of the PSI of the other project")
  }

  @Test
  fun `a closed project leaves no reference in the light file`(@TestDisposable disposable: Disposable) {
    val file = LightVirtualFile("c.txt", PlainTextFileType.INSTANCE, "abc")
    val projectC = PlatformTestUtil.loadAndOpenProject(tempDirFixture.get().resolve("c"), disposable)
    findFile(projectA, file)
    findFile(projectC, file)
    assertEquals(0, conflicts, "the check does not report PSI with the event system on")

    PlatformTestUtil.forceCloseProjectWithoutSaving(projectC)

    val projects = file.userMap.keys.mapNotNull { key -> (file.getUserData(key) as? FileViewProvider)?.manager?.project }
    assertEquals(listOf(projectA), projects, "the light file keeps only the view provider of the open project")
  }

  private fun findFile(project: Project, file: LightVirtualFile): PsiFile {
    var psiFile: PsiFile? = null
    LoggedErrorProcessor.executeWith<RuntimeException>(object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> =
        if (message.startsWith(CONFLICT_MESSAGE)) {
          conflicts++
          EnumSet.noneOf(Action::class.java)
        }
        else {
          super.processError(category, message, details, t)
        }
    }) {
      psiFile = runReadActionBlocking { PsiManager.getInstance(project).findFile(file) }
    }
    return psiFile!!
  }

  private fun createNonPhysicalFile(project: Project): XmlFile = runReadActionBlocking {
    PsiFileFactory.getInstance(project).createFileFromText("d.xml", XMLLanguage.INSTANCE, "<a/>", false, false) as XmlFile
  }

  private fun document(file: LightVirtualFile): Document =
    runReadActionBlocking { FileDocumentManager.getInstance().getDocument(file)!! }


  private fun commitAll(project: Project) {
    EdtTestUtil.runInEdtAndWait<RuntimeException> { PsiDocumentManager.getInstance(project).commitAllDocuments() }
  }

  private fun text(psiFile: PsiFile): String = runReadActionBlocking { psiFile.text }
}
