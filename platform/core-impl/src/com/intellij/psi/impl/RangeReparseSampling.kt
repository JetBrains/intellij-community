// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.diagnostic.PluginException
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.lang.ASTNode
import com.intellij.lang.FileASTNode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.diagnostic.Attachment
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IReparseableChildrenElementType
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.util.concurrent.atomic.AtomicLong

/**
 * The check of a sample of the range reparses of [IReparseableChildrenElementType] in production.
 *
 * In unit tests, [RangeReparser] compares each accepted range reparse with a full parse of the new text, see [RangeReparseVerifier.verify].
 * In production, that costs a full parse per keystroke. So [sample] takes one range reparse of every N.
 * It replays that range reparse in the coroutine scope of the project, from the old text and the new text of the file alone.
 * The replay parses the old text and reparses the range in that tree with the new text.
 * Then it parses the new text and compares the children of the node.
 * It runs in a read action, because a parser can read the project model, such as the Java language level.
 * The replay makes one attempt. A write action cancels it, and the replay then compares nothing, so steady typing costs no repeated parses.
 *
 * The registry key `psi.reparse.children.verify.every` sets N. The value 0 takes the default: 1000 in an EAP or an internal build.
 * The default is off in a release build and in unit tests. A difference logs an error for the plugin of the type.
 */
@Service(Service.Level.PROJECT)
@ApiStatus.Internal
class RangeReparseSampling(private val scope: CoroutineScope) {
  private val counter = AtomicLong()

  /** The result of [replay]. */
  sealed interface Replay {
    /** The replay took no range reparse, so there is nothing to compare. */
    object NoRangeReparse : Replay

    /** A write action canceled the read action of the replay, so the replay compared nothing. */
    object Canceled : Replay

    /** The children after the range reparse are equal to the children of a full parse. */
    object Match : Replay

    /** The children differ. [expected] are the children of the full parse, [actual] the children after the range reparse. */
    class Mismatch(val type: IElementType, val expected: List<ASTNode>?, val actual: List<ASTNode>) : Replay {
      val message: String
        get() {
          val expected = expected ?: return "The range reparse of $type gives a tree with no node of the type at the place of a full parse"
          val index = RangeReparseVerifier.firstDifference(expected, actual)
          return "The range reparse of $type gives a tree that differs from a full parse: ${expected.size} children in the full parse, " +
                 "${actual.size} after the range reparse, the first difference at the child $index: " +
                 "${expected.getOrNull(index)?.elementType} in the full parse, ${actual.getOrNull(index)?.elementType} after the range reparse"
        }
    }
  }

  /**
   * Replays the range reparse [reparsed] of the change [changedRange] of [file] on a background thread, when the sample takes this one.
   * [oldText] is the text of [oldFileNode], and [newText] the new text of the file. The close of the project cancels the replay.
   */
  fun sample(
    file: PsiFileImpl,
    oldFileNode: FileASTNode,
    oldText: CharSequence,
    newText: CharSequence,
    changedRange: TextRange,
    reparsed: NodeReparse.RangeReplaced,
  ) {
    val every = every()
    if (every <= 0 || counter.incrementAndGet() % every != 0L) return
    val type = reparsed.oldNode.elementType
    // The texts come from the document, and the next change can replace them. A string stays.
    val oldCopy = oldText.toString()
    val newCopy = newText.toString()
    scope.launch(Dispatchers.Default) {
      try {
        val replay = replay(file, oldFileNode, oldCopy, newCopy, changedRange)
        if (replay is Replay.Mismatch) {
          report(replay, oldCopy, newCopy)
        }
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        LOG.warn("The replay of the range reparse of $type failed", e)
      }
    }
  }

