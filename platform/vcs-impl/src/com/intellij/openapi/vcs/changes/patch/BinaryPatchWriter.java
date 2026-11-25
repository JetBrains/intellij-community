// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.diff.impl.patch.BinaryEncoder;
import com.intellij.openapi.diff.impl.patch.BinaryFilePatch;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.util.ArrayUtilRt;
import com.intellij.vcsUtil.VcsUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Path;
import java.util.List;

import static com.intellij.openapi.vcs.changes.patch.BlobIndexUtil.NOT_COMMITTED_HASH;
import static com.intellij.openapi.vcs.changes.patch.GitPatchWriter.getIndexHeader;
import static com.intellij.openapi.vcs.changes.patch.GitPatchWriter.writeGitHeader;

@ApiStatus.Internal
public final class BinaryPatchWriter {
  private static final Logger LOG = Logger.getInstance(BinaryFilePatch.class);

  private static final @NonNls String GIT_BINARY_HEADER = "GIT binary patch";
  private static final @NonNls String LITERAL_HEADER = "literal %s";

  public static void writeBinaries(@NotNull Project project,
                                   @Nullable Path basePath,
                                   @NotNull List<BinaryFilePatch> patches,
                                   @NotNull Writer writer) throws IOException {
    String lineSeparator = "\n"; //use it for git headers&binary content, otherwise git won't parse&apply it properly
    for (BinaryFilePatch filePatch : patches) {
      writeGitHeader(writer, basePath, filePatch, lineSeparator);
      FilePath file = getFilePath(basePath, filePatch);
      byte[] afterContent = filePatch.getAfterContent();
      writer.write(getIndexHeader(calculateHash(project, file, filePatch.getBeforeContent()),
                                  calculateHash(project, file, afterContent)));
      writer.write(lineSeparator);
      writer.write(GIT_BINARY_HEADER);
      writer.write(lineSeparator);
      writer.write(String.format(LITERAL_HEADER, afterContent == null ? 0 : afterContent.length));
      writer.write(lineSeparator);
      try {
        BinaryEncoder.encode(new ByteArrayInputStream(afterContent != null ? afterContent : ArrayUtilRt.EMPTY_BYTE_ARRAY), writer);
      }
      catch (BinaryEncoder.BinaryPatchException e) {
        String afterFile = basePath == null ? filePatch.getAfterName() : basePath.resolve(filePatch.getAfterName()).toString();
        LOG.error("Can't write patch for binary file: " + afterFile, e);
      }
      writer.write(lineSeparator);
    }
  }

  private static @NotNull String calculateHash(@NotNull Project project, @Nullable FilePath file, byte @Nullable [] content) {
    if (file != null) {
      String hash = PatchHashCalculator.calculateHashIfAny(project, file, content);
      if (hash != null) return hash;
    }
    return getSha1ForContent(content);
  }

  private static @Nullable FilePath getFilePath(@Nullable Path basePath, @NotNull BinaryFilePatch patch) {
    String name = patch.isNewFile() ? patch.getAfterName() : patch.getBeforeName();
    if (name == null) return null;
    Path path = Path.of(name);
    if (!path.isAbsolute()) {
      if (basePath == null) return null;
      path = basePath.resolve(path);
    }
    return VcsUtil.getFilePath(path, false);
  }

  private static @NotNull String getSha1ForContent(byte @Nullable [] content) {
    return content != null ? BlobIndexUtil.getSha1(content) : NOT_COMMITTED_HASH;
  }
}
