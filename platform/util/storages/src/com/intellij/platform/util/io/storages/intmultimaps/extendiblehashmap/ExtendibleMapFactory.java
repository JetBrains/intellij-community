// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages.intmultimaps.extendiblehashmap;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.platform.util.io.storages.StorageFactory;
import com.intellij.platform.util.io.storages.mmapped.MMappedFileStorageFactory;
import com.intellij.util.io.CorruptedException;
import com.intellij.util.io.IOUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.intellij.platform.util.io.storages.intmultimaps.extendiblehashmap.ExtendibleMapFactory.NotClosedProperlyAction.DROP_AND_CREATE_EMPTY_MAP;
import static com.intellij.platform.util.io.storages.intmultimaps.extendiblehashmap.ExtendibleMapFactory.NotClosedProperlyAction.IGNORE_AND_HOPE_FOR_THE_BEST;
import static java.nio.file.StandardOpenOption.READ;

@ApiStatus.Internal
public class ExtendibleMapFactory implements StorageFactory<ExtendibleHashMap> {
  private static final Logger LOG = Logger.getInstance(ExtendibleMapFactory.class);

  private final int pageSize;
  private final int segmentSize;
  private final NotClosedProperlyAction notClosedProperlyAction;
  private final boolean eagerlyCheckFileCompatibility;
  /**
   * If eager check finds file is incompatible:
   * true: just clean/delete it and open empty storage on top of empty file
   * false: throw an IOException
   */
  private final boolean cleanFileIfIncompatible;

  /** Base {@link MMappedFileStorageFactory}: this factory then overrides only the params it needs (e.g. page size) */
  private final @NotNull MMappedFileStorageFactory mmappedStorageDefaults;


  private ExtendibleMapFactory(int pageSize,
                               int segmentSize,
                               @NotNull NotClosedProperlyAction notClosedProperlyAction,
                               boolean eagerlyCheckFileCompatibility,
                               boolean cleanFileIfIncompatible,
                               @NotNull MMappedFileStorageFactory mmappedStorageDefaults) {
    if (Integer.bitCount(segmentSize) != 1) {
      throw new IllegalArgumentException("segmentSize(=" + segmentSize + ") must be power of 2");
    }
    if (segmentSize > pageSize) {
      throw new IllegalArgumentException("segmentSize(=" + segmentSize + ") must be <= pageSize(=" + pageSize + ")");
    }
    if ((pageSize % segmentSize) != 0) {
      throw new IllegalArgumentException("segmentSize(=" + segmentSize + ") must align with pageSize(=" + pageSize + ")");
    }
    this.pageSize = pageSize;
    this.segmentSize = segmentSize;
    this.notClosedProperlyAction = notClosedProperlyAction;
    this.eagerlyCheckFileCompatibility = eagerlyCheckFileCompatibility;
    this.cleanFileIfIncompatible = cleanFileIfIncompatible;
    this.mmappedStorageDefaults = mmappedStorageDefaults;
  }

  public static ExtendibleMapFactory mediumSize() {
    //approx. 32M (key,value) pairs
    return new ExtendibleMapFactory(
      ExtendibleHashMap.DEFAULT_STORAGE_PAGE_SIZE,
      ExtendibleHashMap.DEFAULT_SEGMENT_SIZE,
      IGNORE_AND_HOPE_FOR_THE_BEST,
      /*eagerlyCheckFileCompatibility: */ true,
      /*cleanFileIfIncompatible:       */ false,
      MMappedFileStorageFactory.withDefaults()
    );
  }

  public static ExtendibleMapFactory largeSize() {
    //approx. 128M (key,value) pairs
    int segmentSize = ExtendibleHashMap.DEFAULT_SEGMENT_SIZE * 2;
    int pageSize = segmentSize * ExtendibleHashMap.DEFAULT_SEGMENTS_PER_PAGE;
    return new ExtendibleMapFactory(
      pageSize,
      segmentSize,
      IGNORE_AND_HOPE_FOR_THE_BEST,
      /*eagerlyCheckFileCompatibility: */ true,
      /*cleanFileIfIncompatible:       */ false,
      MMappedFileStorageFactory.withDefaults()
    );
  }

