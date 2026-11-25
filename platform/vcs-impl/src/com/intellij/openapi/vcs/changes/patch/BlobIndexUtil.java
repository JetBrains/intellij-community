// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch;

import com.google.common.io.Files;
import com.intellij.openapi.util.Couple;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangesUtil;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.util.io.DigestUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public final class BlobIndexUtil {

  public static final String NOT_COMMITTED_HASH = StringUtil.repeat("0", 40);


  public static @NotNull String getSha1(@NotNull File file) throws IOException {
    return getSha1(Files.toByteArray(file));
  }

  /**
   * Generate sha1 for file content using git-like algorithm
   */
  public static @NotNull String getSha1(byte @NotNull [] bytes) {
    return getBlobHash(bytes, DigestUtil.sha1());
  }

  /**
   * Returns the hash of a Git blob with the given content. The {@code digest} sets the hash function.
   */
  @ApiStatus.Internal
  public static @NotNull String getBlobHash(byte @NotNull [] bytes, @NotNull MessageDigest digest) {
    String prefix = "blob " + bytes.length + '\u0000'; //NON-NLS
    digest.update(prefix.getBytes(StandardCharsets.UTF_8));
    digest.update(bytes);
    return DigestUtil.digestToHash(digest);
  }

  public static @NotNull Couple<String> getBeforeAfterSha1(@NotNull Change change) throws VcsException {
    ContentRevision beforeRevision = change.getBeforeRevision();
    ContentRevision afterRevision = change.getAfterRevision();

    String before = beforeRevision == null ? NOT_COMMITTED_HASH : getSha1(getContentBytes(beforeRevision));
    String after = afterRevision == null ? NOT_COMMITTED_HASH : getSha1(getContentBytes(afterRevision));
    return new Couple<>(before, after);
  }

  private static byte @NotNull [] getContentBytes(@NotNull ContentRevision revision) throws VcsException {
    return ChangesUtil.loadContentRevision(revision);
  }
}
