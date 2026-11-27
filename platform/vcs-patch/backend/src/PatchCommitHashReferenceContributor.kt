// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.backend

import com.intellij.model.Pointer
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.toTextRange
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.patterns.PlatformPatterns
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.PsiDocumentationTargetProvider
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.PatchTextLine
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.PsiReferenceContributor
import com.intellij.psi.PsiReferenceProvider
import com.intellij.psi.PsiReferenceRegistrar
import com.intellij.psi.impl.FakePsiElement
import com.intellij.util.ProcessingContext
import com.intellij.vcs.log.impl.VcsCommitHashNavigator
import com.intellij.vcs.log.impl.VcsProjectLog
import com.intellij.vcsUtil.VcsUtil
import org.jetbrains.annotations.Nls

/**
 * Gives each commit hash in a text line of a patch outside its file sections a [PatchCommitHashReference]. These lines
 * are the preface and the trailer of a mail, such as the `From <hash>` line and the commit message. A text line in a
 * file section is a Git extended header, such as `index 0123456..789abcd`, and its hashes name blobs, not commits.
 * The hash of the `(revision <hash>)` suffix of a `--- `, `+++ ` or `*** ` file header also gets a reference, by
 * [revisionHashRange]. The patch writer of the IDE writes this suffix.
 *
 * A word is a hash by [commitHashRanges]. The reference does not check that the VCS Log holds the commit: the
 * [VcsCommitHashNavigator] searches for it when the user follows the link.
 * The reference resolves only when the project has an active VCS.
 */
internal class PatchCommitHashReferenceContributor : PsiReferenceContributor() {
  override fun registerReferenceProviders(registrar: PsiReferenceRegistrar) {
    val pattern = PlatformPatterns.psiElement(PatchTextLine::class.java).withParent(PsiFile::class.java)
    registrar.registerReferenceProvider(pattern, PatchCommitHashReferenceProvider { commitHashRanges(it) })
    registrar.registerReferenceProvider(PlatformPatterns.psiElement(PatchPathLine::class.java),
                                        PatchCommitHashReferenceProvider { listOfNotNull(revisionHashRange(it)) })
  }

  private class PatchCommitHashReferenceProvider(private val hashRanges: (CharSequence) -> List<TextRange>) : PsiReferenceProvider() {
    override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> =
      hashRanges(element.text).map { PatchCommitHashReference(element, it) }.toTypedArray()
  }
}

/** Gives the hint that the editor shows for a [PatchCommitHashReference], in place of the class name of its target. */
internal class PatchCommitHashDocumentationTargetProvider : PsiDocumentationTargetProvider {
  override fun documentationTarget(element: PsiElement, originalElement: PsiElement?): DocumentationTarget? {
    val target = element as? PatchCommitHashTarget ?: return null
    return PatchCommitHashDocumentationTarget(target.hash, VcsBundle.message("patch.commit.hash.reference.hint", target.hash))
  }
}

/**
 * Returns the ranges of the commit hashes in [text], by the rules of the commit hash links of Markdown: a hash has
 * 7 to 16, 40 or 64 hexadecimal digits, with at least one digit and one letter. It does not touch a word, a path, a URL
 * or an email. A period after the hash is allowed when it ends a sentence.
 */
internal fun commitHashRanges(text: CharSequence): List<TextRange> =
  COMMIT_HASH.findAll(text).mapNotNull { match ->
    val hash = match.value
    if (hash.length !in HASH_LENGTHS || hash.none(Char::isDigit) || hash.none(Char::isLetter)) null
    else match.range.toTextRange()
  }.toList()

/**
 * Returns the range of the commit hash in the `(revision <hash>)` suffix of a `--- `, `+++ ` or `*** ` file header
 * [line], such as `--- a/a.txt<tab>(revision 0123abc)`. The hash has the form of [commitHashRanges].
 * Returns null for another line, and for a revision that is not a hash, such as `(revision Local Version)`.
 */
internal fun revisionHashRange(line: CharSequence): TextRange? {
  if (!line.startsWith("--- ") && !line.startsWith("+++ ") && !line.startsWith("*** ")) return null
  val group = REVISION_SUFFIX.find(line)?.groups?.get(1) ?: return null
  val hash = group.range.toTextRange()
  return if (commitHashRanges(hash.subSequence(line)).singleOrNull()?.length == hash.length) hash else null
}

private val REVISION_SUFFIX = Regex("""\s\(revision ([0-9a-fA-F]+)\)\s*$""")

private val HASH_LENGTHS = (7..16).toSet() + setOf(40, 64)

private val COMMIT_HASH = Regex("""(?<![\w./#?&@%-])[0-9a-fA-F]{7,64}(?![\w/@-])(?!\.[\w/-])""")

/**
 * A soft reference from a commit hash to a [PatchCommitHashTarget].
 * It does not rename and does not bind: a patch is a record of a change.
 */
private class PatchCommitHashReference(line: PsiElement, range: TextRange) : PsiReferenceBase<PsiElement>(line, range, true) {
  override fun resolve(): PsiElement? {
    val project = element.project
    if (project.isDefault || !ProjectLevelVcsManager.getInstance(project).hasActiveVcss()) return null
    return PatchCommitHashTarget(element, rangeInElement.substring(element.text))
  }

  override fun getVariants(): Array<Any> = emptyArray()

  override fun handleElementRename(newElementName: String): PsiElement = element

  override fun bindToElement(element: PsiElement): PsiElement = this.element
}

/** Shows the commit of [hash] in the VCS Log, see [VcsCommitHashNavigator.showCommit]. The patch file is the context. */
private class PatchCommitHashTarget(private val source: PsiElement, val hash: @NlsSafe String) : FakePsiElement(), Navigatable {
  override fun getParent(): PsiElement = source

  override fun getText(): String = hash

  override fun navigate(requestFocus: Boolean) {
    val file = source.containingFile?.originalFile?.virtualFile
    VcsCommitHashNavigator.getInstance(project).showCommit(hash, file?.let(VcsUtil::getFilePath))
  }

  override fun canNavigate(): Boolean = VcsProjectLog.isAvailable(project)

  override fun canNavigateToSource(): Boolean = false
}

private class PatchCommitHashDocumentationTarget(private val hash: @NlsSafe String, private val hint: @Nls String) : DocumentationTarget {
  override fun createPointer(): Pointer<out DocumentationTarget> = Pointer.hardPointer(this)

  override fun computePresentation(): TargetPresentation = TargetPresentation.builder(hash).presentation()

  override val navigatable: Navigatable? get() = null

  override fun computeDocumentationHint(): @Nls String = hint
}
