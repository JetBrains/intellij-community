// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.debugger.core

import com.intellij.debugger.engine.evaluation.CodeFragmentKind
import com.intellij.debugger.engine.evaluation.DebuggerEvaluationExpressionConverter
import com.intellij.debugger.engine.evaluation.TextWithImports
import com.intellij.debugger.engine.evaluation.TextWithImportsImpl
import com.intellij.debugger.ui.impl.watch.DebuggerTreeNodeExpression
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.CommonClassNames
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiArrayAccessExpression
import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiCodeFragment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiParenthesizedExpression
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiTypeCastExpression
import com.intellij.psi.PsiTypeElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiUtil
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCodeFragment
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtExpression

/**
 * Creates a Kotlin [TextWithImports] from a Java [PsiElement] produced by the debugger tree evaluation chain,
 * replacing Java type casts like `((Type)expr).field` with Kotlin casts (e.g., `(expr as Type).field` for Kotlin).
 * It also replaces the Java collection calls of the Collection and Map renderers that Kotlin cannot evaluate.
 */
internal class KotlinEvaluationExpressionConverter : DebuggerEvaluationExpressionConverter {
    override fun convert(psiExpression: PsiElement): TextWithImports? {
        val watchRoot = psiExpression.getUserData(DebuggerTreeNodeExpression.WATCH_ROOT_KEY)?.text
        if (watchRoot == null && PsiTreeUtil.findChildrenOfAnyType(psiExpression, false, PsiReferenceExpression::class.java).any(::isWatchRoot)) {
            return null
        }
        val text = convertToKotlin(psiExpression, watchRoot)
        val imports = psiExpression.getUserData(DebuggerTreeNodeExpression.ADDITIONAL_IMPORTS_KEY)?.let {
            StringUtil.join(it, ",")
        } ?: ""
        return TextWithImportsImpl(CodeFragmentKind.EXPRESSION, text, imports, KotlinFileType.INSTANCE)
    }

    /**
     * Names the value of a watch that is one expression: `(<expression>)`, so that its children read `(<expression>).field`.
     * A block with statements, a declaration or an assignment has no value to name.
     * A nullable value gets no name: `(a?.b).field` does not compile when the engine adds no runtime cast.
     */
    override fun watchRootText(fragment: PsiCodeFragment): String? {
        val expression = when (val content = (fragment as? KtCodeFragment)?.getContentElement()) {
            is KtBlockExpression -> content.statements.singleOrNull()
            is KtExpression -> content
            else -> null
        } ?: return null
        if (expression is KtDeclaration) return null
        if (expression is KtBinaryExpression && expression.operationToken in KtTokens.ALL_ASSIGNMENTS) return null
        val isNullable = analyze(expression) { expression.expressionType?.isMarkedNullable } ?: return null
        return if (isNullable) null else "(${expression.text})"
    }

    private fun isWatchRoot(element: PsiReferenceExpression): Boolean =
        element.qualifierExpression == null && element.referenceName == DebuggerTreeNodeExpression.WATCH_ROOT_NAME

    private fun convertToKotlin(element: PsiElement, watchRoot: String?): String = when (element) {
        is PsiTypeCastExpression -> {
            val castType = element.castType ?: return element.text
            val operand = element.operand ?: return element.text
            "${convertToKotlin(operand, watchRoot)} as ${renderCastType(castType)}"
        }

        is PsiParenthesizedExpression -> {
            val inner = element.expression ?: return "()"
            val castOperand = (inner as? PsiTypeCastExpression)?.operand
            if (castOperand != null && isMapEntryElement(castOperand)) {
                // No need to cast a map entry
                return convertToKotlin(castOperand, watchRoot)
            }
            "(${convertToKotlin(inner, watchRoot)})"
        }

        is PsiArrayAccessExpression -> convertCollectionElement(element, watchRoot) ?: convertChildren(element, watchRoot)
        is PsiMethodCallExpression -> convertMapEntryProperty(element, watchRoot) ?: convertChildren(element, watchRoot)
        is PsiReferenceExpression -> {
            if (watchRoot != null && isWatchRoot(element)) return watchRoot
            // A plugin may rename the field (atomicfu: `_state` to `_state$volatile`); prefill the source name.
            val name = element.referenceName
            val displayName = name?.let { KotlinMangledMemberContributor.getDisplayName(it) }
            val qualifier = element.qualifierExpression
            if (displayName != null && qualifier != null) {
                "${convertToKotlin(qualifier, watchRoot)}.$displayName"
            } else {
                convertChildren(element, watchRoot)
            }
        }

        else -> convertChildren(element, watchRoot)
    }

