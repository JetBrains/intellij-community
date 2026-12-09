// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiField
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiModifierList
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.memberPullUp.PullUpProcessor
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.isSubClassOf
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.pullUp.canMoveMemberToJavaClass
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtSuperTypeEntry

/**
 * The analysis of the Kotlin pull up for a Java target class. It builds the Java text of each moved member with the functions that
 * `K2PullUpHelper` uses ([createJavaMember], [findJavaSuperTypeForTarget]), on a copy of the Java file of the target. The shortening runs
 * on that copy. The write inserts the text and the new imports into the copy of the edit.
 *
 * The light method of a Kotlin member shows the Kotlin PSI before the move, so the analysis applies the lifted visibility to the Java text.
 * The text of a static field has no `static`: the write sets it after the insert, as the legacy code does.
 *
 * For example, `val x = 1` of `class B : A()` gives the text `public final int x = 1;` and the decision to delete `x` from `B`. The
 * import list of the copy shows `import org.jetbrains.annotations.NotNull;` for a member with a `String` parameter.
 *
 * A constructor property becomes a `final` field that a parameter of the constructor of the target sets. The constructor that the `super`
 * call of the source reaches gets the parameter and the assignment, or the target gets a new constructor. The `super` call gets the
 * argument, in the way that the move to a Kotlin class does it ([moveToSuperCall]).
 *
 * For example, `class B(val n: Int) : A()` and the Java class `A` with no constructor give the field `public final int n;` and the
 * constructor `A(int n) { this.n = n; }`. The class `B` becomes `class B(n: Int) : A(n)`.
 */
