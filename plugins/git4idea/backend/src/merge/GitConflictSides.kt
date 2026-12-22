// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.merge

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.ArrayUtil
import com.intellij.vcsUtil.VcsFileUtil
import git4idea.GitUtil
import git4idea.commands.Git
import git4idea.commands.GitBinaryHandler
import git4idea.commands.GitCommand
import git4idea.commands.GitHandlerInputProcessorUtil
import git4idea.commands.GitLineHandler
import git4idea.util.GitFileUtils

/**
 * A side of the conflict of a file.
 *
 * @property content the content of the side, or null when the side has no content.
 * @property path the path of the content in the revision of the side, or null when the revision is unknown or has the content at no single
 *   path.
 */
internal class GitConflictSide(val content: ByteArray?, val path: FilePath?)

internal class GitConflictSides(val original: GitConflictSide, val yours: GitConflictSide, val theirs: GitConflictSide)

/**
 * Loads the sides of the conflict of the [path] with two git processes. The first finds the blob of each side in the index and in the
 * revision of the side. The second reads the blobs. Returns null when git fails or when the path cannot go into the input of git, so that
 * the caller loads each side with git processes of its own.
 */
internal fun loadConflictSidesInBatch(
  project: Project,
  root: VirtualFile,
  path: FilePath,
  revisions: GitMergeRevisions,
): GitConflictSides? {
  val relativePath = VcsFileUtil.relativePath(root, path)
  // git reads one object on each line, and it drops the whitespace between a blob and its path
  if (relativePath.isEmpty() || relativePath.any { it == '\n' || it == '\r' } || relativePath.first().isWhitespace()) return null

  val sideRevisions = listOf(revisions.original, revisions.yours, revisions.theirs)
  val stageNames = SIDE_STAGES.map { stage -> ":$stage:$relativePath" }
  val revisionNames = sideRevisions.mapNotNull { revision -> revision?.let { "${it.asString()}:$relativePath" } }
  val objectIds = findObjectIds(project, root, stageNames + revisionNames) ?: return null

  val blobs = objectIds.subList(0, SIDE_STAGES.size)
  var nextRevisionName = SIDE_STAGES.size
  val revisionBlobs = sideRevisions.map { revision -> if (revision != null) objectIds[nextRevisionName++] else null }
  val contents = readBlobs(project, root, relativePath, blobs.filterNotNull().distinct()) ?: return null

  val sides = blobs.indices.map { side ->
    val blob = blobs[side]
    val revision = sideRevisions[side]
    val sidePath = when {
      blob == null || revision == null -> null
      blob == revisionBlobs[side] -> path
      // The revision has the content at another path, for example after a rename
      else -> GitMergeUtil.doGetBlobPathInRevision(project, root, blob, revision, null)
    }
    GitConflictSide(blob?.let(contents::getValue), sidePath)
  }
  return GitConflictSides(original = sides[0], yours = sides[1], theirs = sides[2])
}

/**
 * Returns the id of the object of each of the [objectNames], in the order of the names. The id is null when the name names no object.
 * Returns null when git fails.
 */
private fun findObjectIds(project: Project, root: VirtualFile, objectNames: List<String>): List<String?>? {
  val handler = GitLineHandler(project, root, GitCommand.CAT_FILE)
  handler.setSilent(true)
  handler.setStdoutSuppressed(true)
  handler.addParameters("--batch-check=%(objectname)")
  handler.endOptions()
  handler.setInputProcessor(GitHandlerInputProcessorUtil.writeLines(objectNames, handler.charset))
  val result = Git.getInstance().runCommand(handler)
  // git writes one line for each name: the id of its object, or the name and the word "missing"
  val lines = result.output
  if (!result.success() || lines.size != objectNames.size) {
    LOG.warn("Cannot find the objects $objectNames in $root: ${result.errorOutputAsJoinedString}")
    return null
  }
  return lines.map { line -> line.takeIf(GitUtil::isPossibleHash) }
}

/**
 * Reads the [blobs] of the file at the [relativePath] with one git process. A blob goes through the filters or the textconv driver of the
 * path, as in [GitFileUtils.getFileContent]. Returns null when git fails.
 */
private fun readBlobs(project: Project, root: VirtualFile, relativePath: String, blobs: List<String>): Map<String, ByteArray>? {
  if (blobs.isEmpty()) return emptyMap()
  val handler = GitBinaryHandler(project, root, GitCommand.CAT_FILE)
  handler.setSilent(true)
  GitFileUtils.addTextConvParameters(project, handler, false)
  // The filters and the textconv driver need a "<blob> <path>" line. With %(rest), git also splits such a line without them.
  handler.addParameters("--batch=$BLOB_SEPARATOR%(objectname)%(rest)")
  handler.endOptions()
  handler.setInputProcessor(GitHandlerInputProcessorUtil.writeLines(blobs.map { blob -> "$blob $relativePath" }, handler.charset))
  val output = try {
    handler.run()
  }
  catch (e: VcsException) {
    LOG.warn("Cannot read the blobs $blobs of $relativePath in $root", e)
    return null
  }
  val headers = blobs.map { blob -> "$BLOB_SEPARATOR$blob$relativePath\n".toByteArray(handler.charset) }
  return splitBlobs(output, blobs, headers) ?: run {
    LOG.warn("Unexpected output of git cat-file for the blobs $blobs of $relativePath in $root")
    null
  }
}

/**
 * Splits the [output] of `git cat-file --batch` into the contents of the [blobs]. The content of each blob follows its header from
 * [headers], and git ends the content with a line break. Returns null when the output does not match the headers, or when a content
 * holds the header of the next blob, because the split is then not certain.
 */
private fun splitBlobs(output: ByteArray, blobs: List<String>, headers: List<ByteArray>): Map<String, ByteArray>? {
  val contents = HashMap<String, ByteArray>()
  var position = 0
  blobs.forEachIndexed { index, blob ->
    val header = headers[index]
    if (!ArrayUtil.startsWith(output, position, header)) return null
    val start = position + header.size
    // A content can have a line that looks like a header, so the search takes the complete header of the next blob
    val nextHeader = headers.getOrNull(index + 1)
    val end = nextHeader?.let { ArrayUtil.indexOf(output, it, start) } ?: output.size
    if (end <= start || output[end - 1] != '\n'.code.toByte()) return null
    // git writes each header once, so a second one is in a content, and the content can end at either of them
    if (nextHeader != null && ArrayUtil.indexOf(output, nextHeader, end + 1) >= 0) return null
    contents[blob] = output.copyOfRange(start, end - 1)
    position = end
  }
  return if (position == output.size) contents else null
}

/** The index stages of the original, the yours and the theirs sides, in this order. */
private val SIDE_STAGES = listOf(GitMergeUtil.ORIGINAL_REVISION_NUM, GitMergeUtil.YOURS_REVISION_NUM, GitMergeUtil.THEIRS_REVISION_NUM)

/** Starts the header of each blob in the output of `git cat-file --batch`. No text file has these bytes. */
private const val BLOB_SEPARATOR = "\u0001\u0002\u0003"

private val LOG = logger<GitConflictSides>()