    private fun convertChildren(element: PsiElement, watchRoot: String?): String {
        val children = element.children
        if (children.isEmpty()) {
            return element.text
        }
        return children.joinToString("") { convertToKotlin(it, watchRoot) }
    }

    /**
     * From the Java side, we get `collection.toArray()[i]` and similar calls.
     * This function converts them to the respective idiomatic Kotlin alternatives, using `elementAt(i)`.
     */
    private fun convertCollectionElement(access: PsiArrayAccessExpression, watchRoot: String?): String? {
        val collection = toArrayCollection(access) ?: return null
        val index = access.indexExpression ?: return null
        val entrySetMap = entrySetMap(collection)
        val kotlinCollection = if (entrySetMap != null) {
            "${convertToKotlin(entrySetMap, watchRoot)}.entries"
        } else {
            convertToKotlin(collection, watchRoot)
        }
        return "$kotlinCollection.elementAt(${convertToKotlin(index, watchRoot)})"
    }

    /**
     * Given the getter/setter usage in [call] of a Map entry, returns an expression using the Kotlin properties instead.
     * Also converts runtime casts to the class of entries to the Kotlin type `Map.Entry<*, *>`.
     */
    private fun convertMapEntryProperty(call: PsiMethodCallExpression, watchRoot: String?): String? {
        val getterName = call.methodExpression.referenceName ?: return null
        val propertyName = when (getterName) {
            "getKey" -> "key"
            "getValue" -> "value"
            else -> return null
        }
        val entry = call.methodExpression.qualifierExpression ?: return null
        if (!call.isCallWithoutArguments(getterName, CommonClassNames.JAVA_UTIL_MAP_ENTRY)) return null
        val entryCast = PsiUtil.skipParenthesizedExprDown(entry) as? PsiTypeCastExpression
        val castOperand = entryCast?.operand
        val castClass = entryCast?.castType?.let(::resolveCastClass)
        // We need to change the cast to use the Kotlin Map.Entry class.
        // Internal Map entry classes might be inaccessible.
        if (castOperand != null && !isMapEntryElement(castOperand) && castClass.isMapEntryInheritor()) {
            return "(${convertToKotlin(castOperand, watchRoot)} as Map.Entry<*, *>).$propertyName"
        }
        return "${convertToKotlin(entry, watchRoot)}.$propertyName"
    }

    /**
     * Returns if [this] corresponds to a subtype of a Map entry.
     */
    private fun PsiClass?.isMapEntryInheritor(): Boolean =
        InheritanceUtil.isInheritor(this, CommonClassNames.JAVA_UTIL_MAP_ENTRY)

    /**
     * Checks if the [expression] matches `map.entrySet().toArray()[i]`.
     */
    private fun isMapEntryElement(expression: PsiExpression): Boolean =
        entrySetMap(toArrayCollection(expression)) != null

    /**
     * Returns `collection` for `collection.toArray()[i]`.
     */
    private fun toArrayCollection(expression: PsiExpression): PsiExpression? {
        val access = PsiUtil.skipParenthesizedExprDown(expression) as? PsiArrayAccessExpression ?: return null
        val toArray = access.arrayExpression as? PsiMethodCallExpression ?: return null
        if (!toArray.isCallWithoutArguments("toArray", CommonClassNames.JAVA_UTIL_COLLECTION)) return null
        return toArray.methodExpression.qualifierExpression
    }

    /**
     * Returns `map` for `map.entrySet()`.
     */
    private fun entrySetMap(expression: PsiExpression?): PsiExpression? {
        val entrySet = expression as? PsiMethodCallExpression ?: return null
        if (!entrySet.isCallWithoutArguments("entrySet", CommonClassNames.JAVA_UTIL_MAP)) return null
        return entrySet.methodExpression.qualifierExpression
    }

    /**
     * Checks that the call is called [name], has no arguments, and resolves to a member of [ownerClassName] or a subclass.
     * If the call is unresolved we also return true because the Java PSI does not resolve Kotlin variables.
     */
    private fun PsiMethodCallExpression.isCallWithoutArguments(name: String, ownerClassName: String): Boolean {
        if (methodExpression.referenceName != name || !argumentList.isEmpty) return false
        val method = resolveMethod() ?: return true
        return InheritanceUtil.isInheritor(method.containingClass, ownerClassName)
    }