  companion object {
    private val LOG = logger<RangeReparseSampling>()
    private const val REGISTRY_KEY = "psi.reparse.children.verify.every"
    private const val DEFAULT_EVERY = 1000

    /** The service of [project], or null when the project is disposed or has no services, as in a core environment. */
    @JvmStatic
    fun getInstance(project: Project): RangeReparseSampling? {
      return if (project.isDisposed) null else project.serviceOrNull<RangeReparseSampling>()
    }

    /**
     * Replays the range reparse of the change [changedRange] from [oldText] to [newText] in a copy of [file].
     * Then it compares the result with a full parse of [newText].
     * The replay makes one attempt of a read action. A pending or running write action cancels it, and the replay gives [Replay.Canceled].
     * The replay compares nothing when [file] is no longer valid.
     */
    @VisibleForTesting
    @RequiresBackgroundThread
    fun replay(file: PsiFileImpl, oldFileNode: FileASTNode, oldText: String, newText: String, changedRange: TextRange): Replay {
      return try {
        ReadAction.computeCancellableUnsafe<Replay, RuntimeException> { compare(file, oldFileNode, oldText, newText, changedRange) }
      }
      catch (_: ReadAction.CannotReadException) {
        Replay.Canceled
      }
    }

    @RequiresReadLock
    private fun compare(file: PsiFileImpl, oldFileNode: FileASTNode, oldText: String, newText: String, changedRange: TextRange): Replay {
      if (!file.isValid) return Replay.NoRangeReparse
      val oldRoot = BlockSupportImpl.parseFileCopy(file, oldFileNode, oldText) as FileASTNode
      val oldCopy = oldRoot.psi as PsiFileImpl
      val reparsed = BlockSupportImpl.reparseIncrementally(oldCopy, oldRoot, changedRange, newText, false) as? NodeReparse.RangeReplaced
                     ?: return Replay.NoRangeReparse
      val node = reparsed.oldNode
      val type = node.elementType
      val freshRoot = BlockSupportImpl.parseFileCopy(file, oldFileNode, newText)
      val freshNode = RangeReparseVerifier.findNodeAt(freshRoot, node.startOffset, node.textLength + newText.length - oldText.length, type)
      val expected = freshNode?.let { RangeReparseVerifier.children(it.firstChildNode, null) }
      val actual = RangeReparseVerifier.mergedChildren(reparsed)
      return if (expected != null && RangeReparseVerifier.sameChildren(expected, actual)) Replay.Match else Replay.Mismatch(type, expected, actual)
    }

    /** Logs [mismatch] for the plugin of its type. The texts and the trees go into the attachments of an internal build only, because they hold user code. */
    private fun report(mismatch: Replay.Mismatch, oldText: String, newText: String) {
      val exception = PluginException.createByClass(mismatch.message, null, mismatch.type.javaClass)
      val attachments = if (ApplicationManager.getApplication().isInternal) {
        arrayOf(
          Attachment("expected.txt", mismatch.expected?.let { RangeReparseVerifier.dump(it) } ?: "no node"),
          Attachment("actual.txt", RangeReparseVerifier.dump(mismatch.actual)),
          Attachment("newText.txt", newText),
          Attachment("oldText.txt", oldText),
        )
      }
      else {
        arrayOf(
          Attachment("expectedTypes.txt", mismatch.expected?.let { RangeReparseVerifier.typesOf(it) } ?: "no node"),
          Attachment("actualTypes.txt", RangeReparseVerifier.typesOf(mismatch.actual)),
        )
      }
      LOG.error(mismatch.message, exception, *attachments)
    }

    /**
     * The sample rate: one range reparse of this many. 0 turns the sample off.
     * A unit test samples only with the registry key, because a test application is internal, and the replay adds parses to a performance test.
     */
    @VisibleForTesting
    fun every(): Int {
      val value = Registry.intValue(REGISTRY_KEY, 0)
      if (value != 0) return value
      val application = ApplicationManager.getApplication()
      return if (!application.isUnitTestMode && (application.isEAP || application.isInternal)) DEFAULT_EVERY else 0
    }
  }
}
