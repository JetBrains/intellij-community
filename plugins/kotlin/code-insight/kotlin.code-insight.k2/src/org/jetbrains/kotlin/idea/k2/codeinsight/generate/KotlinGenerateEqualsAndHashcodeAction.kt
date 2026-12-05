// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.generate

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import com.intellij.util.containers.addIfNotNull
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.idea.actions.generate.createMemberInfo
import org.jetbrains.kotlin.idea.base.analysis.api.utils.analyzeInModalWindow
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.extensions.DefaultMemberFilters
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.extensions.KotlinEqualsHashCodeGeneratorExtension
import org.jetbrains.kotlin.idea.codeinsight.utils.KotlinEqualsHashCodeToStringSymbolUtils.findEqualsMethodForClass
import org.jetbrains.kotlin.idea.codeinsight.utils.KotlinEqualsHashCodeToStringSymbolUtils.findHashCodeMethodForClass
import org.jetbrains.kotlin.idea.codeinsight.utils.KotlinEqualsHashCodeToStringSymbolUtils.getPropertiesToUseInGeneratedMember
import org.jetbrains.kotlin.idea.codeinsight.utils.ValueClassMemberGenerationUtils.isFullValueClass
import org.jetbrains.kotlin.idea.codeinsight.utils.ValueClassMemberGenerationUtils.isInlineValueClassWithCustomEquals
import org.jetbrains.kotlin.idea.core.insertMembersAfterAndReformat
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.GenerateEqualsAndHashCodeUtils.confirmMemberRewrite
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.GenerateEqualsAndHashCodeUtils.generateEquals
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.GenerateEqualsAndHashCodeUtils.generateHashCode
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.hasExpectModifier
import org.jetbrains.kotlin.util.OperatorNameConventions
import org.jetbrains.kotlin.utils.addToStdlib.lastIsInstanceOrNull
import org.jetbrains.kotlin.utils.keysToMap

class Info(
    val klass: KtClass,
    val variablesForEquals: List<KtNamedDeclaration>,
    val variablesForHashCode: List<KtNamedDeclaration>,
    val equalsInClass: KtNamedFunction?,
    val hashCodeInClass: KtNamedFunction?
)

private data class PreparedMembers(
    val preInfo: Info,
    val typedEqualsInClass: List<KtNamedFunction>,
    val equalsMembers: List<KotlinMemberInfo.Declaration>,
    val hashMembers: LinkedHashMap<KtNamedDeclaration, KotlinMemberInfo.Declaration>,
)

/**
 * The typed `equals(other: C)` functions that [klass] declares.
 * The parameter type can have other type arguments than the class, such as `Box<*>` in `Box<T>`.
 */
context(_: KaSession)
private fun findTypedEqualsInClass(klass: KtClass, classSymbol: KaClassSymbol): List<KtNamedFunction> =
    klass.declarations.filterIsInstance<KtNamedFunction>().filter { function ->
        if (function.nameAsName != OperatorNameConventions.EQUALS || function.valueParameters.size != 1) return@filter false
        val parameterType = function.symbol.valueParameters.single().returnType
        !parameterType.isMarkedNullable && parameterType.classId == classSymbol.classId
    }

class KotlinGenerateEqualsAndHashcodeAction : KotlinGenerateMemberActionBase<Info>() {
    override fun isValidForClass(targetClass: KtClassOrObject): Boolean {
        return targetClass is KtClass
                && targetClass !is KtEnumEntry
                && !targetClass.isEnum()
                && !targetClass.isAnnotation()
                && !targetClass.isInterface()
                && (!targetClass.isInline() || targetClass.isValue())
                && (!targetClass.isValue() || targetClass.isFullValueClass() || targetClass.isInlineValueClassWithCustomEquals())
    }

    override fun invoke(project: Project, editor: Editor, file: PsiFile) {
        val targetClass = getTargetClass(editor, file) as? KtClass
            ?: return super.invoke(project, editor, file)

        KotlinEqualsHashCodeTemplatesManager.getInstance().runWithExtensionTemplatesFor(targetClass) {
            super.invoke(project, editor, file)
        }
    }

