// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.uast.test.common.kotlin

import com.intellij.platform.uast.testFramework.common.UElementToParentMap
import com.intellij.platform.uast.testFramework.common.visitUFileAndGetResult
import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNameIdentifierOwner
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.uast.UAnchorOwner
import org.jetbrains.uast.UBinaryExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UFile
import org.jetbrains.uast.UIdentifier
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.sourcePsiElement
import org.jetbrains.uast.toUElement
import org.jetbrains.uast.toUElementOfExpectedTypes
import org.jetbrains.uast.toUElementOfType
import org.jetbrains.uast.visitor.AbstractUastVisitor
import org.jetbrains.uast.withContainingElements
import org.opentest4j.AssertionFailedError
import kotlin.test.assertIsNot
import kotlin.test.assertNotNull
import kotlin.test.fail

fun UFile.asIdentifiersWithParents() = object : IndentedPrintingVisitor(KtBlockExpression::class) {
    override fun render(element: PsiElement): CharSequence? = element.toUElementOfType<UIdentifier>()?.let { uIdentifier ->
        StringBuilder().apply {
            append(uIdentifier.sourcePsiElement!!.text)
            append(" -> ")
            append(uIdentifier.uastParent?.asLogString())
        }
    }
}.visitUFileAndGetResult(this)

fun UFile.testIdentifiersParents() {
    accept(object : AbstractUastVisitor() {
        override fun visitElement(node: UElement): Boolean {
            // Usage of UElement as PsiElement is not recommended, but some still use that way.
            // E.g., https://issuetracker.google.com/issues/217320692
            if (node is PsiNameIdentifierOwner) {
                assertIsNot<PsiCompiledElement>(node.nameIdentifier)
            }

            val uIdentifier = when (node) {
                is UAnchorOwner -> node.uastAnchor ?: return false
                is UBinaryExpression -> node.operatorIdentifier ?: return false
                else -> return false
            }

            assertParents(node, uIdentifier)
            val identifierSourcePsi = uIdentifier.sourcePsi ?: return false
            val operatorIdentifierFromSource = identifierSourcePsi.toUElementOfType<UIdentifier>()
                ?: fail("$identifierSourcePsi of ${identifierSourcePsi.javaClass} should be convertible to UIdentifier")
            assertParents(node, operatorIdentifierFromSource)

            return false
        }
    })
}

private fun Sequence<UElement>.log() = this.joinToString { it.asLogString() }

private fun assertParents(node: UElement, uastAnchor: UIdentifier?) {
    // skipping such elements because they are ambiguous (properties and getters for instance)
    if (node.sourcePsi.toUElement() != node) return
    if (uastAnchor == null)
        throw AssertionError("no uast anchor for node = $node")
    val nodeParents = node.withContainingElements.log()
    val anchorParentParents = uastAnchor.uastParent?.withContainingElements?.log() ?: ""
    // dropping node itself because we allow children to share identifiers with parents (primary constructor for instance)
    val parentsSuffix = node.withContainingElements.drop(1).log()
    if (!anchorParentParents.endsWith(parentsSuffix))
        throw AssertionFailedError(
            "wrong parents for '${uastAnchor.sourcePsi?.text}' owner: $node[${node.sourcePsi}[${node.sourcePsi?.text}]]",
            nodeParents,
            anchorParentParents
        )
}

private fun refNameRetriever(psiElement: PsiElement): UElement? =
    when (val uElement = psiElement.toUElementOfExpectedTypes(UCallExpression::class.java, UReferenceExpression::class.java)) {
        is UReferenceExpression -> uElement.referenceNameElement
        is UCallExpression -> uElement.classReference?.referenceNameElement
        else -> null
    }?.also {
        assertNotNull(it.sourcePsi, "referenceNameElement should have physical source, origin = $psiElement")
    }

fun UFile.asRefNames() = object : UElementToParentMap(::refNameRetriever) {
    override fun renderSource(element: PsiElement): String = element.javaClass.simpleName
}.visitUFileAndGetResult(this)