    /**
     * Java runtime-type casts are raw: generic arguments are dropped. A raw Kotlin cast such as `x as Box`
     * does not compile for a generic class, so re-add star projections, e.g. `x as Box<*>` or
     * `x as Map<*, *>` (IDEA-335226).
     * An inner class also needs the star projections of its generic outer class, e.g. `x as java.util.LinkedHashMap<*, *>.LinkedKeySet`.
     * That outer class gets its qualified name, because a short name such as `LinkedHashMap` can resolve to a Kotlin type alias.
     *
     * We only need the arity, straight from the resolved Java [PsiClassType]. No Analysis API here: its
     * `defaultTypeWithStarProjections` wants a `KaClassifierSymbol` and an `analyze {}` session. Overkill for
     * appending `*`s in a PSI to text step.
     */
    private fun renderCastType(castType: PsiTypeElement): String {
        val type = castType.type
        if (type is PsiArrayType) return renderArrayType(type, castType) ?: "Array<*>"
        val text = castType.text
        if ('<' in text) return text
        val psiClass = resolveCastClass(castType) ?: return text

        // The imports name the Java class, so a collection interface such as `java.util.Map` gets its qualified Kotlin name.
        val kotlinName = JavaToKotlinClassMap.mutabilityMappings
            .find { it.javaClass.asSingleFqName().asString() == psiClass.qualifiedName }
            ?.kotlinReadOnly?.asSingleFqName()
        if (kotlinName != null) return kotlinName.asString() + starProjections(psiClass)

        return renderClass(psiClass, text) ?: text
    }

    /**
     * Renders a Java array type as Kotlin: `int[]` as `IntArray`, `Integer[]` as `Array<kotlin.Int>`, `Foo[]` as `Array<a.Foo>`,
     * `int[][]` as `Array<IntArray>`.
     * The element class gets its qualified name: the imports of a runtime cast name the array type, not its element class.
     * A Java class with a Kotlin builtin counterpart gets the builtin, for example `kotlin.collections.List<*>` for `java.util.List`.
     */
    private fun renderArrayType(type: PsiArrayType, context: PsiTypeElement): String? =
        when (val component = type.componentType) {
            is PsiPrimitiveType -> component.name.replaceFirstChar { it.uppercaseChar() } + "Array"
            is PsiArrayType -> renderArrayType(component, context)?.let { "Array<$it>" }
            is PsiClassType -> {
                val psiClass = component.resolve() ?: findImportedClass(component.className, context) ?: return null
                val element = renderKotlinBuiltinClass(psiClass) ?: psiClass.qualifiedName?.let { renderClass(psiClass, it) }
                element?.let { "Array<$it>" }
            }
            else -> null
        }

    private fun renderKotlinBuiltinClass(psiClass: PsiClass): String? {
        val classId = psiClass.qualifiedName?.let { JavaToKotlinClassMap.mapJavaToKotlin(FqName(it)) } ?: return null
        return classId.asSingleFqName().asString() + starProjections(psiClass)
    }

    /** Adds the star projections of the generic [psiClass] (or of its generic outer classes) to its name [text]. */
    private fun renderClass(psiClass: PsiClass, text: String): String? {
        // The class first, then each outer class of an inner class.
        val classes = generateSequence(psiClass) { if (PsiUtil.isInnerClass(it)) it.containingClass else null }.toList()
        return when (val outermostGeneric = classes.indexOfLast { it.typeParameters.isNotEmpty() }) {
            -1 -> text
            0 -> text + starProjections(psiClass)
            else -> classes.take(outermostGeneric + 1).asReversed().mapIndexed { i, segmentClass ->
                val name = if (i == 0) segmentClass.qualifiedName else segmentClass.name
                (name ?: return null) + starProjections(segmentClass)
            }.joinToString(".")
        }
    }

    private fun starProjections(psiClass: PsiClass): String {
        val arity = psiClass.typeParameters.size
        return if (arity == 0) "" else List(arity) { "*" }.joinToString(separator = ", ", prefix = "<", postfix = ">")
    }

    private fun resolveCastClass(castType: PsiTypeElement): PsiClass? =
        (castType.type as? PsiClassType)?.resolve() ?: findImportedClass(castType.text, castType)

    /**
     * Finds the class [text] of a cast type that does not resolve in the Java PSI.
     * The platform writes a runtime cast type by its short name.
     * It adds the qualified name to [DebuggerTreeNodeExpression.ADDITIONAL_IMPORTS_KEY]; that of an array type ends with `[]`.
     */
    private fun findImportedClass(text: String, castType: PsiTypeElement): PsiClass? {
        val root = PsiTreeUtil.getTopmostParentOfType(castType, PsiExpression::class.java) ?: return null
        val imports = root.getUserData(DebuggerTreeNodeExpression.ADDITIONAL_IMPORTS_KEY) ?: return null
        val qualifiedName = imports.map { it.substringBefore('[') }.firstOrNull { it == text || it.endsWith(".$text") } ?: return null
        val project = castType.project
        return JavaPsiFacade.getInstance(project).findClass(qualifiedName, GlobalSearchScope.allScope(project))
    }
}
