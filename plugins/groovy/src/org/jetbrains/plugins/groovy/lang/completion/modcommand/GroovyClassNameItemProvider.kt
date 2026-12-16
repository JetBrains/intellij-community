// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.completion.modcommand

import com.intellij.codeInsight.completion.AllClassesGetter
import com.intellij.codeInsight.completion.JavaClassNameCompletionContributor
import com.intellij.codeInsight.completion.impl.BetterPrefixMatcher
import com.intellij.modcompletion.CommonCompletionItem
import com.intellij.modcompletion.ModCompletionItemPresentation
import com.intellij.modcompletion.ModCompletionItemProvider
import com.intellij.modcompletion.ModCompletionResult
import com.intellij.openapi.util.Iconable
import com.intellij.openapi.util.text.MarkupText
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiModifier
import org.jetbrains.plugins.groovy.lang.completion.GrMainCompletionProvider
import org.jetbrains.plugins.groovy.lang.completion.processVariants
import org.jetbrains.plugins.groovy.lang.psi.GroovyPsiElementFactory
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.types.GrCodeReferenceElement

/**
 * Class names for ModCompletion: in a type (`new Foo`, `Foo x`, `List<Foo>`, `catch (Foo e)`, `@Foo`), in the name of a variable declared
 * without a type that may still become its type (`private Foo`), and in an expression.
 *
 * In a type, the classes, packages and type parameters the reference can refer to come first, as [processVariants] finds them.
 * Then, when the name may start a class name and the prefix is not empty, come the classes of the project and its libraries that the
 * reference cannot refer to yet; inserting one adds the import, see [GroovyClassCompletionItem]. The classic completion offers them on the
 * second invocation only ([org.jetbrains.plugins.groovy.lang.completion.GroovyNoVariantsDelegator]), but the language server invokes
 * the completion once, so they come on the first invocation, as in Java (`NonImportedClassProvider`): only the names starting with the
 * prefix.
 *
 * In an expression, the classes it can refer to are offered by [GroovyReferenceItemProvider] with the variables and methods, so only
 * the other classes come from here.
 */
internal class GroovyClassNameItemProvider : ModCompletionItemProvider {

  override fun provideItems(context: ModCompletionItemProvider.CompletionContext, sink: ModCompletionResult) {
    val position = context.position
    val parent = position.parent
    val afterNew = JavaClassNameCompletionContributor.AFTER_NEW.accepts(position)
    val referable = HashSet<String>()

    val reference = when {
      parent is GrCodeReferenceElement -> parent
      parent is GrReferenceExpression -> null
      GrMainCompletionProvider.couldContainReference(position) -> codeReferenceAt(position)
      else -> null
    }
    reference?.processVariants(context.matcher()) { element, importedName, _ ->
      if (element is PsiClass) {
        element.qualifiedName?.let { referable.add(it) }
        classItems(element, importedName, afterNew).forEach(sink)
      }
      else {
        val name = element.name ?: return@processVariants
        val presentation = ModCompletionItemPresentation(MarkupText.plainText(name))
          .withMainIcon { element.getIcon(Iconable.ICON_FLAG_VISIBILITY) }
        sink.accept(CommonCompletionItem(name).withObject(element).withPresentation(presentation))
      }
    }

    if (!GrMainCompletionProvider.isClassNamePossible(position) || context.matcher().prefix.isEmpty()) return
    if (parent is GrReferenceExpression) {
      codeReferenceAt(position).processVariants(context.matcher()) { element, _, _ ->
        if (element is PsiClass) element.qualifiedName?.let { referable.add(it) }
      }
    }
    // the camel hump matcher also accepts a name with the prefix in a middle hump, which is much more names to look through
    val matcher = BetterPrefixMatcher.AutoRestarting(context.matcher())
    AllClassesGetter.processJavaClasses(context, matcher, context.invocationCount <= 1) { psiClass ->
      if (psiClass.qualifiedName !in referable) {
        classItems(psiClass, null, afterNew).forEach(sink)
      }
    }
  }

  /** A reference to a class at [position], to find the classes a name at [position] can refer to. */
  private fun codeReferenceAt(position: PsiElement): GrCodeReferenceElement =
    GroovyPsiElementFactory.getInstance(position.project).createCodeReference("Foo", position)

  /**
   * The item of [psiClass] and, after `new`, the items of its static inner classes, named with the outer class (`Outer.Inner`),
   * as [JavaClassNameCompletionContributor.createClassLookupItems] gives them to the classic completion.
   */
  private fun classItems(psiClass: PsiClass, importedName: String?, afterNew: Boolean): List<GroovyClassCompletionItem> {
    val name = importedName ?: psiClass.name ?: return emptyList()
    val items = mutableListOf(GroovyClassCompletionItem(psiClass, importedName))
    if (afterNew) {
      for (inner in psiClass.innerClasses) {
        if (!inner.hasModifierProperty(PsiModifier.STATIC)) continue
        for (item in classItems(inner, null, true)) {
          items.add(GroovyClassCompletionItem(item.contextObject(), name + "." + item.mainLookupString()))
        }
      }
    }
    return items
  }
}
