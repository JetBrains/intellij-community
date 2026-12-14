// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.ide.JavaUiBundle
import com.intellij.ide.util.PsiNavigationSupport
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.CommonClassNames
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiField
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.PsiType
import com.intellij.psi.util.MethodSignatureUtil
import com.intellij.psi.util.PsiFormatUtil.SHOW_EXTENDS_IMPLEMENTS
import com.intellij.psi.util.PsiFormatUtil.SHOW_FQ_CLASS_NAMES
import com.intellij.psi.util.PsiFormatUtil.SHOW_NAME
import com.intellij.psi.util.PsiFormatUtil.SHOW_PARAMETERS
import com.intellij.psi.util.PsiFormatUtil.SHOW_RAW_TYPE
import com.intellij.psi.util.PsiFormatUtil.SHOW_TYPE
import com.intellij.psi.util.PsiFormatUtil.formatClass
import com.intellij.psi.util.PsiFormatUtil.formatMethod
import com.intellij.psi.util.PsiFormatUtil.formatVariable
import com.intellij.psi.util.TypeConversionUtil
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.LightColors
import com.intellij.util.diff.Diff
import java.util.function.Function
import javax.swing.JComponent

private val LOG = logger<LibrarySourceNotificationProvider>()

private const val FIELD = SHOW_NAME or SHOW_TYPE or SHOW_FQ_CLASS_NAMES or SHOW_RAW_TYPE
private const val METHOD = SHOW_NAME or SHOW_PARAMETERS or SHOW_RAW_TYPE
private const val PARAMETER = SHOW_TYPE or SHOW_FQ_CLASS_NAMES or SHOW_RAW_TYPE
private const val CLASS = SHOW_NAME or SHOW_FQ_CLASS_NAMES or SHOW_EXTENDS_IMPLEMENTS or SHOW_RAW_TYPE


internal class LibrarySourceNotificationProvider : EditorNotificationProvider {

  override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
    if (file.fileType is LanguageFileType && ProjectRootManager.getInstance(project).fileIndex.isInLibrarySource(file)) {
      val psiFile = PsiManager.getInstance(project).findFile(file)
      if (psiFile is PsiJavaFile) {
        val offender = psiFile.classes.find { differs(it) && !LibrarySourcesMismatchSuppressor.shouldSuppress(it) }
        if (offender != null) {
          val clsFile = offender.originalElement.containingFile?.virtualFile
          if (clsFile != null) {
            return Function {
              val panel = EditorNotificationPanel(LightColors.RED, EditorNotificationPanel.Status.Error)
              panel.text = JavaUiBundle.message("library.source.mismatch", offender.name)
              panel.createActionLabel(JavaUiBundle.message("library.source.open.class")) {
                if (!project.isDisposed && clsFile.isValid) {
                  PsiNavigationSupport.getInstance().createNavigatable(project, clsFile, -1).navigate(true)
                }
              }
              panel.createActionLabel(JavaUiBundle.message("library.source.show.diff")) {
                if (!project.isDisposed && clsFile.isValid) {
                  val cf = DiffContentFactory.getInstance()
                  val request = SimpleDiffRequest(null, cf.create(project, clsFile), cf.create(project, file), clsFile.path, file.path)
                  DiffManager.getInstance().showDiff(project, request)
                }
              }
              logMembers(offender)
              return@Function panel
            }
          }
        }
      }
    }

    return null
  }

  private fun differs(src: PsiClass): Boolean {
    val cls = src.originalElement
    return cls !== src && cls is PsiClass &&
           (differs(fields(src), fields(cls), ::sameField) ||
            differs(methods(src), methods(cls), ::sameMethod) ||
            differs(inners(src), inners(cls), ::sameHeader))
  }

  private fun <T : PsiMember> differs(srcMembers: List<T>, clsMembers: List<T>, same: (T, T) -> Boolean): Boolean {
    if (srcMembers.size != clsMembers.size) return true
    val clsByName = clsMembers.groupBy { it.name }
    return srcMembers.any { s -> clsByName[s.name].orEmpty().none { c -> same(s, c) } }
  }

  private fun sameField(s: PsiField, c: PsiField): Boolean =
    TypeConversionUtil.erasure(s.type) == TypeConversionUtil.erasure(c.type)

  private fun sameMethod(s: PsiMethod, c: PsiMethod): Boolean =
    MethodSignatureUtil.areErasedParametersEqual(s.getSignature(PsiSubstitutor.EMPTY), c.getSignature(PsiSubstitutor.EMPTY))

  private fun sameHeader(s: PsiClass, c: PsiClass): Boolean =
    supertypes(s) == supertypes(c)

  private fun supertypes(c: PsiClass): List<PsiType> =
    (c.extendsListTypes + c.implementsListTypes)
      .map { TypeConversionUtil.erasure(it) }
      .filterNot { it.equalsToText(CommonClassNames.JAVA_LANG_OBJECT) }

  private fun fields(c: PsiClass): List<PsiField> =
    c.fields.asList()

  private fun methods(c: PsiClass): List<PsiMethod> =
    c.methods.asList().filterNot(::ignoreMethod)

  private fun ignoreMethod(m: PsiMethod): Boolean =
    if (m.isConstructor) {
      m.parameterList.parametersCount == 0 // default constructor
    }
    else {
      m.name.contains("$\$bridge") // org.jboss.bridger.Bridger adds ACC_BRIDGE | ACC_SYNTHETIC to such methods
    }

  private fun inners(c: PsiClass): List<PsiClass> =
    c.innerClasses.asList()

  private fun format(f: PsiField) = formatVariable(f, FIELD, PsiSubstitutor.EMPTY)
  private fun format(m: PsiMethod) = formatMethod(m, PsiSubstitutor.EMPTY, METHOD, PARAMETER)
  private fun format(c: PsiClass) = formatClass(c, CLASS).removeSuffix(" extends java.lang.Object")

  private fun logMembers(offender: PsiClass): Unit =
    LOG.trace {
      val cls = offender.originalElement as? PsiClass ?: return
      val sourceMembers = formatMembers(offender)
      val clsMembers = formatMembers(cls)
      val diff = Diff.linesDiff(sourceMembers.toTypedArray(), clsMembers.toTypedArray()) ?: return
      "Class: ${cls.qualifiedName}\n${diff}"
    }

  private fun formatMembers(c: PsiClass): List<String> =
    fields(c).map(::format).sorted() + methods(c).map(::format).sorted() + inners(c).map(::format).sorted()
}
