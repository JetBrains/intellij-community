// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.pullUp

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiNamedElement
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.classMembers.MemberInfoChange
import com.intellij.refactoring.classMembers.MemberInfoModel
import com.intellij.refactoring.memberPullUp.PullUpDialogBase
import com.intellij.refactoring.memberPullUp.PullUpProcessor
import com.intellij.refactoring.util.DocCommentPolicy
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.idea.base.psi.isConstructorDeclaredProperty
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.refactoring.KotlinCommonRefactoringSettings
import org.jetbrains.kotlin.idea.refactoring.isCompanionMemberOf
import org.jetbrains.kotlin.idea.refactoring.isInterfaceClass
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfoStorage
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberSelectionTable
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinOrJavaClassCellRenderer
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinUsesAndInterfacesDependencyMemberInfoModel
import org.jetbrains.kotlin.idea.refactoring.memberInfo.qualifiedClassNameForRendering
import org.jetbrains.kotlin.idea.refactoring.memberInfo.resolveSuperTypeDeclaration
import org.jetbrains.kotlin.idea.refactoring.memberInfo.toJavaMemberInfo
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import java.awt.event.ItemEvent
import javax.swing.JComboBox

@ApiStatus.Internal
open class KotlinPullUpDialog(
  project: Project,
  classOrObject: KtClassOrObject,
  superClasses: List<PsiNamedElement>,
  memberInfoStorage: KotlinMemberInfoStorage,
) : PullUpDialogBase<KotlinMemberInfoStorage, KotlinMemberInfo, KtElement, PsiNamedElement>(
    project, classOrObject, superClasses, memberInfoStorage, RefactoringBundle.message("pull.members.up.title")
) {
    init {
        init()
    }

    private inner class MemberInfoModelImpl(
      originalClass: KtClassOrObject,
      superClass: PsiNamedElement?,
      interfaceContainmentVerifier: (KtElement) -> Boolean
    ) : KotlinUsesAndInterfacesDependencyMemberInfoModel<KtElement, KotlinMemberInfo>(
        originalClass,
        superClass,
        false,
        interfaceContainmentVerifier
    ) {
        private var lastSuperClass: PsiNamedElement? = null

        // Abstract members remain abstract
        override fun isFixedAbstract(memberInfo: KotlinMemberInfo?) = true

        /*
         * Any non-abstract function can change abstractness.
         *
         * Non-abstract property with initializer or delegate is always made abstract.
         * Any other non-abstract property can change abstractness.
         *
         * Classes do not have abstractness
         */
        override fun isAbstractEnabled(memberInfo: KotlinMemberInfo): Boolean {
            val superClass = superClass ?: return false
            return runReadAction { canBeAbstractIn(memberInfo, sourceClass, superClass) }
        }

        override fun isAbstractWhenDisabled(memberInfo: KotlinMemberInfo): Boolean {
            val superClass = superClass
            val member = memberInfo.member
            if (member !is KtNamedDeclaration) return false
            if (member.isCompanionMemberOf(sourceClass)) return false
            if (member.isAbstractInInterface(sourceClass)) return true
            if (superClass != null && member.isConstructorParameterWithInterfaceTarget(superClass)) return true
            return ((member is KtProperty || member is KtParameter) && superClass !is PsiClass)
                    || (member is KtNamedFunction && superClass is PsiClass)
        }

        override fun isMemberEnabled(memberInfo: KotlinMemberInfo): Boolean {
            val superClass = superClass ?: return false
            return findPullUpRejectReason(memberInfo, sourceClass, superClass, memberInfoStorage) == null
        }

        override fun memberInfoChanged(event: MemberInfoChange<KtElement, KotlinMemberInfo>) {
            super.memberInfoChanged(event)
            val superClass = superClass ?: return
            if (superClass != lastSuperClass) {
                lastSuperClass = superClass
                val isInterface = superClass is KtClass && superClass.isInterface()
                event.changedMembers.forEach { it.isToAbstract = isInterface }
                setSuperClass(superClass)
            }
        }
    }

    private val memberInfoStorage: KotlinMemberInfoStorage get() = myMemberInfoStorage

    private val sourceClass: KtClassOrObject get() = myClass as KtClassOrObject

    override fun getDimensionServiceKey() = "#" + this::class.java.name

    override fun getSuperClass() = super.getSuperClass()

    override fun createMemberInfoModel(): MemberInfoModel<KtElement, KotlinMemberInfo> =
        MemberInfoModelImpl(sourceClass, preselection, getInterfaceContainmentVerifier { selectedMemberInfos })

  override fun initClassCombo(classCombo: JComboBox<*>) {
        @Suppress("UNCHECKED_CAST") 
        val castedClassCombo = classCombo as JComboBox<PsiNamedElement>
        
        castedClassCombo.setRenderer(KotlinOrJavaClassCellRenderer())
        castedClassCombo.addItemListener(fun(e: ItemEvent) {
            if (e.getStateChange() == ItemEvent.SELECTED) {
                if (myMemberSelectionPanel == null) return
                val table = myMemberSelectionPanel.getTable()
                if (table == null) return
                table.setMemberInfos(myMemberInfos)
                table.fireExternalDataChange()
            }
        })
    }

    override fun getPreselection() = mySuperClasses.firstOrNull { !it.isInterfaceClass() } ?: mySuperClasses.firstOrNull()

    override fun createMemberSelectionTable(infos: MutableList<KotlinMemberInfo>) =
      KotlinMemberSelectionTable(infos, null, RefactoringBundle.message("make.abstract"))

    override fun isOKActionEnabled() = selectedMemberInfos.size > 0

    override fun doAction() {
        val selectedMembers = selectedMemberInfos
        val targetClass = superClass!!
        checkPullUpConflicts(project, sourceClass, targetClass, selectedMembers, { close(OK_EXIT_CODE) }) {
            invokeRefactoring(createProcessor(sourceClass, targetClass, selectedMembers))
        }
    }

    companion object {
        fun createProcessor(
          sourceClass: KtClassOrObject,
          targetClass: PsiNamedElement,
          memberInfos: List<KotlinMemberInfo>
        ): PullUpProcessor {
            val targetPsiClass = targetClass as? PsiClass ?: (targetClass as KtClass).toLightClass()
            return PullUpProcessor(
                sourceClass.toLightClass() ?: error("can't build lightClass for $sourceClass"),
                targetPsiClass,
                memberInfos.mapNotNull { it.toJavaMemberInfo() }.toTypedArray(),
                DocCommentPolicy(KotlinCommonRefactoringSettings.Companion.getInstance().PULL_UP_MEMBERS_JAVADOC)
            )
        }
    }
}

