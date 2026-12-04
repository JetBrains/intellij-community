// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeinsights.impl.base.intentions

import com.intellij.ide.util.PsiClassRenderingInfo
import com.intellij.ide.util.PsiElementRenderingInfo
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * Renders a Kotlin class, a Kotlin enum entry, or a Java class in a target popup.
 */
object ClassRenderingInfo : PsiElementRenderingInfo<PsiElement> {
    /**
     * Puts the enum entries first, then the Kotlin classes, then the Java classes.
     */
    val comparator: Comparator<PsiElement> = run {
        val javaComparator = PsiElementRenderingInfo.getComparator(PsiClassRenderingInfo.INSTANCE)
        val kotlinComparator = PsiElementRenderingInfo.getComparator<KtClassOrObject>(this)
        Comparator { o1, o2 ->
            when {
                o1 is KtEnumEntry && o2 is KtEnumEntry -> o1.name!!.compareTo(o2.name!!)
                o1 is KtEnumEntry -> -1
                o2 is KtEnumEntry -> 1
                o1 is KtClassOrObject && o2 is KtClassOrObject -> kotlinComparator.compare(o1, o2)
                o1 is KtClassOrObject -> -1
                o2 is KtClassOrObject -> 1
                o1 is PsiClass && o2 is PsiClass -> javaComparator.compare(o1, o2)
                else -> 0
            }
        }
    }

    override fun getPresentableText(element: PsiElement): String {
        val text = when (element) {
            is KtClassOrObject -> element.name
            is PsiClass -> PsiClassRenderingInfo.INSTANCE.getPresentableText(element)
            else -> null
        }
        return text.orEmpty()
    }

    override fun getContainerText(element: PsiElement): String? {
        return when (element) {
            is KtEnumEntry -> element.containingClassOrObject?.fqName?.asString()
            is KtClassOrObject -> element.containingKtFile.packageFqName.takeUnless { it.isRoot }?.asString()
            is PsiClass -> PsiClassRenderingInfo.getContainerTextStatic(element)
            else -> null
        }
    }
}
