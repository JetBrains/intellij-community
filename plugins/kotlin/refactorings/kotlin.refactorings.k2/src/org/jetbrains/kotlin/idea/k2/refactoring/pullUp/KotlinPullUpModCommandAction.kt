// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.modcommand.ModCommandAction
import com.intellij.openapi.project.Project
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpRefactoring
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * Creates the "Pull Members Up" action of [sourceClass] for a client that has no Swing, such as the language server.
 * The member at the caret starts selected in the form of the action.
 *
 * The caller holds a read action. The language server module cannot see the engine, so it calls this function.
 *
 * For example, the caret is on `fun foo()` in `class B : A()`. [sourceClass] is `B` and [member] is `foo`. The result is the action
 * that asks for the target class and the members, and `foo` starts selected.
 *
 * A class with no action gives the action of the class around it, as `KotlinPullUpHandler` does. The class then starts selected, but a
 * member of a companion object stays selected, because the outer class lists it. For example, the caret on `fun bar()` in
 * `class B : A() { companion object { fun bar() {} } }` gives the action of `B` with `bar` selected.
 *
 * @param member the declaration at the caret, or null if the caret is on the class itself
 * @return the action, or null if neither the class nor a class around it has a base class to pull the members up to
 */
@ApiStatus.Internal
fun createKotlinPullUpAction(project: Project, sourceClass: KtClassOrObject, member: KtNamedDeclaration?): ModCommandAction? {
    var source = sourceClass
    var selected = member
    while (true) {
        ModPlanPullUpRefactoring.createAction(project, source, selected)?.let { return it }
        val containingClass = source.getStrictParentOfType<KtClassOrObject>() ?: return null
        if (!(source is KtObjectDeclaration && source.isCompanion() && selected != null)) {
            selected = source
        }
        source = containingClass
    }
}