@ApiStatus.Internal
fun KotlinMemberInfo.SuperType.canPullUpTo(): Boolean = overrides == false

/**
 * The rule of the dialog that disables a member for the chosen target class. For example, with `interface I` as the target,
 * `internal fun foo()` of `class Source : I` gives the reason that ends with "is internal. Interface I cannot hold internal members.".
 *
 * @param storage the members of [sourceClass] and of the classes between it and [targetClass]
 * @return why [targetClass] cannot take [memberInfo]; null if it can
 */
internal fun findPullUpRejectReason(
    memberInfo: KotlinMemberInfo,
    sourceClass: KtClassOrObject,
    targetClass: PsiNamedElement,
    storage: KotlinMemberInfoStorage,
): @Nls String? {
    val memberName = memberInfo.displayName
    val targetName = targetClass.qualifiedClassNameForRendering()
    val declarationInfo = when (memberInfo) {
        is KotlinMemberInfo.SuperType -> return when {
            !memberInfo.canPullUpTo() -> KotlinBundle.message("pull.up.rejected.superclass", memberName, targetName)
            !memberInfo.canPullUpTo(targetClass, storage) -> {
                RefactoringBundle.message("pull.up.rejected.extends.target", memberName, targetName)
            }
            else -> null
        }
        is KotlinMemberInfo.Declaration -> memberInfo
    }
    val member = declarationInfo.declaration
    if (member.hasModifier(KtTokens.CONST_KEYWORD)) return KotlinBundle.message("pull.up.rejected.const", memberName, targetName)

    if (targetClass is KtClass && targetClass.isInterface()) {
        val modifier = listOf(KtTokens.INTERNAL_KEYWORD, KtTokens.PROTECTED_KEYWORD).firstOrNull { member.hasModifier(it) }
        if (modifier != null) return KotlinBundle.message("pull.up.rejected.visibility", memberName, targetName, modifier.value)
    }

    if (targetClass is PsiClass) {
        if (!member.canMoveMemberToJavaClass(
                targetClass,
                declarationInfo.javaLiteralInitializerText,
                declarationInfo.hasJavaGetter,
            )
        ) return KotlinBundle.message("pull.up.rejected.java.target", memberName, targetName)
        if (member.isCompanionMemberOf(sourceClass)) {
            return KotlinBundle.message("pull.up.rejected.companion.to.java", memberName, targetName)
        }
    }
    if (memberInfo in storage.getDuplicatedMemberInfos(targetClass)) {
        return RefactoringBundle.message("pull.up.rejected.duplicated", memberName, targetName)
    }
    if (member in storage.getExtending(targetClass)) {
        return RefactoringBundle.message("pull.up.rejected.extends.target", memberName, targetName)
    }
    return null
}

/**
 * The rule of the "Make abstract" column of the dialog. A Java target class takes no abstract choice. An interface takes it for a
 * function, and for a property that does not have to be abstract there.
 *
 * @return whether [memberInfo] can become abstract in [targetClass]
 */
internal fun canBeAbstractIn(memberInfo: KotlinMemberInfo, sourceClass: KtClassOrObject, targetClass: PsiNamedElement): Boolean {
    if (targetClass !is KtClass) return false
    val member = memberInfo.member
    if (member !is KtNamedDeclaration) return false
    if (member.hasModifier(KtTokens.INLINE_KEYWORD) ||
        member.hasModifier(KtTokens.EXTERNAL_KEYWORD) ||
        member.hasModifier(KtTokens.LATEINIT_KEYWORD)
    ) return false
    if (member.isAbstractInInterface(sourceClass)) return false
    if (member.isConstructorParameterWithInterfaceTarget(targetClass)) return false
    if (member.isCompanionMemberOf(sourceClass)) return false

    if (!targetClass.isInterface()) return true

    return member is KtNamedFunction || (member is KtProperty && !member.mustBeAbstractInInterface()) || member is KtParameter
}

private fun KtNamedDeclaration.isConstructorParameterWithInterfaceTarget(targetClass: PsiNamedElement): Boolean {
    return targetClass is KtClass && targetClass.isInterface() && isConstructorDeclaredProperty()
}

@ApiStatus.Internal
fun KotlinMemberInfo.SuperType.canPullUpTo(superClass: PsiNamedElement, storage: KotlinMemberInfoStorage): Boolean {
    if (!canPullUpTo()) return false
    val declaration = superTypeEntry.resolveSuperTypeDeclaration() ?: return false
    return storage.getExtending(superClass).none { it.isEquivalentTo(declaration) }
}