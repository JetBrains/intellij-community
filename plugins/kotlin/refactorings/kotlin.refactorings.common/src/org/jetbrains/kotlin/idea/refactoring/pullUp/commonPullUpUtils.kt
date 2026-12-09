// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.pullUp

import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNameHelper
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.base.KaConstantValue
import org.jetbrains.kotlin.analysis.api.evaluation.evaluate
import org.jetbrains.kotlin.asJava.getAccessorLightMethods
import org.jetbrains.kotlin.asJava.namedUnwrappedElement
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.base.psi.addAnnotation
import org.jetbrains.kotlin.idea.base.psi.addMemberDeclarationAfter
import org.jetbrains.kotlin.idea.base.psi.addMemberDeclarationBefore
import org.jetbrains.kotlin.idea.base.psi.addModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.getOrCreatePrimaryConstructor
import org.jetbrains.kotlin.idea.base.psi.insertParameterBefore
import org.jetbrains.kotlin.idea.base.psi.removeModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.replaced
import org.jetbrains.kotlin.idea.refactoring.isAbstract
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.memberInfo.findSuperTypeEntry
import org.jetbrains.kotlin.idea.refactoring.memberInfo.lightElementForMemberInfo
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory

@ApiStatus.Internal
fun KtProperty.mustBeAbstractInInterface(): Boolean =
    hasInitializer() || hasDelegate() || (!hasInitializer() && !hasDelegate() && accessors.isEmpty())

@ApiStatus.Internal
fun KtNamedDeclaration.isAbstractInInterface(originalClass: KtClassOrObject): Boolean =
    originalClass is KtClass && originalClass.isInterface() && isAbstract()

/**
 * @param javaLiteralInitializerText the initializer of the property as a Java literal, see [findJavaLiteralInitializerText]; null if there
 * is none. The dialog takes it from [KotlinMemberInfo.Declaration.javaLiteralInitializerText], so the check needs no analysis.
 * @param hasJavaGetter whether the property has a getter light method; null reads the light class. The dialog takes it from
 * [KotlinMemberInfo.Declaration.hasJavaGetter], so the check builds no light class on the EDT.
 */
@ApiStatus.Internal
fun KtNamedDeclaration.canMoveMemberToJavaClass(
    targetClass: PsiClass,
    javaLiteralInitializerText: String?,
    hasJavaGetter: Boolean? = null,
): Boolean {
    return when (this) {
        is KtProperty, is KtParameter -> {
            if (targetClass.isInterface) return false
            // A Java field needs a Java name: `val char = 'c'` cannot become a field.
            if (!PsiNameHelper.getInstance(project).isIdentifier(name)) return false
            if (hasModifier(KtTokens.OPEN_KEYWORD) || hasModifier(KtTokens.ABSTRACT_KEYWORD)) return false
            if (this is KtProperty && (accessors.isNotEmpty() || delegateExpression != null)) return false
            // A constructor property becomes a `final` field that a parameter of the target constructor sets. For example,
            // `class B(val n: Int) : A()` and the Java `class A {}` give `A(int n) { this.n = n; }` and `class B(n: Int) : A(n)`.
            // With `A() {}` and `A(int a) {}`, only the constructor that `B` calls gets the parameter, and `new A(1)` would leave `n` unset.
            if (this is KtParameter && targetClass.constructors.size > 1) return false
            if (!(hasJavaGetter ?: (getAccessorLightMethods().getter != null)) && !isPrivateProperty()) return false
            // A Java field gets a value only from a constant. A `val` with no value would be a `final` field that nothing sets.
            if (this is KtProperty) {
                if (hasInitializer() && javaLiteralInitializerText == null) return false
                if (!hasInitializer() && !isVar) return false
            }
            true
        }
        is KtNamedFunction -> valueParameters.all { it.defaultValue == null }
        else -> false
    }
}

/**
 * @return the value of the initializer of this property as a Java literal, if the initializer is a compile time constant; null for
 * everything else. The value is written, not the text: `0x10` gives `16`, `'c'` gives `'c'`, `"a\tb"` gives `"a\tb"`.
 *
 * For example, `val x = 1` gives `1`, `val l: Long? = 1` gives `1L`, `val s = "a${1 + 1}b"` gives `"a2b"`, and `val u = 1u`,
 * `val d = Double.NaN` and `val x = compute()` give null.
 */
context(_: KaSession)
@ApiStatus.Internal
fun KtProperty.findJavaLiteralInitializerText(): String? {
    val value = initializer?.evaluate() ?: return null
    return when (value) {
        is KaConstantValue.NullValue -> "null"
        is KaConstantValue.BooleanValue -> value.value.toString()
        is KaConstantValue.ByteValue -> value.value.toString()
        is KaConstantValue.ShortValue -> value.value.toString()
        is KaConstantValue.IntValue -> value.value.toString()
        is KaConstantValue.LongValue -> "${value.value}L"
        is KaConstantValue.FloatValue -> value.value.takeIf { it.isFinite() }?.let { "${it}f" }
        is KaConstantValue.DoubleValue -> value.value.takeIf { it.isFinite() }?.toString()
        is KaConstantValue.CharValue -> "'${StringUtil.escapeCharCharacters(value.value.toString())}'"
        is KaConstantValue.StringValue -> "\"${StringUtil.escapeStringCharacters(value.value)}\""
        else -> null
    }
}

