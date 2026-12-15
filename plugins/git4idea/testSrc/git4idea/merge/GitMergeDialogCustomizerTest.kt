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

  // IJPL-263670: `git pull --rebase origin other` records the onto commit in the HEAD reflog, not a name. FETCH_HEAD
  // names the fetched branch. That branch must win over the upstream branch at the same commit.
  @Test
  fun `test rebase onto a pulled remote branch shows it over the upstream branch at the same commit`(): Unit = with(context) {
    prepareIncomingConflict()
    git("push origin copy:other") // 'origin/other' and 'origin/master' point at the incoming commit
    git("pull --rebase origin other", true) // conflicts replaying 'local'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("origin/other")
  }

  // IJPL-263670: a fetch during `git pull --rebase` replaces FETCH_HEAD, and the reflog holds only the onto commit.
  // The upstream branch must then win over a local branch at the same commit.
  @Test
  fun `test rebase after a pull shows the upstream branch when a later fetch replaced FETCH_HEAD`(): Unit = with(context) {
    prepareIncomingConflict()
    git("pull --rebase", true) // conflicts replaying 'local'
    git("fetch origin") // HEAD is detached, so git marks each fetched branch as not-for-merge
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("origin/master")
  }

  // IJPL-263670: `git pull origin tag v1` records the tag with the URL, in MERGE_MSG for a merge and in FETCH_HEAD for
  // a rebase. A branch at the same commit must not replace it.
  @ParameterizedTest
  @ValueSource(strings = ["--no-rebase", "--rebase"])
  fun `test pulled tag name wins over a branch at the same commit`(pullMode: String): Unit = with(context) {
    prepareIncomingConflict()
    git("tag -a v1 -m v1 copy")
    git("push origin v1")
    git("pull $pullMode origin tag v1", true) // conflicts on 'master'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("v1")
  }

  // IJPL-263670: Update Project with the rebase update type runs `git rebase origin/master`, and git records
  // 'origin/master' in the HEAD reflog. A local branch at the same commit must not replace it.
  @Test
  fun `test rebase onto the upstream branch shows it over a local branch at the same commit`(): Unit = with(context) {
    prepareIncomingConflict()
    git("rebase origin/master", true) // conflicts replaying 'local'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("origin/master")
  }

  // IJPL-263670: `git rebase origin/other` records 'origin/other' in the HEAD reflog. The Pull dialog with Rebase runs it
  // for a branch other than the upstream. A local branch of the same commit must not replace it.
  @Test
  fun `test rebase onto a remote branch shows it over a local branch at the same commit`(): Unit = with(context) {
    prepareIncomingConflict()
    git("branch -m copy other")
    git("push origin other") // 'other' and 'origin/other' point at the incoming commit
    git("update-ref refs/remotes/origin/master HEAD~1") // the upstream branch points at another commit
    git("rebase origin/other", true) // conflicts replaying 'local'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("origin/other")
  }

  // IJPL-263670: `git rebase copy` records 'copy' in the HEAD reflog. The upstream branch at the same commit must not
  // replace it. The grep.patternType setting must not hide the reflog entry.
  @ParameterizedTest
  @ValueSource(strings = ["basic", "extended"])
  fun `test rebase onto a local branch shows it over the upstream branch at the same commit`(patternType: String): Unit = with(context) {
    prepareIncomingConflict()
    git("config grep.patternType $patternType")
    git("rebase copy", true) // conflicts replaying 'local'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("copy")
  }

  // IJPL-263670: "Interactively Rebase from Here" runs `git rebase -i <hash>`, and git records the hash in the HEAD reflog.
  // A hash names no ref, so the upstream branch at that commit must win over a local branch at the same commit.
  @Test
  fun `test interactive rebase onto a commit shows the upstream branch at that commit`(): Unit = with(context) {
    prepareIncomingConflict()
    val ontoHash = git("rev-parse copy")
    git("config sequence.editor :") // keeps the todo list as git writes it
    git("rebase -i $ontoHash", true) // conflicts replaying 'local'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("origin/master")
  }

  // IJPL-263670: `git rebase -` records '@{-1}' in the HEAD reflog. The previous branch must win over the upstream branch
  // at the same commit, and the label must not show '@{-1}'.
  @Test
  fun `test rebase onto the previous branch shows that branch over the upstream branch at the same commit`(): Unit = with(context) {
    prepareIncomingConflict()
    git("checkout copy")
    git("checkout master")
    git("rebase -", true) // conflicts replaying 'local'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("copy")
  }

  // IJPL-263670: `git rebase FETCH_HEAD` records 'FETCH_HEAD' in the HEAD reflog. The fetched branch must win over the upstream
  // branch at the same commit, as for `git merge FETCH_HEAD`.
  @Test
  fun `test rebase onto FETCH_HEAD shows the fetched branch over the upstream branch at the same commit`(): Unit = with(context) {
    prepareIncomingConflict()
    git("push origin copy:other") // 'origin/other' and 'origin/master' point at the incoming commit
    git("fetch origin other")
    git("rebase FETCH_HEAD", true) // conflicts replaying 'local'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("origin/other")
  }

  // IJPL-263670: `git pull --rebase` from a local upstream branch records the branch in FETCH_HEAD with the URL ".".
  // The local branch must win over a remote branch of the same name at the same commit.
  @Test
  fun `test rebase after a pull from a local upstream branch shows the local branch`(): Unit = with(context) {
    prepareIncomingConflict()
    git("push origin copy") // 'copy' and 'origin/copy' point at the incoming commit
    git("branch --set-upstream-to=copy")
    git("pull --rebase", true) // conflicts replaying 'local'
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("copy")
  }

  // IJPL-263670: an interactive rebase skips the first commits that need no change, so the HEAD reflog entry of the rebase
  // start points at a commit after the onto commit. The recorded onto branch must still win over the upstream branch.
  @Test
  fun `test interactive rebase that skips a commit shows the onto branch over the upstream branch`(): Unit = with(context) {
    prepareIncomingConflict()
    git("checkout -b feature copy")
    git("branch --set-upstream-to=origin/master") // 'copy' and 'origin/master' point at the onto commit
    file("a.txt").create("feature\n").addCommit("feature")
    git("checkout -b side copy")
    file("a.txt").create("side\n").addCommit("side")
    git("checkout feature")
    git("merge side", true) // conflicts on a.txt
    file("a.txt").write("merged\n")
    git("add a.txt")
    git("commit --no-edit")
    git("config sequence.editor :") // keeps the todo list as git writes it
    // git drops the merge commit, skips the first replayed commit and conflicts replaying the second one.
    git("rebase -i copy", true)
    repo.update()

    assertThat(getSingleMergeBranchName(listOf(repo))).isEqualTo("copy")
  }

  // IJPL-263670: `git rebase v1` records 'v1' in the HEAD reflog. The description must not call the onto tag a branch.
  @Test
  fun `test rebase description shows an onto tag without the word branch`(): Unit = with(context) {
    prepareIncomingConflict()
    git("tag v1 copy")
    git("rebase v1", true) // conflicts replaying 'local'
    repo.update()

    val description = GitDefaultMergeDialogCustomizer(project).getMultipleFileMergeDescription(listOf(repo.root))
    assertThat(StringUtil.stripHtml(description, false)).startsWith("Rebasing branch master onto v1, revision ")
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
