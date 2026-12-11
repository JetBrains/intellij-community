// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.structureView

import com.intellij.ide.structureView.StructureViewBuilder
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.StructureViewModelBase
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.PsiStructureViewFactory
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.structureView.getStructureViewChildren
import org.jetbrains.kotlin.idea.structureView.isStructureViewNode

internal class KotlinFrontendStructureViewFactory: PsiStructureViewFactory {
  override fun isSuitableForFileStructure(): Boolean = false

  override fun getStructureViewBuilder(psiFile: PsiFile): StructureViewBuilder? {
    if (psiFile.fileType !is KotlinFileType) return null
    return object: TreeBasedStructureViewBuilder() {
      override fun createStructureViewModel(editor: Editor?): StructureViewModel {
        val rootElement = KotlinFrontendStructureViewElement(psiFile)
        return object : StructureViewModelBase(psiFile, editor, rootElement),
                        StructureViewModel.ElementInfoProvider {

          override fun isAlwaysShowsPlus(element: StructureViewTreeElement?): Boolean = false

          override fun isAlwaysLeaf(element: StructureViewTreeElement?): Boolean = false

          override fun isSuitable(element: PsiElement?): Boolean = isStructureViewNode(element)
        }
      }
    }
  }
}

internal class KotlinFrontendStructureViewElement(private val element: PsiElement): StructureViewTreeElement {
    override fun getValue(): Any {
        return element
    }

    override fun getPresentation(): ItemPresentation {
        TODO("Should not be called: structure view should be used for context info, prev/next actions only")
    }

    override fun getChildren(): Array<out TreeElement?> {
        return element.getStructureViewChildren { KotlinFrontendStructureViewElement(it) }.toTypedArray()
    }
}