    override fun prepareMembersInfo(klass: KtClassOrObject, project: Project, editor: Editor): Info? {
        if (klass !is KtClass) return null
        val (preInfo, typedEqualsInClass, equalsMembers, hashMembers) = analyzeInModalWindow(klass, KotlinBundle.message("fix.change.signature.prepare")) {
            val classSymbol = klass.symbol as? KaClassSymbol ?: return@analyzeInModalWindow null
            val properties = getPropertiesToUseInGeneratedMember(klass, searchInSuper = true)

            val equalsMethodForClass = findEqualsMethodForClass(classSymbol)
            val hashCodeMethodForClass = findHashCodeMethodForClass(classSymbol)

            val typedEqualsInClass = if (klass.isInlineValueClassWithCustomEquals()) findTypedEqualsInClass(klass, classSymbol) else emptyList()
            val preInfo = Info(
                klass,
                properties,
                properties,
                (equalsMethodForClass?.psi as? KtNamedFunction)?.takeIf { equalsMethodForClass.containingSymbol == classSymbol }
                    ?: typedEqualsInClass.firstOrNull(),
                (hashCodeMethodForClass?.psi as? KtNamedFunction)?.takeIf { hashCodeMethodForClass.containingSymbol == classSymbol }
            )
            PreparedMembers(
                preInfo,
                typedEqualsInClass,
                properties.map { createMemberInfo(it) },
                LinkedHashMap(properties.keysToMap { createMemberInfo(it) }),
            )
        } ?: return null

        var equalsInClass = preInfo.equalsInClass
        var hashCodeInClass = preInfo.hashCodeInClass
        if (preInfo.variablesForEquals.isEmpty()) {
            return Info(klass, preInfo.variablesForEquals, preInfo.variablesForHashCode, equalsInClass, hashCodeInClass)
        }

        if (equalsInClass != null && hashCodeInClass != null) {
            if (!confirmMemberRewrite(
                    klass,
                    KotlinBundle.message("generate.equals.and.hashcode.fix.text"),
                    equalsInClass,
                    hashCodeInClass
                )
            ) return null

            runWriteAction {
                (listOf(equalsInClass) + typedEqualsInClass).distinct().forEach { it?.delete() }
                hashCodeInClass?.delete()
                equalsInClass = null
                hashCodeInClass = null

            }
        }

        if (ApplicationManager.getApplication().isUnitTestMode()) {
            val memberFilters = KotlinEqualsHashCodeGeneratorExtension.getSingleApplicableFor(klass)?.memberFilters
                ?: DefaultMemberFilters

            val variablesForEquals = preInfo.variablesForEquals.filter { memberFilters.isApplicableForEqualsInClass(it, klass) }
            val variablesForHashCode = preInfo.variablesForEquals.filter { memberFilters.isApplicableForHashCodeInClass(it, klass) }
            return Info(klass, variablesForEquals, variablesForHashCode, equalsInClass, hashCodeInClass)
        }

        return with( KotlinGenerateEqualsAndHashCodeWizard(project, klass, preInfo.variablesForEquals, equalsInClass == null, hashCodeInClass == null, equalsMembers, hashMembers)) {
            if (!klass.hasExpectModifier() && !showAndGet()) return null

            Info(
                klass,
                getPropertiesForEquals(),
                getPropertiesForHashCode(),
                equalsInClass,
                hashCodeInClass
            )
        }
    }

    override fun generateMembers(project: Project, editor: Editor, info: Info): List<KtDeclaration> {
        val targetClass = info.klass
        val prototypes = ArrayList<KtDeclaration>(2)

        analyzeInModalWindow(targetClass, KotlinBundle.message("fix.change.signature.prepare")) {
            prototypes.addAll(generateEquals(info))
            prototypes.addIfNotNull(generateHashCode(info))
        }

        val anchor = with(targetClass.declarations) { lastIsInstanceOrNull<KtNamedFunction>() ?: lastOrNull() }
        return project.executeWriteCommand(commandName, null) {
            insertMembersAfterAndReformat(editor, targetClass, prototypes, anchor)
        }
    }

}
