// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.merge

import git4idea.merge.RecordedRef.Branch
import git4idea.merge.RecordedRef.FetchedBranch
import git4idea.merge.RecordedRef.Tag
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class GitRecordedRefsTest {
  @Test
  fun `test merge message gives the merged branch`() {
    assertThat(parseMergeMessageRefs("Merge branch 'feature' into main\n\n# Conflicts:\n#\tc.txt\n"))
      .containsExactly(Branch("feature"))
  }

  @Test
  fun `test merge message gives a remote branch without the refs prefix`() {
    assertThat(parseMergeMessageRefs("Merge remote-tracking branch 'refs/remotes/origin/main'"))
      .containsExactly(Branch("origin/main"))
  }

  // git writes the refs of a repository in groups by kind, so the caller needs each ref to find the one of MERGE_HEAD.
  @Test
  fun `test merge message gives each ref of each kind`() {
    assertThat(parseMergeMessageRefs("Merge branches 'a' and 'b', remote-tracking branch 'origin/c', tags 'v1' and 'v2'"))
      .containsExactly(Branch("a"), Branch("b"), Branch("origin/c"), Tag("v1"), Tag("v2"))
  }

  // A commit names no ref, so the caller resolves it by the branches at the commit.
  @Test
  fun `test merge message of a merged commit gives no ref`() {
    assertThat(parseMergeMessageRefs("Merge commit '1a2b3c4' into feature")).isEmpty()
  }

  @Test
  fun `test merge message of a pull gives the fetched branch with the URL`() {
    assertThat(parseMergeMessageRefs("Merge branch 'main' of https://example.com/repo into feature"))
      .containsExactly(FetchedBranch("main", "https://example.com/repo"))
  }

  @Test
  fun `test merge message of a pull keeps a URL with a space and a quote`() {
    assertThat(parseMergeMessageRefs("Merge branch 'main' of /home/o'brien/first remote into feature"))
      .containsExactly(FetchedBranch("main", "/home/o'brien/first remote"))
  }

  @Test
  fun `test merge message of a pulled tag gives the tag`() {
    assertThat(parseMergeMessageRefs("Merge tag 'v1' of https://example.com/repo")).containsExactly(Tag("v1"))
  }

  // A remote branch of another repository has no ref in this repository.
  @Test
  fun `test merge message of a pulled remote branch gives no ref`() {
    assertThat(parseMergeMessageRefs("Merge remote-tracking branch 'origin/main' of https://example.com/repo")).isEmpty()
  }

  // The first repository holds the commit of MERGE_HEAD.
  @Test
  fun `test merge message of several repositories gives the refs of the first repository`() {
    assertThat(parseMergeMessageRefs("Merge branch 'a' of https://example.com/one; branch 'b' of https://example.com/two"))
      .containsExactly(FetchedBranch("a", "https://example.com/one"))
  }

  @Test
  fun `test merge message that the user wrote gives no ref`() {
    assertThat(parseMergeMessageRefs("Fix the build")).isEmpty()
  }

  @Test
  fun `test FETCH_HEAD gives the refs for the next merge only`() {
    val fetchHead = "1a2b3c4d\t\tbranch 'main' of https://example.com/repo\n" +
                    "5e6f7a8b\tnot-for-merge\tbranch 'other' of https://example.com/repo"
    assertThat(parseFetchHeadRefs(fetchHead)).containsExactly(FetchedBranch("main", "https://example.com/repo"))
  }

  // git writes the URL "." for a pull from a local upstream branch.
  @Test
  fun `test FETCH_HEAD of a local upstream branch gives the local branch`() {
    assertThat(parseFetchHeadRefs("1a2b3c4d\t\tbranch 'master' of .")).containsExactly(Branch("master"))
  }

  @Test
  fun `test FETCH_HEAD of a tag gives the tag`() {
    assertThat(parseFetchHeadRefs("1a2b3c4d\t\ttag 'v1' of https://example.com/repo")).containsExactly(Tag("v1"))
  }

  // git writes no kind for a fetched commit or another ref.
  @Test
  fun `test FETCH_HEAD of a commit gives no ref`() {
    assertThat(parseFetchHeadRefs("1a2b3c4d\t\t'1a2b3c4d' of https://example.com/repo")).isEmpty()
  }

  // git writes only the URL for the HEAD of a remote.
  @Test
  fun `test FETCH_HEAD of a remote HEAD gives no ref`() {
    assertThat(parseFetchHeadRefs("1a2b3c4d\t\thttps://example.com/repo")).isEmpty()
  }

  @Test
  fun `test fetch URL has no user info, trailing slashes and git suffix`() {
    assertThat(getFetchUrl("https://user:secret@example.com/org/repo.git")).isEqualTo("https://example.com/org/repo")
    assertThat(getFetchUrl("ssh://git@example.com/org/repo.git/")).isEqualTo("ssh://example.com/org/repo")
    assertThat(getFetchUrl("git@example.com:org/repo.git")).isEqualTo("example.com:org/repo")
  }

  // git keeps a local path and an "@" after the first slash as they are.
  @Test
  fun `test fetch URL keeps an at sign that is not user info`() {
    assertThat(getFetchUrl("C:\\me@corp\\repo.git")).isEqualTo("C:\\me@corp\\repo")
    assertThat(getFetchUrl("/home/me@corp/repo")).isEqualTo("/home/me@corp/repo")
    assertThat(getFetchUrl("https://example.com/me@corp/repo")).isEqualTo("https://example.com/me@corp/repo")
  }
}
