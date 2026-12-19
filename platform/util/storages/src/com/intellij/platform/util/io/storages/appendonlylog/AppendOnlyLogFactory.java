// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages.appendonlylog;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.platform.util.io.storages.StorageFactory;
import com.intellij.platform.util.io.storages.mmapped.MMappedFileStorage;
import com.intellij.platform.util.io.storages.mmapped.MMappedFileStorageFactory;
import com.intellij.util.io.CorruptedException;
import com.intellij.util.io.VersionUpdatedException;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.intellij.util.io.IOUtil.MiB;
import static java.nio.file.StandardOpenOption.READ;

/**
 * Configurable factory for {@link AppendOnlyLogOverMMappedFile}.
 * All major params and initialization conditions, such as dataFormatVersion check, recovery -- are configurable
 */
@ApiStatus.Internal
public class AppendOnlyLogFactory implements StorageFactory<AppendOnlyLogOverMMappedFile> {
  private static final Logger LOG = Logger.getInstance(AppendOnlyLogFactory.class);

  public static final int DEFAULT_PAGE_SIZE = 4 * MiB;


  private final int magicWord;
  private final int pageSize;
  private final boolean fsyncOnFlush;
  /** fsync the 'opened' status on open, see {@link AppendOnlyLogOverMMappedFile} ctor */
  private final boolean fsyncOnOpen;

  private final int expectedDataVersion;
  private final boolean ensureDataVersion;

  /** Fail if recovery was needed */
  private final boolean failInsteadOfRecovery;

  private final boolean eagerlyCheckFileCompatibility;
  /**
   * If eager check finds file is incompatible (magic-word, impl version, page size):
   * true: just clean/delete it and open empty storage on top of empty file
   * false: throw an IOException
   * Beware: data version check is now separated
   */
  private final boolean cleanFileIfIncompatible;

  /** Base {@link MMappedFileStorageFactory}: this factory then overrides only the params it needs */
  private final @NotNull MMappedFileStorageFactory mmappedStorageDefaults;


  private AppendOnlyLogFactory(int magicWord,
                               int pageSize,
                               boolean fsyncOnFlush,
                               boolean fsyncOnOpen,
                               boolean ensureDataVersion,
                               int expectedDataVersion,
                               boolean failInsteadOfRecovery,
                               boolean eagerlyCheckFileCompatibility,
                               boolean cleanFileIfIncompatible,
                               @NotNull MMappedFileStorageFactory mmappedStorageDefaults) {
    this.pageSize = pageSize;
    this.magicWord = magicWord;
    this.fsyncOnFlush = fsyncOnFlush;
    this.fsyncOnOpen = fsyncOnOpen;
    this.expectedDataVersion = expectedDataVersion;
    this.ensureDataVersion = ensureDataVersion;
    this.eagerlyCheckFileCompatibility = eagerlyCheckFileCompatibility;
    this.failInsteadOfRecovery = failInsteadOfRecovery;
    this.cleanFileIfIncompatible = cleanFileIfIncompatible;
    this.mmappedStorageDefaults = mmappedStorageDefaults;
  }

  public static AppendOnlyLogFactory withDefaults() {
    return new AppendOnlyLogFactory(
      AppendOnlyLogOverMMappedFile.DEFAULT_MAGIC_WORD, DEFAULT_PAGE_SIZE,
      MMappedFileStorage.FSYNC_ON_FLUSH_BY_DEFAULT,
      /* fsyncOnOpen:               */ true,
      /* ensureDataVersion:         */ false, 0,
      /* failInsteadOfRecovery:     */ false,
      /* eagerlyCheckCompatibility: */ true,
      /* cleanIncompatibleFiles:    */ false,
      MMappedFileStorageFactory.withDefaults()
    );
  }

  public AppendOnlyLogFactory pageSize(int pageSize) {
    return new AppendOnlyLogFactory(
      magicWord, pageSize,
      fsyncOnFlush, fsyncOnOpen,
      ensureDataVersion, expectedDataVersion,
      failInsteadOfRecovery, eagerlyCheckFileCompatibility, cleanFileIfIncompatible,
      mmappedStorageDefaults
    );
  }

