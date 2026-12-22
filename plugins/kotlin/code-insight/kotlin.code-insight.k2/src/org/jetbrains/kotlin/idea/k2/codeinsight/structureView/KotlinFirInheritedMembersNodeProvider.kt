// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structureView

import com.intellij.ide.util.InheritedMembersNodeProvider
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.psi.NavigatablePsiElement
import org.jetbrains.kotlin.analysis.api.scopes.declaredMemberScope
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.visibility.isVisibleInClass
import org.jetbrains.kotlin.psi.KtClassOrObject

class KotlinFirInheritedMembersNodeProvider : InheritedMembersNodeProvider<TreeElement>() {
    override fun provideNodes(node: TreeElement): Collection<TreeElement> {
        if (node !is KotlinFirStructureViewElement) return listOf()

        val ktClassOrObject = node.element as? KtClassOrObject ?: return listOf()

        analyze(ktClassOrObject) {
            
            val children = mutableListOf<TreeElement>()
            val classSymbol = ktClassOrObject.symbol as? KaClassSymbol ?: return listOf()

            val inheritedMembers = classSymbol.memberScope.declarations
                .minus(classSymbol.declaredMemberScope.declarations.toSet())
            for (memberSymbol in inheritedMembers) {
                if (memberSymbol is KaClassSymbol) continue
                if (memberSymbol is KaCallableSymbol && !memberSymbol.isVisibleInClass(classSymbol)) continue
                val psi = memberSymbol.psi
                if (psi is NavigatablePsiElement) {
                    children.add(KotlinFirStructureViewElement(psi, ktClassOrObject, memberSymbol.createPointer(), isInherited = true))
                }
            }

            return children
        }
    }
}