  public ExtendibleMapFactory pageSize(int pageSize) {
    return new ExtendibleMapFactory(pageSize, segmentSize, notClosedProperlyAction, eagerlyCheckFileCompatibility, cleanFileIfIncompatible,
                                    mmappedStorageDefaults);
  }

  public ExtendibleMapFactory segmentSize(int segmentSize) {
    return new ExtendibleMapFactory(pageSize, segmentSize, notClosedProperlyAction, eagerlyCheckFileCompatibility, cleanFileIfIncompatible,
                                    mmappedStorageDefaults);
  }

  public ExtendibleMapFactory ifNotClosedProperly(@NotNull NotClosedProperlyAction action) {
    return new ExtendibleMapFactory(pageSize, segmentSize, action, eagerlyCheckFileCompatibility, cleanFileIfIncompatible,
                                    mmappedStorageDefaults);
  }

  public ExtendibleMapFactory cleanIfFileIncompatible() {
    return new ExtendibleMapFactory(
      pageSize, segmentSize, notClosedProperlyAction,
      /*eagerlyCheckFileCompatibility: */true, /*cleanFileIfIncompatible: */true,
      mmappedStorageDefaults
    );
  }

  public ExtendibleMapFactory failIfFileIncompatible() {
    return new ExtendibleMapFactory(
      pageSize, segmentSize, notClosedProperlyAction,
      /*eagerlyCheckFileCompatibility: */true, /*cleanFileIfIncompatible: */false,
      mmappedStorageDefaults
    );
  }

  /// Sets the base [MMappedFileStorageFactory] for the underlying storage (e.g., to configure its page region allocator).
  /// This factory then overrides only the params it needs (e.g. page size)
  public ExtendibleMapFactory mmappedStorageDefaults(@NotNull MMappedFileStorageFactory mmappedStorageDefaults) {
    return new ExtendibleMapFactory(pageSize, segmentSize, notClosedProperlyAction, eagerlyCheckFileCompatibility, cleanFileIfIncompatible,
                                    mmappedStorageDefaults);
  }


  @Override
  public @NotNull ExtendibleHashMap open(@NotNull Path storagePath) throws IOException {
    if (eagerlyCheckFileCompatibility) {
      //Check the crucial file params (file type, impl version, segment size...) _before_ open mmapped storage
      // over it. It could be troubling to unmap & delete file already mapped into memory (especially on Windows),
      // so it pays off to check crucial file parameters eagerly, before the mapping, and either fail or clean
      // the file while it is not mapped yet:
      long size = Files.exists(storagePath) ? Files.size(storagePath) : 0L;
      if (size > 0) {
        checkCrucialFileHeaderParamsEagerly(storagePath);
      }
    }

    MMappedFileStorageFactory mappedStorageFactory = mmappedStorageDefaults
      .pageSize(pageSize);
    try {
      return mappedStorageFactory.wrapStorageSafely(
        storagePath,
        mappedStorage -> {
          ExtendibleHashMap map = new ExtendibleHashMap(
            new ExtendibleHashMapStorageOverMMappedFile(mappedStorage, ExtendibleHashMap.REQUIRED_HEADER_SIZE, segmentSize)
          );
          if (!map.wasProperlyClosed()
              && notClosedProperlyAction != IGNORE_AND_HOPE_FOR_THE_BEST) {
            throw new CorruptedException(
              "Storage [" + storagePath + "] was not closed properly, can't be trusted -- could be corrupted");
          }
          return map;
        }
      );
    }
    catch (CorruptedException e) {
      if (notClosedProperlyAction == DROP_AND_CREATE_EMPTY_MAP) {
        LOG.info("[" + storagePath + "]: map is not closed properly, factory strategy[" + notClosedProperlyAction + "]" +
                 " -> trying to drop & re-create map from 0");

        NioFiles.deleteRecursively(storagePath);

        return mappedStorageFactory.wrapStorageSafely(
          storagePath,
          mappedStorage -> new ExtendibleHashMap(
            new ExtendibleHashMapStorageOverMMappedFile(mappedStorage, ExtendibleHashMap.REQUIRED_HEADER_SIZE, segmentSize)
          )
        );
      }
      else {//if (notClosedProperlyAction == FAIL)
        throw e;
      }
    }
  }

