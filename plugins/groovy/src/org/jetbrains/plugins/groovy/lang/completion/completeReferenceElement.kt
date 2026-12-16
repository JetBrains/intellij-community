// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("CompleteCodeReferenceElement")

package org.jetbrains.plugins.groovy.lang.completion

import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.JavaClassNameCompletionContributor
import com.intellij.codeInsight.completion.JavaClassNameCompletionContributor.createClassLookupItems
import com.intellij.codeInsight.completion.JavaCompletionUtil
import com.intellij.codeInsight.completion.PrefixMatcher
import com.intellij.codeInsight.daemon.impl.analysis.JavaModuleGraphUtil
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.util.Conditions
import com.intellij.openapi.util.Key
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiJavaModule
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.ResolveState
import com.intellij.psi.impl.java.stubs.index.JavaModuleNameIndex
import com.intellij.psi.scope.ElementClassHint.DeclarationKind.CLASS
import com.intellij.psi.scope.ElementClassHint.DeclarationKind.PACKAGE
import com.intellij.psi.scope.PsiScopeProcessor
import com.intellij.psi.search.ProjectScope
import com.intellij.util.Consumer
import org.jetbrains.plugins.groovy.lang.completion.GroovyCompletionUtil.markAsInaccessible
import org.jetbrains.plugins.groovy.lang.completion.GroovyCompletionUtil.setupLookupBuilder
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrVariableDeclaration
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrTypeDefinitionBody
import org.jetbrains.plugins.groovy.lang.psi.api.toplevel.imports.GrImportStatement
import org.jetbrains.plugins.groovy.lang.psi.api.toplevel.packaging.GrPackageDefinition
import org.jetbrains.plugins.groovy.lang.psi.api.types.GrCodeReferenceElement
import org.jetbrains.plugins.groovy.lang.psi.api.types.GrTypeArgumentList
import org.jetbrains.plugins.groovy.lang.psi.api.types.GrTypeElement
import org.jetbrains.plugins.groovy.lang.psi.api.types.GrTypeParameterList
import org.jetbrains.plugins.groovy.lang.psi.util.PsiUtil.skipWhitespacesAndComments
import org.jetbrains.plugins.groovy.lang.psi.util.treeWalkUp
import org.jetbrains.plugins.groovy.lang.resolve.imports.importedNameKey
import org.jetbrains.plugins.groovy.lang.resolve.processClasses
import org.jetbrains.plugins.groovy.lang.resolve.processors.GrDelegatingScopeProcessorWithHints
import org.jetbrains.plugins.groovy.lang.resolve.processors.GroovyResolveKind
import org.jetbrains.plugins.groovy.lang.resolve.processors.StaticMembersFilteringProcessor
import org.jetbrains.plugins.groovy.lang.resolve.resolveClassFqn
import org.jetbrains.plugins.groovy.util.consumeAll

private typealias LookupConsumer = Consumer<LookupElement>

/** Gets an element a code reference can refer to, the name it is imported under if it is another one, and the substitutor, see [processVariants]. */
internal typealias CodeReferenceVariantConsumer = (element: PsiNamedElement, importedName: String?, substitutor: PsiSubstitutor) -> Unit

fun GrCodeReferenceElement.complete(matcher: PrefixMatcher, consumer: LookupConsumer) {
  val parent = parent
  if (parent is GrImportStatement && parent.isModule) {
    val index = JavaModuleNameIndex.getInstance()
    val scope = ProjectScope.getAllScope(project)
    for (name in index.getAllKeys(project)) {
      val modules = index.getModules(name, project, scope)
      if (!modules.isEmpty()) {
        var item: LookupElement = LookupElementBuilder.create(name).withIcon(AllIcons.Nodes.JavaModule)
          .withInsertHandler(InsertHandler { context, item ->
            val start = JavaCompletionUtil.findQualifiedNameStart(context.tailOffset, context.document)
            context.document.replaceString(start, context.tailOffset, item.`object`.toString())
          })
        if (!modules.all { module: PsiJavaModule -> JavaModuleGraphUtil.isModuleReadable(parent, module) }) {
          item = markAsInaccessible(item)
        }
        consumer.consume(item)
      }
    }
    return
  }

  val afterNew = JavaClassNameCompletionContributor.AFTER_NEW.accepts(this)
  processVariants(matcher) { element, importedName, substitutor ->
    if (element is PsiClass && importedName != null) {
      val builder = LookupElementBuilder.create(element, importedName).withPresentableText(importedName)
      consumer.consume(setupLookupBuilder(element, substitutor, builder, null))
    }
    else if (element is PsiClass) {
      consumer.consumeAll(createClassLookupItems(element, afterNew, GroovyClassNameInsertHandler(), Conditions.alwaysTrue()))
    }
    else {
      val builder = LookupElementBuilder.create(element, element.name ?: return@processVariants)
      consumer.consume(setupLookupBuilder(element, PsiSubstitutor.EMPTY, builder, null))
    }
  }
}

