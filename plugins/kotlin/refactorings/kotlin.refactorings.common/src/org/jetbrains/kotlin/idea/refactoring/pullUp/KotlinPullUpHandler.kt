// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.pullUp

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiNamedElement
import com.intellij.refactoring.HelpID
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpFlow
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.util.CommonRefactoringUtil
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.refactoring.AbstractPullPushMembersHandler
import org.jetbrains.kotlin.idea.refactoring.canRefactorElement
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfoStorage
import org.jetbrains.kotlin.idea.refactoring.memberInfo.qualifiedClassNameForRendering
import org.jetbrains.kotlin.idea.refactoring.resolveAllSupertypes
import org.jetbrains.kotlin.idea.util.application.isUnitTestMode
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

@ApiStatus.Internal
class KotlinPullUpHandler : AbstractPullPushMembersHandler(
    refactoringName = PULL_MEMBERS_UP,
    helpId = HelpID.MEMBERS_PULL_UP,
    wrongPositionMessage = RefactoringBundle.message("the.caret.should.be.positioned.inside.a.class.to.pull.members.from")
) {
    companion object {
        @TestOnly
        val PULL_UP_TEST_HELPER_KEY: DataKey<TestHelper> = DataKey.Companion.create("PULL_UP_TEST_HELPER_KEY")
    }

    interface TestHelper {
        fun adjustMembers(members: List<KotlinMemberInfo>): List<KotlinMemberInfo>
        fun chooseSuperClass(superClasses: List<PsiNamedElement>): PsiNamedElement

        /**
         * The helper stands for the user. A helper of a test of the ModPlan flow runs the flow with the answers of the user, and the
         * question is not asked.
         *
         * @return whether the flow handled the pull up
         */
        fun runModPlanFlow(
            project: Project,
            classOrObject: KtClassOrObject,
            targetClass: PsiNamedElement,
            selectedMembers: List<KotlinMemberInfo>,
        ): Boolean = false
    }

    private fun reportNoSuperClasses(project: Project, editor: Editor?, classOrObject: KtClassOrObject) {
        val message = RefactoringBundle.getCannotRefactorMessage(
            RefactoringBundle.message(
                "class.does.not.have.base.classes.interfaces.in.current.project",
                classOrObject.qualifiedClassNameForRendering()
            )
        )
        CommonRefactoringUtil.showErrorHint(project, editor, message, PULL_MEMBERS_UP, HelpID.MEMBERS_PULL_UP)
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    override fun invoke(
        project: Project,
        editor: Editor?,
        classOrObject: KtClassOrObject?,
        member: KtNamedDeclaration?,
        dataContext: DataContext?
    ) {
        if (classOrObject == null) {
            reportWrongContext(project, editor)
            return
        }

        val superClasses = findPullUpSuperClasses(classOrObject)

        if (superClasses.isEmpty()) {
            val containingClass = classOrObject.getStrictParentOfType<KtClassOrObject>()
            if (containingClass != null) {
                invoke(project, editor, containingClass, classOrObject, dataContext)
            } else {
                reportNoSuperClasses(project, editor, classOrObject)
            }
            return
        }

        if (!isUnitTestMode() && ModPlanPullUpFlow.run(project, classOrObject, listOfNotNull(member))) return

        val memberInfoStorage = KotlinMemberInfoStorage(classOrObject)
        val members = allowAnalysisOnEdt { memberInfoStorage.getClassMemberInfos(classOrObject) }

        if (isUnitTestMode()) {
            val helper = requireNotNull(dataContext?.getData(PULL_UP_TEST_HELPER_KEY))
            val selectedMembers = helper.adjustMembers(members)
            val targetClass = helper.chooseSuperClass(superClasses)
            if (helper.runModPlanFlow(project, classOrObject, targetClass, selectedMembers)) return
            ModPlanPullUpFlow.failIfLegacyRunsInTests(classOrObject)
            checkPullUpConflicts(project, classOrObject, targetClass, selectedMembers) {
                KotlinPullUpDialog.createProcessor(classOrObject, targetClass, selectedMembers).run()
            }
        } else {
            val manager = classOrObject.manager
            members.filter { manager.areElementsEquivalent(it.member, member) }.forEach { it.isChecked = true }

            KotlinPullUpDialog(project, classOrObject, superClasses, memberInfoStorage).show()
        }
    }
}

/** @return the base classes of [classOrObject] that the pull up lists, sorted by name */
internal fun findPullUpSuperClasses(classOrObject: KtClassOrObject): List<PsiNamedElement> = classOrObject
    .resolveAllSupertypes()
    .mapNotNull { declaration ->
        if ((declaration is KtClass || declaration is PsiClass)
            && declaration.canRefactorElement()
        ) declaration as PsiNamedElement else null
    }
    .sortedBy { it.qualifiedClassNameForRendering() }

@get:NlsContexts.DialogTitle
@get:ApiStatus.Internal
val PULL_MEMBERS_UP: String get() = RefactoringBundle.message("pull.members.up.title")