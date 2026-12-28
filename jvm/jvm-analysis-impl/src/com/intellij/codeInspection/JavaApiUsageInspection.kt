// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection

import com.intellij.analysis.JvmAnalysisBundle
import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.intention.QuickFixFactory
import com.intellij.codeInspection.apiUsage.ApiUsageProcessor
import com.intellij.codeInspection.apiUsage.ApiUsageUastVisitor
import com.intellij.codeInspection.options.OptDropdown
import com.intellij.codeInspection.options.OptPane
import com.intellij.codeInspection.options.OptPane.dropdown
import com.intellij.codeInspection.options.OptPane.option
import com.intellij.codeInspection.options.OptPane.pane
import com.intellij.codeInspection.options.OptionController
import com.intellij.java.JavaBundle
import com.intellij.java.codeserver.core.JavaPreviewFeatureUtil
import com.intellij.openapi.module.JdkApiCompatibilityService
import com.intellij.openapi.module.LanguageLevelUtil
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.projectRoots.JavaSdkVersion
import com.intellij.openapi.projectRoots.JavaVersionService
import com.intellij.pom.java.LanguageLevel
import com.intellij.psi.CommonClassNames
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiJavaCodeReferenceElement
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.PsiUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.uast.UastVisitorAdapter
import com.siyeh.ig.callMatcher.CallMatcher
import org.jdom.Element
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UComment
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UImportStatement
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.getContainingUClass
import org.jetbrains.uast.getUastParentOfType
import org.jetbrains.uast.textRange

private const val EFFECTIVE_LL = "effectiveLL"

/**
 * To add the support for new API in the most recent JDK execute:
 * - Generate apiXX.txt by running [com.intellij.codeInspection.tests.JavaApiUsageGenerator#testCollectSinceApiUsages]
 * - Put the generated text file under community/java/java-analysis-api/resources/com/intellij/openapi/module
 */
class JavaApiUsageInspection : AbstractBaseUastLocalInspectionTool() {
  override fun getDefaultLevel(): HighlightDisplayLevel = HighlightDisplayLevel.ERROR

  private var effectiveLanguageLevel: LanguageLevel? = null

  override fun getOptionsPane(): OptPane {
    var levels: List<OptDropdown.Option> = LanguageLevel.entries.map { option(it.name, it.presentableText) }
    levels = listOf(option("null", JavaBundle.message("label.forbid.api.usages.project"))) + levels
    return pane(
      dropdown("effectiveLanguageLevel", JavaBundle.message("label.forbid.api.usages"), *levels.toTypedArray())
    )
  }

  override fun getOptionController(): OptionController {
    return super.getOptionController().onValue(
      "effectiveLanguageLevel",
      { effectiveLanguageLevel?.name ?: "null" },
      { value -> effectiveLanguageLevel = if (value == "null") null else LanguageLevel.valueOf(value) }
    )
  }

  override fun readSettings(node: Element) {
    val element = node.getChild(EFFECTIVE_LL)
    if (element != null) {
      effectiveLanguageLevel = element.getAttributeValue(PsiAnnotation.DEFAULT_REFERENCED_METHOD_NAME)?.let {
        LanguageLevel.valueOf(it)
      }
    }
  }