  private void checkCrucialFileHeaderParamsEagerly(@NotNull Path storagePath) throws IOException {
    try (var arena = Arena.ofConfined();
         var channel = FileChannel.open(storagePath, READ)) {
      var headerSegment = arena.allocate(ExtendibleHashMap.HeaderLayout.STATIC_HEADER_SIZE, Integer.BYTES);
      var headerBuffer = headerSegment.asByteBuffer();
      try {
        int actuallyRead = channel.read(headerBuffer);
        if (actuallyRead != ExtendibleHashMap.HeaderLayout.STATIC_HEADER_SIZE) {
          throw new CorruptedException(
            "[" + storagePath + "]: file is not empty, but < HEADER_SIZE(=" + ExtendibleHashMap.HeaderLayout.STATIC_HEADER_SIZE + ")"
          );
        }

        int magicWord = ExtendibleHashMap.HeaderLayout.magicWord(headerSegment);
        if (magicWord != ExtendibleHashMap.MAGIC_WORD) {
          throw new IOException(
            "[" + storagePath + "] is of incorrect type: " +
            ".magicWord(=" + magicWord + ", '" + IOUtil.magicWordToASCII(magicWord) + "') " +
            "!= " + ExtendibleHashMap.MAGIC_WORD + " expected"
          );
        }

        int implVersion = ExtendibleHashMap.HeaderLayout.version(headerSegment);
        if (implVersion != ExtendibleHashMap.IMPLEMENTATION_VERSION) {
          throw new IOException(
            "[" + storagePath + "]: version(=" + implVersion + ") " +
            "!= current impl version(=" + ExtendibleHashMap.IMPLEMENTATION_VERSION + ")"
          );
        }

        int segmentSize = ExtendibleHashMap.HeaderLayout.segmentSize(headerSegment);
        if (segmentSize != this.segmentSize) {
          throw new IOException(
            "[" + storagePath + "]: segmentSize(=" + this.segmentSize + ") != segmentSize(=" + segmentSize + ")" +
            " storage was initialized with"
          );
        }
      }
      catch (IOException ex) {
        if (cleanFileIfIncompatible) {
          LOG.info("[" + storagePath + "] is incompatible with current format " +
                   "-> delete it, and pretend never seen it incompatible " +
                   "(incompatibility: " + ex.getMessage() + ")"
          );
          NioFiles.deleteRecursively(storagePath);
        }
        else {
          throw ex;
        }
      }

      byte fileStatus = ExtendibleHashMap.HeaderLayout.fileStatus(headerSegment);
      boolean wasProperlyClosed = (fileStatus == ExtendibleHashMap.HeaderLayout.FILE_STATUS_PROPERLY_CLOSED);
      if (!wasProperlyClosed) {
        switch (notClosedProperlyAction) {
          case FAIL_SPECTACULARLY -> throw new CorruptedException(
            "Storage [" + storagePath + "] was not closed properly, can't be trusted -- could be corrupted"
          );
          case DROP_AND_CREATE_EMPTY_MAP -> {
            LOG.info("[" + storagePath + "] was not closed properly, can't be trusted -> delete it, and re-create from 0");
            NioFiles.deleteRecursively(storagePath);
          }
          case IGNORE_AND_HOPE_FOR_THE_BEST -> {
            //nothing
          }
        }
      }
    }
  }

  public enum NotClosedProperlyAction {
    /** Ignore possible inconsistencies -- allow clients to deal with them. Map will have .wasClosedProperly=false */
    IGNORE_AND_HOPE_FOR_THE_BEST,
    /** Throw {@link com.intellij.util.io.CorruptionException} */
    FAIL_SPECTACULARLY,
    /** Drop all the map content, return an empty map. Empty map will have .wasClosedProperly=true (by definition) */
    DROP_AND_CREATE_EMPTY_MAP
  }
}