/**
 * A private property has no getter light method. The dialog enables it, and the move decides later if the source class uses it: an
 * unused private property stays, and a used one moves lifted to `protected`. The check has no search, because the dialog calls it on the
 * EDT.
 */
private fun KtNamedDeclaration.isPrivateProperty(): Boolean =
    hasModifier(KtTokens.PRIVATE_KEYWORD) && !hasModifier(KtTokens.CONST_KEYWORD)

@ApiStatus.Internal
fun PsiMember.toKtDeclarationWrapperAware(sourceClass: KtClassOrObject): KtElement? {
    if (this is PsiClass) {
        // `unwrapped` turns a KtLightClass back into its KtClassOrObject and leaves a Java PsiClass as is, so the
        // super type entries can be matched against source PSI without building a light class for each of them.
        findSuperTypeEntry(sourceClass, unwrapped)?.let { return it }
    }
    return namedUnwrappedElement as? KtNamedDeclaration
}

@OptIn(ExperimentalStdlibApi::class)
@ApiStatus.Internal
fun getInterfaceContainmentVerifier(getMemberInfos: () -> List<KotlinMemberInfo>): (KtElement) -> Boolean {
    // The verifier is invoked once per member, so resolving the super interfaces is memoized across calls instead of
    // being repeated for every member. The dialogs this backs do not modify PSI while it is in use.
    val superInterfaces = HashMap<KotlinMemberInfo, PsiClass?>()
    return result@{ member ->
        val psiMethodToCheck = lightElementForMemberInfo(member) as? PsiMethod ?: return@result false
        getMemberInfos().any { info ->
            if (!info.isSuperClass || info.overrides != false) return@any false

            val psiSuperInterface = superInterfaces.getOrPutIfMissing(info) { lightElementForMemberInfo(info.member) as? PsiClass }
            psiSuperInterface?.findMethodBySignature(psiMethodToCheck, true) != null
        }
    }
}

fun addMemberToTarget(targetMember: KtNamedDeclaration, targetClass: KtClassOrObject): KtNamedDeclaration {
    if (targetClass is KtClass && targetClass.isInterface()) {
        targetMember.removeModifierKeyword(KtTokens.FINAL_KEYWORD)
    }

    if (targetMember is KtParameter) {
        val parameterList = (targetClass as KtClass).getOrCreatePrimaryConstructor().valueParameterList!!
        val anchor = parameterList.parameters.firstOrNull { it.isVarArg || it.hasDefaultValue() }
        return parameterList.insertParameterBefore(targetMember, anchor)
    }

    val anchor = targetClass.declarations.asSequence().filterIsInstance(targetMember::class.java).lastOrNull()
    return when {
        anchor == null && targetMember is KtProperty -> targetClass.addMemberDeclarationBefore(targetMember, null)
        else -> targetClass.addMemberDeclarationAfter(targetMember, anchor)
    }
}

fun doAddCallableMember(
    memberCopy: KtCallableDeclaration,
    clashingSuper: KtCallableDeclaration?,
    targetClass: KtClassOrObject
): KtCallableDeclaration {
    val memberToAdd = if (memberCopy is KtParameter && memberCopy.needToBeAbstract(targetClass)) memberCopy.toProperty() else memberCopy

    if (clashingSuper != null && clashingSuper.isAbstract()) {
        return clashingSuper.replaced(if (memberToAdd is KtParameter && clashingSuper is KtProperty) memberToAdd.toProperty() else memberToAdd)
    }

    return addMemberToTarget(memberToAdd, targetClass) as KtCallableDeclaration
}

// TODO: Formatting rules don't apply here for some reason
fun KtNamedDeclaration.addAnnotationWithSpace(annotationEntry: KtAnnotationEntry): KtAnnotationEntry {
    val result = addAnnotation(annotationEntry)
    addAfter(KtPsiFactory(project).createWhiteSpace(), modifierList)
    return result
}

fun KtClass.makeAbstract() {
    if (!isInterface()) {
        addModifierKeyword(KtTokens.ABSTRACT_KEYWORD)
    }
}

private fun KtParameter.needToBeAbstract(targetClass: KtClassOrObject): Boolean {
    return hasModifier(KtTokens.ABSTRACT_KEYWORD) || targetClass is KtClass && targetClass.isInterface()
}

private fun KtParameter.toProperty(): KtProperty =
    KtPsiFactory(project)
        .createProperty(text)
        .also {
            val originalTypeRef = typeReference
            val generatedTypeRef = it.typeReference
            if (originalTypeRef != null && generatedTypeRef != null) {
                // Preserve copyable user data of original type reference
                generatedTypeRef.replace(originalTypeRef)
            }
        }