  public AppendOnlyLogFactory fsyncOnFlush(boolean newFsyncOnFlush) {
    return new AppendOnlyLogFactory(
      magicWord, pageSize, newFsyncOnFlush, fsyncOnOpen,
      ensureDataVersion, expectedDataVersion,
      failInsteadOfRecovery, eagerlyCheckFileCompatibility, cleanFileIfIncompatible,
      mmappedStorageDefaults
    );
  }

  /** @see AppendOnlyLogOverMMappedFile#AppendOnlyLogOverMMappedFile(MMappedFileStorage, int, boolean) */
  public AppendOnlyLogFactory fsyncOnOpen(boolean newFsyncOnOpen) {
    return new AppendOnlyLogFactory(
      magicWord, pageSize, fsyncOnFlush, newFsyncOnOpen,
      ensureDataVersion, expectedDataVersion,
      failInsteadOfRecovery, eagerlyCheckFileCompatibility, cleanFileIfIncompatible,
      mmappedStorageDefaults
    );
  }

  /** Uses a caller-owned file marker so the log can be part of another file format. */
  public AppendOnlyLogFactory magicWord(int magicWord) {
    return new AppendOnlyLogFactory(
      magicWord, pageSize,
      fsyncOnFlush, fsyncOnOpen,
      ensureDataVersion, expectedDataVersion,
      failInsteadOfRecovery, eagerlyCheckFileCompatibility, cleanFileIfIncompatible,
      mmappedStorageDefaults
    );
  }

  public AppendOnlyLogFactory failIfDataFormatVersionNotMatch(int expectedDataVersion) {
    return new AppendOnlyLogFactory(
      magicWord, pageSize,
      fsyncOnFlush, fsyncOnOpen,
      /*ensureDataVersion: */ true, expectedDataVersion,
      failInsteadOfRecovery, eagerlyCheckFileCompatibility, cleanFileIfIncompatible,
      mmappedStorageDefaults
    );
  }

  public AppendOnlyLogFactory ignoreDataFormatVersion() {
    return new AppendOnlyLogFactory(
      magicWord, pageSize,
      fsyncOnFlush, fsyncOnOpen,
      /*ensureDataVersion: */ false, /*expectedDataVersion: */ 0,
      failInsteadOfRecovery, eagerlyCheckFileCompatibility, cleanFileIfIncompatible,
      mmappedStorageDefaults
    );
  }

  /** Fail if recovery was needed */
  public AppendOnlyLogFactory dontRecoverFailInstead() {
    return new AppendOnlyLogFactory(
      magicWord, pageSize, fsyncOnFlush, fsyncOnOpen, ensureDataVersion, expectedDataVersion,
      /* dontRecoverFailInstead: */ true,
      eagerlyCheckFileCompatibility,
      cleanFileIfIncompatible,
      mmappedStorageDefaults
    );
  }

  public AppendOnlyLogFactory checkIfFileCompatibleEagerly(boolean eagerlyCheckCompatibility) {
    return new AppendOnlyLogFactory(
      magicWord, pageSize, fsyncOnFlush, fsyncOnOpen, ensureDataVersion, expectedDataVersion, failInsteadOfRecovery, eagerlyCheckCompatibility,
      cleanFileIfIncompatible,
      mmappedStorageDefaults
    );
  }

  public AppendOnlyLogFactory cleanIfFileIncompatible() {
    return new AppendOnlyLogFactory(
      magicWord, pageSize, fsyncOnFlush, fsyncOnOpen, ensureDataVersion, expectedDataVersion, failInsteadOfRecovery,
      /* eagerlyCheckFileCompatibility: */ true,
      /* cleanFileIfIncompatible:       */ true,
      mmappedStorageDefaults
    );
  }

  public AppendOnlyLogFactory failIfFileIncompatible() {
    return new AppendOnlyLogFactory(
      magicWord, pageSize, fsyncOnFlush, fsyncOnOpen, ensureDataVersion, expectedDataVersion, failInsteadOfRecovery,
      /* eagerlyCheckFileCompatibility: */ true,
      /* cleanFileIfIncompatible:       */ false,
      mmappedStorageDefaults
    );
  }