/**
 * The classes, packages and type parameters this reference can refer to, for completion.
 * A class imported under another name (`import a.B as C`) comes with that name as `importedName` and the substitutor of the import
 * whatever the prefix is; any other element comes only when its name matches the [matcher], with `null` and an empty substitutor.
 * A module name of `import module` is no element and does not come here, see [complete].
 */
internal fun GrCodeReferenceElement.processVariants(matcher: PrefixMatcher, consumer: CodeReferenceVariantConsumer) {
  val parent = parent
  val processor = CompleteReferenceProcessor(matcher, consumer)

  if (parent is GrImportStatement) {
    if (parent.isModule) return
    if (parent.isStatic) processClassDeclarations(processor)
    processPackageDeclarations(GrDelegatingScopeProcessorWithHints(processor, CLASS, PACKAGE))
    return
  }

  val packageProcessor = GrDelegatingScopeProcessorWithHints(processor, PACKAGE)
  if (parent is GrPackageDefinition) {
    processPackageDeclarations(packageProcessor)
    return
  }

  processTypeParameters(processor)

  val classProcessor = GrDelegatingScopeProcessorWithHints(processor, CLASS)
  processClasses(classProcessor, ResolveState.initial())
  if (qualifier != null) {
    processPackageDeclarations(classProcessor)
  }
  processPackageDeclarations(packageProcessor)
}

private fun GrCodeReferenceElement.processPackageDeclarations(processor: PsiScopeProcessor) {
  val qualifier = qualifier
  val qualifierFqn = if (qualifier == null) "" else qualifier.qualifiedReferenceName ?: return
  val parentPackage = JavaPsiFacade.getInstance(project).findPackage(qualifierFqn) ?: return
  parentPackage.processDeclarations(processor, ResolveState.initial(), null, this)
}

private fun GrCodeReferenceElement.processClassDeclarations(processor: PsiScopeProcessor) {
  val qualifier = qualifier ?: return
  val clazz = qualifier.resolveClassFqn() ?: return
  clazz.processDeclarations(StaticMembersFilteringProcessor(processor, null), ResolveState.initial(), null, this)
}

private fun GrCodeReferenceElement.processTypeParameters(processor: PsiScopeProcessor) {
  val typeParameterProcessor = object : GrDelegatingScopeProcessorWithHints(processor, emptySet()), GroovyResolveKind.Hint {
    @Suppress("UNCHECKED_CAST")
    override fun <T> getHint(hintKey: Key<T>): T? = if (hintKey === GroovyResolveKind.HINT_KEY) this as T else super.getHint(hintKey)

    override fun shouldProcess(kind: GroovyResolveKind): Boolean = kind === GroovyResolveKind.TYPE_PARAMETER
  }
  findTypeParameterListCandidate()?.processDeclarations(typeParameterProcessor, ResolveState.initial(), null, this)
  treeWalkUp(typeParameterProcessor, ResolveState.initial())
}

private class CompleteReferenceProcessor(
  private val matcher: PrefixMatcher,
  private val consumer: CodeReferenceVariantConsumer,
) : PsiScopeProcessor {

  override fun execute(element: PsiElement, state: ResolveState): Boolean {
    if (element !is PsiNamedElement) return true

    val name = element.name ?: return true
    val importedName = state.get(importedNameKey)

    if (element is PsiClass && importedName != null && importedName != name) {
      consumer(element, importedName, state.get(PsiSubstitutor.KEY) ?: PsiSubstitutor.EMPTY)
    }
    else if (matcher.prefixMatches(name)) {
      consumer(element, null, PsiSubstitutor.EMPTY)
    }

    return true
  }
}

private fun GrCodeReferenceElement.findTypeParameterListCandidate(): GrTypeParameterList? {
  val typeElement = getRootTypeElement() ?: return null
  return when (typeElement.parent) {
    is GrTypeDefinitionBody -> skipWhitespacesAndComments(typeElement.prevSibling, false) as? GrTypeParameterList
    is GrVariableDeclaration -> {
      val errorElement = skipWhitespacesAndComments(typeElement.prevSibling, false) as? PsiErrorElement
      errorElement?.firstChild as? GrTypeParameterList
    }
    else -> null
  }
}

private fun GrCodeReferenceElement.getRootTypeElement(): GrTypeElement? {
  var current: PsiElement? = parent
  while (current.isTypeElementChild()) {
    val parent = current?.parent
    if (current is GrTypeElement) {
      if (!parent.isTypeElementChild()) return current
    }
    current = parent
  }
  return null
}

private fun PsiElement?.isTypeElementChild(): Boolean {
  return this is GrCodeReferenceElement || this is GrTypeArgumentList || this is GrTypeElement
}