internal class ModPlanKotlinPullUpJavaAnalyzer(
    private val sourceClass: KtClassOrObject,
    private val targetClass: PsiClass,
    private val infos: List<KotlinMemberInfo>,
) {
    private val data = createPullUpData(sourceClass, targetClass, infos)
    private val elementIndex = ElementIndex()

    /** The constructor of the target that constructor properties go to, as the scratch file shows it, and the super call to change. */
    private class ParameterTarget(
        val superConstructor: JavaSuperConstructor,
        var scratchConstructor: PsiMethod?,
        val superCallModel: SuperCallModel?,
    )

    /**
     * @return null if the light class of the source class is not there, or if the target class is not in a Java file: for example, a
     * Groovy class
     */
    fun createAnalysis(): KotlinPullUpAnalysis? {
        val targetFile = targetClass.containingFile as? PsiJavaFile ?: return null
        val sourceLightClass = sourceClass.findPsiClass() ?: return null
        val substitutor = PullUpProcessor.upDownSuperClassSubstitutor(sourceClass.project, sourceLightClass, targetClass)
        val originalImports = findImportTexts(targetFile)
        val scratchFile = targetFile.copy() as PsiJavaFile
        val scratchTarget = PsiTreeUtil.findSameElementInCopy(targetClass, scratchFile)
        val parameterTarget = createParameterTarget(scratchFile)

        val sourceIndex = elementIndex.add(sourceClass)
        val targetIndex = elementIndex.add(targetClass)
        val members = ArrayList<KotlinMemberWrite>()
        for (info in infos) {
            val member = info.member
            if (member is KtSuperTypeEntry && info.overrides != null) {
                createSuperTypeWrite(member, sourceLightClass, substitutor)?.let { members += it }
            } else if (member is KtNamedDeclaration) {
                createDeclarationWrite(info, member, scratchTarget, parameterTarget, substitutor)?.let { members += it }
            }
        }
        // Each new import keeps its place in the import list of the scratch file. For example, the scratch file has
        // `import org.jetbrains.annotations.NotNull;` before `import java.util.List;`, so the import gets position 0.
        val addedImports = findImportTexts(scratchFile).withIndex()
            .filter { it.value !in originalImports }
            .map { JavaImportWrite(it.index, it.value) }
        val write = KotlinPullUpWrite(sourceIndex, targetIndex, members, emptyList(), null, addedImports)
        return KotlinPullUpAnalysis(elementIndex.elements, write)
    }

    /**
     * Finds the constructor of the target in the scratch file. Call it before the first insert: the offsets move after it.
     *
     * @return null if no constructor property moves, or if the move has no constructor to change
     */
    private fun createParameterTarget(scratchFile: PsiJavaFile): ParameterTarget? {
        if (infos.none { (it.member as? KtParameter)?.canMoveMemberToJavaClass(targetClass, null) == true }) return null
        val superConstructor = findJavaSuperConstructor(data) ?: return null
        val scratchConstructor = superConstructor.constructor?.let { PsiTreeUtil.findSameElementInCopy(it, scratchFile) }
        return ParameterTarget(superConstructor, scratchConstructor, createSuperCallModel(sourceClass, data))
    }

    private fun findImportTexts(file: PsiJavaFile): List<String> = file.importList?.allImportStatements.orEmpty().map { it.text }

    /**
     * What the Java branch of `K2PullUpHelper.moveSuperInterface` decides, before it changes the source.
     *
     * For example, the pull up moves `X`, `Z` and `J` of `class B: A(), X, Y, Z, J`. The Java class
     * `A implements Z` inherits `Z` already, so the result is `class A implements Z, X, J` and `class B: A(), Y`.
     */
    private fun createSuperTypeWrite(entry: KtSuperTypeEntry, sourceLightClass: PsiClass, substitutor: PsiSubstitutor): KotlinMemberWrite? {
        val realMemberPsi = analyze(sourceClass) { entry.typeReference?.type?.expandedSymbol?.psi } ?: return null
        val isInherited = analyze(sourceClass) {
            val classSymbol = entry.typeReference?.type?.expandedSymbol ?: return@analyze null
            data.getTargetClassSymbol().isSubClassOf(classSymbol)
        } ?: return null
        val superType = findJavaSuperTypeForTarget(entry, sourceLightClass, realMemberPsi, substitutor) ?: return null
        return KotlinMemberWrite.JavaSuperType(elementIndex.add(entry), superType.canonicalText.takeUnless { isInherited })
    }

    /** What the Java branch of `K2PullUpHelper.moveToJavaClass` decides, with the Java text built on the scratch target class. */
    private fun createDeclarationWrite(
        info: KotlinMemberInfo,
        member: KtNamedDeclaration,
        scratchTarget: PsiClass,
        parameterTarget: ParameterTarget?,
        substitutor: PsiSubstitutor,
    ): KotlinMemberWrite? {
        if (member is KtParameter && parameterTarget == null) return null

        val wasTargetAbstract = scratchTarget.hasModifierProperty(PsiModifier.ABSTRACT)
        // The Java member goes into the scratch target, so its types are shortened there. Its text then gets two changes:
        // 1. A companion property gives a static field. The text has no `static`: the write sets it after the insert, as legacy does,
        //    so the field keeps the place of a field that is not static:
        //      public final int x = 1;
        //      public static final int _x = 1;
        // 2. A private property that the source uses becomes `protected`: `private val x = 1` gives `protected final int x = 1;`.
        val javaMember = createJavaMember(member, sourceClass, scratchTarget, substitutor) ?: return null
        val visibilityChanges = findVisibilityChanges(member, info.isToAbstract, sourceClass, data)
        val isStatic = javaMember.hasModifierProperty(PsiModifier.STATIC)
        if (isStatic) {
            javaMember.modifierList?.setModifierProperty(PsiModifier.STATIC, false)
        }
        if (visibilityChanges.any { it.newModifier == KtTokens.PROTECTED_KEYWORD }) {
            lowerToProtected(javaMember.modifierList)
        }
        val isField = javaMember is PsiField
        val constructorWrite = if (member is KtParameter && javaMember is PsiField) {
            createConstructorWrite(member, javaMember, scratchTarget, parameterTarget!!)
        } else {
            null
        }
        return KotlinMemberWrite.JavaDeclaration(
            memberIndex = elementIndex.add(member),
            removesPublic = data.isInterfaceTarget,
            visibilityChanges = visibilityChanges,
            javaText = javaMember.text.trim(),
            isField = isField,
            isStatic = isStatic,
            makesTargetAbstract = !wasTargetAbstract && scratchTarget.hasModifierProperty(PsiModifier.ABSTRACT),
            constructor = constructorWrite,
        )
    }

    /**
     * The parameter and the assignment of one constructor property, built on the scratch constructor. The scratch constructor of
     * [parameterTarget] keeps the parameters of the earlier properties of the run, so each one gets the next place.
     *
     * For example, `n` and `s` of `class B(val n: Int, val s: String)` go to `A(int a)`. The parameter `int n` gets place 1
     * and `@NotNull String s` gets place 2, with the statements `this.n = n;` and `this.s = s;`.
     */
    private fun createConstructorWrite(
        member: KtParameter,
        field: PsiField,
        scratchTarget: PsiClass,
        parameterTarget: ParameterTarget,
    ): JavaConstructorWrite {
        val physicalConstructor = parameterTarget.superConstructor.constructor
        val createsConstructor = physicalConstructor == null && parameterTarget.scratchConstructor == null
        val change = addParameterToJavaConstructor(field, scratchTarget, parameterTarget.scratchConstructor)
        parameterTarget.scratchConstructor = change.constructor
        return JavaConstructorWrite(
            constructorIndex = physicalConstructor?.let { elementIndex.add(it) } ?: -1,
            createsConstructor = createsConstructor,
            parameterIndex = change.parameterIndex,
            parameterText = change.parameter.text,
            statementText = change.statement.text,
            superCall = parameterTarget.superCallModel?.let { moveToSuperCall(it, member, change.parameterIndex) },
        )
    }

    /** The light method shows the visibility that the Kotlin member has before the move, so the lift is applied to the Java member. */
    private fun lowerToProtected(modifierList: PsiModifierList?) {
        modifierList?.setModifierProperty(PsiModifier.PRIVATE, false)
        modifierList?.setModifierProperty(PsiModifier.PROTECTED, true)
    }
}
