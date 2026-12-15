// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.merge

import com.intellij.openapi.util.text.StringUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.log.impl.HashImpl
import git4idea.test.GitSingleRepoContext
import git4idea.test.file
import git4idea.test.git
import git4idea.test.gitSingleRepoContextFixture
import git4idea.test.prepareConflict
import git4idea.test.prepareRemoteRepo
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@TestApplication
internal class GitMergeDialogCustomizerTest {
  private val contextFixture = gitSingleRepoContextFixture()
  private val context: GitSingleRepoContext get() = contextFixture.get()

  // IJPL-253755: the merged branch name must survive another branch that shares the merged commit.
  @Test
  fun `test merged branch name resolves when another branch shares the commit`(): Unit = with(context) {
    repo.prepareConflict(initialBranch = "master", featureBranch = "feature", conflictingFile = "c.txt")
    git("branch other master") // 'other' now points at the same commit as 'master'
    git("merge master", true) // conflicts on 'feature'
    repo.update()

    // Before the fix the shared commit made the lookup ambiguous and the label fell back to the short hash.
    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("master")
  }

  // IJPL-259872: a single local branch at the commit of the merged remote branch must not replace it.
  @Test
  fun `test merged remote branch name wins over a local branch at the same commit`(): Unit = with(context) {
    repo.prepareConflict(initialBranch = "master", featureBranch = "feature", conflictingFile = "c.txt")
    git("remote add origin http://example.git")
    git("update-ref refs/remotes/origin/master master")
    git("branch -f master master~1") // local 'master' is behind 'origin/master'
    git("branch copy origin/master") // only 'copy' points at the same commit as 'origin/master'
    git("merge origin/master", true) // conflicts on 'feature'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("origin/master")
  }

  // IJPL-259872: several local branches at the commit of the merged remote branch must not hide it.
  @Test
  fun `test merged remote branch name wins over several local branches at the same commit`(): Unit = with(context) {
    repo.prepareConflict(initialBranch = "master", featureBranch = "feature", conflictingFile = "c.txt")
    git("remote add origin http://example.git")
    git("update-ref refs/remotes/origin/master master")
    git("branch copy origin/master") // 'master' and 'copy' point at the same commit as 'origin/master'
    git("merge origin/master", true) // conflicts on 'feature'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("origin/master")
  }

  // IJPL-263670: `git pull` records the merged branch without its remote, for example "Merge branch 'master' of <url>".
  // The upstream branch must then win over a local branch at the same commit.
  @Test
  fun `test pulled upstream branch name wins over a local branch at the same commit`(): Unit = with(context) {
    prepareIncomingConflict()
    git("pull --no-rebase", true) // conflicts on 'master'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("origin/master")
  }

  // IJPL-263670: `git pull origin other` records 'other' without its remote. The remote branch must win over a local
  // branch of the same name and over the upstream branch at the same commit.
  @Test
  fun `test pulled remote branch name wins over a local branch of the same name`(): Unit = with(context) {
    prepareIncomingConflict()
    git("branch other copy")
    git("push origin other") // 'other', 'origin/other' and 'origin/master' point at the incoming commit
    git("pull --no-rebase origin other", true) // conflicts on 'master'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("origin/other")
  }

  // IJPL-263670: two remotes have the pulled branch at the same commit. The URL that git records must choose the remote.
  // Each URL holds a space, which git writes as it is.
  @ParameterizedTest
  @ValueSource(strings = ["first", "second"])
  fun `test pulled branch name comes from the remote with the recorded URL`(remote: String): Unit = with(context) {
    prepareIncomingConflict()
    prepareRemoteRepo(repo, testNioRoot.resolve("first remote.git"), "first")
    prepareRemoteRepo(repo, testNioRoot.resolve("second remote.git"), "second")
    git("push first copy:other")
    git("push second copy:other") // 'first/other' and 'second/other' point at the incoming commit
    git("pull --no-rebase $remote other", true) // conflicts on 'master'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("$remote/other")
  }

  // IJPL-263670: `git pull origin tag v1` records the tag with the URL in MERGE_MSG. A branch at the same commit must not
  // replace it.
  @Test
  fun `test pulled tag name wins over a branch at the same commit`(): Unit = with(context) {
    prepareIncomingConflict()
    git("tag -a v1 -m v1 copy")
    git("push origin v1")
    git("pull --no-rebase origin tag v1", true) // conflicts on 'master'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("v1")
  }

