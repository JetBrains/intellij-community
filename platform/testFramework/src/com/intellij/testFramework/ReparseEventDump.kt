// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.lang.ASTNode
import com.intellij.openapi.Disposable
import com.intellij.pom.PomManager
import com.intellij.pom.PomModelAspect
import com.intellij.pom.event.PomModelEvent
import com.intellij.pom.event.PomModelListener
import com.intellij.pom.tree.TreeAspect
import com.intellij.pom.tree.events.impl.TreeChangeEventImpl
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiTreeChangeAdapter
import com.intellij.psi.PsiTreeChangeEvent
import org.jetbrains.annotations.TestOnly

/**
 * Writes the tree change events and the PSI events of [file] as text, for a gold file of [ChildrenReparseTestSupport.dumpStep].
 *
 * A tree change line names the kind of the change, the old child and the new child with their texts, and the offset in the parent.
 * A PSI event line names the event, the parent, and the child or the old and the new child.
 * The dump has no `before` PSI events: each one comes in a pair with an event after the change.
 */
@TestOnly
internal class ReparseEventDump(private val file: PsiFile) {
  private val root: ASTNode = file.node
  private val treeChanges = StringBuilder()
  private val psiEvents = StringBuilder()

  /** Collects the events of [file] until [parentDisposable] is disposed. */
  fun listen(parentDisposable: Disposable) {
    val model = PomManager.getModel(file.project)
    val treeAspect = model.getModelAspect(TreeAspect::class.java)
    model.addModelListener(object : PomModelListener {
      override fun modelChanged(event: PomModelEvent) {
        val changeSet = event.getChangeSet(treeAspect) as? TreeChangeEventImpl ?: return
        if (changeSet.rootElement === root) {
          appendTreeChanges(changeSet)
        }
      }

      override fun isAspectChangeInteresting(aspect: PomModelAspect): Boolean = aspect === treeAspect
    }, parentDisposable)

    PsiManager.getInstance(file.project).addPsiTreeChangeListener(object : PsiTreeChangeAdapter() {
      override fun childAdded(event: PsiTreeChangeEvent) = appendPsiEvent("childAdded", event, "child" to event.child)
      override fun childRemoved(event: PsiTreeChangeEvent) = appendPsiEvent("childRemoved", event, "child" to event.child)
      override fun childReplaced(event: PsiTreeChangeEvent) =
        appendPsiEvent("childReplaced", event, "old" to event.oldChild, "new" to event.newChild)

      override fun childMoved(event: PsiTreeChangeEvent) = appendPsiEvent("childMoved", event, "child" to event.child)
      override fun childrenChanged(event: PsiTreeChangeEvent) = appendPsiEvent("childrenChanged", event)
      override fun propertyChanged(event: PsiTreeChangeEvent) {
        if (event.file === file || event.element === file) {
          psiEvents.append("  propertyChanged ").append(event.propertyName).append('\n')
        }
      }
    }, parentDisposable)
  }

  /** The events that the dump collected, under the headers `tree change:` and `psi events:`. */
  fun text(): String = "tree change:\n$treeChanges" + "psi events:\n$psiEvents"

  private fun appendTreeChanges(event: TreeChangeEventImpl) {
    for (change in event.sortedChanges) {
      treeChanges.append("  in ").append(describe(change.changedParent)).append('\n')
      for (child in change.affectedChildren) {
        val info = change.getChangeByChild(child)
        val oldChild = info.oldChildNode
        val newChild = info.newChild
        val line = when {
          oldChild == null -> "add ${describe(newChild!!)}"
          newChild == null -> "remove ${describe(oldChild)}"
          oldChild === newChild -> "change inside ${describe(newChild)}, old length ${info.oldLength}"
          else -> "replace ${describe(oldChild)} with ${describe(newChild)}"
        }
        treeChanges.append("    ").append(line).append(" at ").append(info.offsetInParent).append('\n')
      }
    }
  }

  private fun appendPsiEvent(name: String, event: PsiTreeChangeEvent, vararg children: Pair<String, PsiElement?>) {
    if (event.file !== file && event.parent !== file) return
    psiEvents.append("  ").append(name)
    if (event.parent != null) psiEvents.append(" parent=").append(describe(event.parent))
    for ((role, child) in children) {
      if (child != null) psiEvents.append(' ').append(role).append('=').append(describe(child))
    }
    psiEvents.append('\n')
  }

  /** A removed node keeps its old text, so the description of an old child shows the old text. */
  private fun describe(node: ASTNode): String = "${node.elementType}${quote(node.text)}"

  private fun describe(element: PsiElement): String {
    val node = element.node
    return if (node == null) element.javaClass.simpleName else "${element.javaClass.simpleName}${quote(node.text)}"
  }

  /** The [text] in parentheses, cut to [MAX_TEXT] chars, with the line breaks as `\n`. */
  private fun quote(text: String): String {
    val shown = if (text.length > MAX_TEXT) text.take(MAX_TEXT) + "…" else text
    return "(${shown.replace("\n", "\\n")})"
  }

  private companion object {
    const val MAX_TEXT = 40
  }
}