  /// Sets the base [MMappedFileStorageFactory] for the underlying storage (e.g., to configure its page region allocator).
  /// This factory then overrides only the params it needs (e.g. page size, fsync).
  public AppendOnlyLogFactory mmappedStorageDefaults(@NotNull MMappedFileStorageFactory mmappedStorageDefaults) {
    return new AppendOnlyLogFactory(
      magicWord, pageSize, fsyncOnFlush, fsyncOnOpen, ensureDataVersion, expectedDataVersion,
      failInsteadOfRecovery, eagerlyCheckFileCompatibility, cleanFileIfIncompatible,
      mmappedStorageDefaults
    );
  }


  @Override
  public @NotNull AppendOnlyLogOverMMappedFile open(@NotNull Path storagePath) throws IOException {
    if (eagerlyCheckFileCompatibility) {
      //Check the crucial file params (file type, impl version, page size...) _before_ open mmapped storage over it.
      // It could be troubling to unmap & delete file already mapped into memory (especially on Windows), so it
      // pays off to check crucial file parameters eagerly, before the mapping, and either fail or clean the file
      // while it is not mapped yet:
      long size = Files.exists(storagePath) ? Files.size(storagePath) : 0L;
      if (size > 0) {
        try (var arena = Arena.ofConfined();
             FileChannel channel = FileChannel.open(storagePath, READ)) {
          var headerSegment = arena.allocate(AppendOnlyLogOverMMappedFile.HeaderLayout.LAYOUT);
          int actuallyRead = channel.read(headerSegment.asByteBuffer());
          if (actuallyRead != AppendOnlyLogOverMMappedFile.HeaderLayout.HEADER_SIZE) {
            throw new CorruptedException("[" + storagePath + "]: file is not empty, but < HEADER_SIZE(=" + AppendOnlyLogOverMMappedFile.HeaderLayout.HEADER_SIZE + ")");
          }
          AppendOnlyLogOverMMappedFile.checkFileParamsCompatible(storagePath, headerSegment, pageSize, magicWord);
          //TODO RC: maybe .expectedDataVersion check also better be here?
        }
        catch (IOException ex) {
          if (cleanFileIfIncompatible) {
            LOG.warn("[" + storagePath + "] is incompatible with current format " +
                     "-> delete it, and pretend never seen it incompatible " +
                     "(incompatibility: " + ex.getMessage() + ")"
            );
            NioFiles.deleteRecursively(storagePath);
          }
          else {
            throw ex;
          }
        }
      }
    }

    MMappedFileStorageFactory mappedFileStorageFactory = mmappedStorageDefaults
      .pageSize(pageSize)
      .fsyncOnFlush(fsyncOnFlush);
    return mappedFileStorageFactory.wrapStorageSafely(
      storagePath,
      storage -> {
        AppendOnlyLogOverMMappedFile appendOnlyLog = new AppendOnlyLogOverMMappedFile(storage, magicWord, fsyncOnOpen);

        if (failInsteadOfRecovery) {
          if (appendOnlyLog.wasRecoveryNeeded()) {
            throw new CorruptedException("[" + storagePath.toAbsolutePath() + "] wasn't properly closed, " +
                                         "and recovery is prohibited -> fail");
          }
        }

        if (ensureDataVersion) {
          int dataFormatVersion = appendOnlyLog.getDataVersion();
          if (dataFormatVersion == 0 && appendOnlyLog.isEmpty()) {
            appendOnlyLog.setDataVersion(expectedDataVersion);
          }
          else if (dataFormatVersion != expectedDataVersion) {
            // TODO RC: Replace VersionUpdatedException with UnsupportedFormatException.
            //          First, check whether callers rely on CorruptedException.
            throw new VersionUpdatedException(storagePath, expectedDataVersion, dataFormatVersion);
          }
        }

        return appendOnlyLog;
      }
    );
  }

  @Override
  public String toString() {
    return "AppendOnlyLogFactory{" +
           "magicWord=" + magicWord +
           ", pageSize=" + pageSize +
           ", fsyncOnFlush=" + fsyncOnFlush +
           ", fsyncOnOpen=" + fsyncOnOpen +
           (ensureDataVersion ? ", ensure data version: " + expectedDataVersion : "") +
           ", failInsteadOfRecovery=" + failInsteadOfRecovery +
           ", eagerlyCheckFileCompatibility=" + eagerlyCheckFileCompatibility +
           ", cleanFileIfIncompatible=" + cleanFileIfIncompatible +
           '}';
  }
}