  override fun writeSettings(node: Element) {
    if (effectiveLanguageLevel != null) {
      val llElement = Element(EFFECTIVE_LL)
      llElement.setAttribute(PsiAnnotation.DEFAULT_REFERENCED_METHOD_NAME, effectiveLanguageLevel.toString())
      node.addContent(llElement)
    }
  }

  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean, session: LocalInspectionToolSession): PsiElementVisitor =
    UastVisitorAdapter(JavaApiUsageVisitor(JavaApiUsageProcessor(isOnTheFly, holder), holder, isOnTheFly), true)

  inner class JavaApiUsageVisitor(
    apiUsageProcessor: ApiUsageProcessor,
    private val holder: ProblemsHolder,
    private val isOnTheFly: Boolean
  ) : ApiUsageUastVisitor(apiUsageProcessor) {
    private inline val defaultMethods get() = CallMatcher
      .exactInstanceCall(CommonClassNames.JAVA_UTIL_ITERATOR, "remove")
      .parameterCount(0)

    private inline val overrideModifierLanguages get() = listOf("kotlin", "scala")

    override fun visitClass(node: UClass): Boolean {
      val javaPsi = node.javaPsi
      if (!javaPsi.hasModifierProperty(PsiModifier.ABSTRACT) && javaPsi !is PsiTypeParameter) { // Don't go into classes (anonymous, locals).
        val module = ModuleUtilCore.findModuleForPsiElement(javaPsi) ?: return true
        val effectiveLanguageLevel = getEffectiveLanguageLevel(module)
        if (!effectiveLanguageLevel.isAtLeast(LanguageLevel.JDK_1_8)) {
          val version = JavaVersionService.getInstance().getJavaSdkVersion(javaPsi)
          if (version != null && version.isAtLeast(JavaSdkVersion.JDK_1_8)) {
            val signatures = javaPsi.visibleSignatures.filter { signature -> defaultMethods.methodMatches(signature.method) }
            if (signatures.isNotEmpty()) {
              val jdkName = effectiveLanguageLevel.shortText
              val message = if (signatures.size == 1) {
                JvmAnalysisBundle.message("jvm.inspections.1.8.problem.single.descriptor", signatures.first().name, jdkName)
              }
              else {
                JvmAnalysisBundle.message("jvm.inspections.1.8.problem.descriptor", signatures.size, jdkName)
              }
              holder.registerUProblem(node, message, LocalQuickFix.from(QuickFixFactory.getInstance().createImplementMethodsFix(javaPsi))!!)
            }
          }
        }
      }
      return true
    }

    override fun visitMethod(node: UMethod): Boolean {
      if (node.isConstructor) {
        checkImplicitCallOfSuperEmptyConstructor(node)
      }
      else {
        processMethodOverriding(node)
      }
      return true
    }

    private fun processMethodOverriding(method: UMethod) {
      val overrideAnnotation = method.findAnnotation(CommonClassNames.JAVA_LANG_OVERRIDE)
      val hasOverrideModifier = overrideModifierLanguages.contains(method.sourcePsi?.language?.id)
      if (overrideAnnotation == null && !hasOverrideModifier) return
      val sourcePsi = method.sourcePsi ?: return
      val module = ModuleUtilCore.findModuleForPsiElement(sourcePsi) ?: return
      val languageLevel = getEffectiveLanguageLevel(module)
      val overriddenMethods = method.javaPsi.findSuperMethods(true)
      val firstCompatibleLanguageLevel = overriddenMethods.mapNotNull { overriddenMethod ->
        JdkApiCompatibilityService.getInstance().firstCompatibleLanguageLevel(overriddenMethod, languageLevel)
      }.minOrNull() ?: return
      val toHighlight = overrideAnnotation?.uastAnchor?.sourcePsi ?: method.uastAnchor?.sourcePsi ?: return
      registerError(toHighlight, firstCompatibleLanguageLevel, holder, isOnTheFly)
    }
  }

  inner class JavaApiUsageProcessor(private val isOnTheFly: Boolean, private val holder: ProblemsHolder) : ApiUsageProcessor {

    private inline val ignored6ClassesApi get() = setOf("java.awt.geom.GeneralPath")
    private inline val generifiedClasses get() = setOf("javax.swing.JComboBox", "javax.swing.ListModel", "javax.swing.JList")

    override fun processImportReference(sourceNode: UElement, target: PsiModifierListOwner) {
      if (target !is PsiClass) return
      var parent = sourceNode.uastParent ?: return
      while (parent is UReferenceExpression) {
        val uastParent = parent.uastParent
        if (uastParent is UImportStatement || uastParent !is UReferenceExpression) break
        parent = uastParent
      }
      if (sourceNode.uastParent == parent ||
        sourceNode.textRange?.endOffset == parent.textRange?.endOffset) return
      processReference(sourceNode, target, null)
    }

    override fun processConstructorInvocation(
      sourceNode: UElement, instantiatedClass: PsiClass, constructor: PsiMethod?, subclassDeclaration: UClass?,
    ) {
      constructor ?: return
      val sourcePsi = sourceNode.sourcePsi ?: return
      val module = ModuleUtilCore.findModuleForPsiElement(sourcePsi) ?: return
      val languageLevel = getEffectiveLanguageLevel(module)
      val firstCompatibleLanguageLevel = JdkApiCompatibilityService.getInstance()
                                           .firstCompatibleLanguageLevel(constructor, languageLevel) ?: return
      registerError(sourcePsi, firstCompatibleLanguageLevel, holder, isOnTheFly)
    }

    override fun processReference(sourceNode: UElement, target: PsiModifierListOwner, qualifier: UExpression?) {
      val sourcePsi = sourceNode.sourcePsi ?: return
      if (target !is PsiMember) return
      var languageLevel: LanguageLevel? = null
      val file = sourcePsi.containingFile
      val module = ModuleUtilCore.findModuleForPsiElement(file)
      if (module != null) {
        languageLevel = getEffectiveLanguageLevel(module)
        if (languageLevel.isUnsupported) {
          languageLevel = languageLevel.getNonPreviewLevel()
        }
      }
      else if (file.virtualFile is LightVirtualFile) {
        //it is necessary for generated files (for example, check completions)
        languageLevel = file.getUserData(PsiUtil.FILE_LANGUAGE_LEVEL_KEY)
      }
      if (languageLevel == null) return
      val info = JdkApiCompatibilityService.getInstance().firstCompatibleLanguageLevelInfo(target, languageLevel)
      if (info != null) {
        val psiClass = if (qualifier != null) {
          PsiUtil.resolveClassInType(qualifier.getExpressionType())
        }
        else {
          sourceNode.getContainingUClass()?.javaPsi
        }
        if (psiClass != null) {
          if (isIgnored(psiClass)) return
          for (superClass in psiClass.supers) {
            if (isIgnored(superClass)) return
          }
        }

        var level = info.firstAppearLevel()
        val outOfPreviewLevel = info.outOfPreviewLevel()
        if (outOfPreviewLevel != null) {
          val sdkLevel = JavaVersionService.getInstance().getJavaSdkVersion(file)?.maxLanguageLevel
          if (sdkLevel != null && sdkLevel.isAtLeast(level)) {
            if (sdkLevel == languageLevel || languageLevel.isPreview) {
              // At current SDK level, the API is usable but in preview, so we should not report it
              return
            }
            if (sdkLevel.isAtLeast(outOfPreviewLevel)) {
              level = outOfPreviewLevel
            }
          }
          else {
            level = outOfPreviewLevel
          }
        }
        if (sourcePsi is PsiJavaCodeReferenceElement) {
          val previewFeatureUsage = JavaPreviewFeatureUtil.getPreviewFeatureUsage(sourcePsi, target)
          val previewLevel = level.getPreviewLevel()
          if (previewFeatureUsage != null && previewLevel != null) {
            level = previewLevel
          }
        }

        registerError(sourcePsi, level, holder, isOnTheFly)
      }
      else if (target is PsiClass && !languageLevel.isAtLeast(LanguageLevel.JDK_1_7)) {
        for (generifiedClass in generifiedClasses) {
          if (InheritanceUtil.isInheritor(target, generifiedClass) && !isRawInheritance(generifiedClass, target, mutableSetOf())) {
            val message = JvmAnalysisBundle.message(
              "jvm.inspections.1.7.problem.descriptor",
              languageLevel.toJavaVersion().feature
            )
            holder.registerProblem(sourcePsi, message)
            break
          }
        }
      }
    }

    private fun isRawInheritance(generifiedClassQName: String, currentClass: PsiClass, visited: MutableSet<in PsiClass>): Boolean {
      return currentClass.superTypes.any { classType ->
        if (classType.isRaw) return true
        val resolveResult = classType.resolveGenerics()
        val superClass = resolveResult.element ?: return@any false
        visited.add(superClass) &&
        InheritanceUtil.isInheritor(superClass, generifiedClassQName) &&
        isRawInheritance(generifiedClassQName, superClass, visited)
      }
    }

    private fun isIgnored(psiClass: PsiClass): Boolean {
      val qualifiedName = psiClass.qualifiedName
      return qualifiedName != null && ignored6ClassesApi.contains(qualifiedName)
    }
  }

  private fun registerError(reference: PsiElement, sinceLanguageLevel: LanguageLevel, holder: ProblemsHolder, isOnTheFly: Boolean) {
    if (reference.getUastParentOfType<UComment>() != null) return
    val message = if (sinceLanguageLevel.isPreview) {
      JvmAnalysisBundle.message("jvm.inspections.1.5.problem.descriptor.preview", sinceLanguageLevel.toJavaVersion().toFeatureString())
    }
    else {
      JvmAnalysisBundle.message("jvm.inspections.1.5.problem.descriptor", sinceLanguageLevel.toJavaVersion().toFeatureString())
    }

    val fix = if (isOnTheFly) {
      QuickFixFactory.getInstance().createIncreaseLanguageLevelFix(sinceLanguageLevel) as LocalQuickFix
    }
    else null
    holder.registerProblem(reference, message, *LocalQuickFix.notNullElements(fix))
  }

  private fun getEffectiveLanguageLevel(module: Module): LanguageLevel {
    return effectiveLanguageLevel ?: LanguageLevelUtil.getEffectiveLanguageLevel(module)
  }
}