  // IJPL-263670: `git merge v1` records the tag. A branch at the same commit must not replace it.
  @Test
  fun `test merged tag name wins over a branch at the same commit`(): Unit = with(context) {
    repo.prepareConflict(initialBranch = "master", featureBranch = "feature", conflictingFile = "c.txt")
    git("tag v1 master")
    git("merge v1", true) // conflicts on 'feature'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("v1")
  }

  // IJPL-263670: the description must not call a merged tag a branch.
  @Test
  fun `test merge description shows a merged tag without the word branch`(): Unit = with(context) {
    repo.prepareConflict(initialBranch = "master", featureBranch = "feature", conflictingFile = "c.txt")
    git("tag v1 master")
    git("merge v1", true) // conflicts on 'feature'
    repo.update()

    val description = GitDefaultMergeDialogCustomizer(project).getMultipleFileMergeDescription(listOf(repo.root))
    assertThat(StringUtil.stripHtml(description, false)).isEqualTo("Merging v1 into branch feature")
  }

  // IJPL-263670: git records the ref name as the user writes it, for example 'refs/remotes/origin/master'.
  @Test
  fun `test merged full ref name wins over a local branch at the same commit`(): Unit = with(context) {
    repo.prepareConflict(initialBranch = "master", featureBranch = "feature", conflictingFile = "c.txt")
    git("remote add origin http://example.git")
    git("update-ref refs/remotes/origin/master master")
    git("branch -m master main") // only 'main' shares the commit with 'origin/master'
    git("merge refs/remotes/origin/master", true) // conflicts on 'feature'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("origin/master")
  }

  // IJPL-263670: `git merge <hash>` records the commit, which names no ref. The single branch at that commit must name it.
  @Test
  fun `test merged commit shows the single branch at that commit`(): Unit = with(context) {
    val mergedHash = repo.prepareConflict(initialBranch = "master", featureBranch = "feature", conflictingFile = "c.txt")
    git("merge ${mergedHash.take(10)}", true) // conflicts on 'feature'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("master")
  }

  // IJPL-263670: `git merge <hash>` records the commit, which names no ref. With two branches at that commit, the label
  // must show the hash.
  @Test
  fun `test merged commit shows its hash when several branches point at it`(): Unit = with(context) {
    val mergedHash = repo.prepareConflict(initialBranch = "master", featureBranch = "feature", conflictingFile = "c.txt")
    git("branch other master") // 'master' and 'other' point at the merged commit
    git("merge ${mergedHash.take(10)}", true) // conflicts on 'feature'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo(HashImpl.build(mergedHash).toShortString())
  }

  // IJPL-253755: the rebase onto branch must never be read from MERGE_MSG. During a rebase git writes the replayed
  // commit message to MERGE_MSG, so a branch quoted there is unrelated to the onto branch. This guards
  // resolveRebaseOntoBranch against gaining the MERGE_MSG tie-breaker that the merge path uses.
  @Test
  fun `test rebase onto branch is not resolved from merge message`(): Unit = with(context) {
    val f = file("f.txt")
    f.create("a\nb\nc\n").addCommit("base")
    git("checkout -b feature")
    f.write("a\nFEATURE\nc\n").addCommit("on_feature")
    git("checkout master")
    f.write("a\nMAIN\nc\n").addCommit("on_master")
    git("branch release master") // 'release' shares master's tip, which is the rebase onto
    git("checkout feature")
    git("rebase master", true) // conflict replaying 'on_feature' onto master
    // git writes the replayed commit message to MERGE_MSG. Seed the form git produces for a branch merge, because
    // the test git executor cannot put a single quote in a commit subject.
    repo.repositoryFiles.mergeMessageFile.writeText("Merge branch 'release'\n\n# Conflicts:\n#\tf.txt\n")
    repo.update()

    // 'release' appears only in MERGE_MSG. Reading it here would mislabel the onto branch as 'release'.
    val ontoLabel = getSingleMergeBranchName(listOf(repo))
    assertThat(ontoLabel).isNotNull()
    assertThat(ontoLabel).isNotEqualTo("release")
  }

  // The IJPL-263670 steps: 'master' tracks 'origin/master', each of them has a commit that changes c.txt,
  // and the local branch 'copy' points at the incoming commit.
  private fun GitSingleRepoContext.prepareIncomingConflict() {
    val file = file("c.txt")
    file.create("initial\n").addCommit("initial")
    prepareRemoteRepo(repo)
    git("push --set-upstream origin master")
    file.append("incoming\n").addCommit("incoming")
    git("push origin master")
    git("branch copy")
    git("reset --hard HEAD~1")
    file.append("local\n").addCommit("local")
  }
}
