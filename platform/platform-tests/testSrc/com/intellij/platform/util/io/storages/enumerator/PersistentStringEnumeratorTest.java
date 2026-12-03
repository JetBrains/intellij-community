// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages.enumerator;

import com.intellij.util.indexing.impl.storage.DefaultIndexStorageLayoutProviderKt;
import com.intellij.util.io.DataOutputStream;
import com.intellij.util.io.EnumeratorStringDescriptor;
import com.intellij.util.io.PersistentStringEnumerator;
import com.intellij.util.io.StorageLockContext;
import com.intellij.util.io.StringEnumeratorTestBase;
import com.intellij.util.io.keyStorage.AppendableStorageBackedByResizableMappedFile;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;
import org.opentest4j.TestAbortedException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Just to compare 'classic' strict enumerator against non-strict
 */
@ParameterizedClass(name = "{0}")
@MethodSource("parameters")
public class PersistentStringEnumeratorTest extends StringEnumeratorTestBase<PersistentStringEnumerator> {

  public static Iterable<Object[]> parameters() {
    return List.of(
      new Object[]{"standard StorageLockContext",
        new StorageLockContext(/*useRWLock: */true, /*cacheChannels: */ true, /*disableAssertions: */ false)
      },
      new Object[]{"indexes (+WriteAheadLog?) StorageLockContext",
        DefaultIndexStorageLayoutProviderKt.newStorageLockContext()
      }
    );
  }

  private final StorageLockContext recentLockContext;

  @SuppressWarnings("unused")
  public PersistentStringEnumeratorTest(@NotNull String name,
                                        @NotNull StorageLockContext lockContext) {
    super(/*valuesToTestOn: */ 1_000_000);
    this.recentLockContext = lockContext;
  }

  @Override
  @Test
  public void nullValue_EnumeratedTo_NULL_ID() {
    throw new TestAbortedException("Not satisfied now -- need to investigate");
    //super.nullValue_EnumeratedTo_NULL_ID();
  }

  @Override
  @Test
  @Disabled
  public void runningMultiThreaded_valuesListedByForEach_alwaysKnownToTryEnumerate() {
    throw new TestAbortedException("Not satisfied now -- need to investigate");
  }

  @Override
  protected PersistentStringEnumerator openEnumeratorImpl(@NotNull Path storagePath) throws IOException {
    return new PersistentStringEnumerator(storagePath, recentLockContext);
  }

  @Test
  public void stringsAboutTheSizeOfAppendBuffer_AreStillEnumeratedCorrectly() throws Exception {
    int minSize = AppendableStorageBackedByResizableMappedFile.APPEND_BUFFER_SIZE - 10;
    int maxSize = AppendableStorageBackedByResizableMappedFile.APPEND_BUFFER_SIZE * 2;

    String[] largeStrings = generateUniqueValues(10_000, minSize, maxSize);

    //check serialized strings are indeed all >minSize
    for (String string : largeStrings) {
      ByteArrayOutputStream baos = new ByteArrayOutputStream();
      EnumeratorStringDescriptor.INSTANCE.save(new DataOutputStream(baos), string);
      assertTrue(baos.size() > minSize);
    }

    Int2ObjectMap<String> enumeratorSnapshot = new Int2ObjectOpenHashMap<>();
    for (String string : largeStrings) {
      int id = enumerator.enumerate(string);
      enumeratorSnapshot.put(id, string);
    }

    for (Int2ObjectMap.Entry<String> entry : enumeratorSnapshot.int2ObjectEntrySet()) {
      int id = entry.getIntKey();
      String value = entry.getValue();

      String actualValue = enumerator.valueOf(id);
      assertEquals(value, actualValue, "id = " + id);
    }

    for (Int2ObjectMap.Entry<String> entry : enumeratorSnapshot.int2ObjectEntrySet()) {
      int id = entry.getIntKey();
      String value = entry.getValue();

      assertEquals(id, enumerator.tryEnumerate(value));
    }
  }


  //RUBY-32416:

  @Test
  public void markCorrupted_IsNotDeadlocking_IfCalledWithStorage_Read_LockAcquired() {
    recentLockContext.lockRead();
    try {
      int readLockHoldsBefore = recentLockContext.readLockHolds();
      enumerator.markCorrupted();

      int readLockHoldsAfter = recentLockContext.readLockHolds();
      assertEquals(readLockHoldsBefore,
                   readLockHoldsAfter, "Number of storage.readLock acquisitions must not change");
    }
    finally {
      recentLockContext.unlockRead();
    }
  }

  @Test
  public void markCorrupted_IsNotDeadlocking_IfCalledWith_Few_Storage_Read_LocksAcquired() {
    recentLockContext.lockRead();
    try {
      recentLockContext.lockRead();
      try {
        recentLockContext.lockRead();
        try {
          int readLockHoldsBefore = recentLockContext.readLockHolds();
          enumerator.markCorrupted();

          int readLockHoldsAfter = recentLockContext.readLockHolds();
          assertEquals(readLockHoldsBefore,
                       readLockHoldsAfter, "Number of storage.readLock acquisitions must not change");
        }
        finally {
          recentLockContext.unlockRead();
        }
      }
      finally {
        recentLockContext.unlockRead();
      }
    }
    finally {
      recentLockContext.unlockRead();
    }
  }

  @Test
  public void markCorrupted_IsNotDeadlocking_IfCalledWithStorage_Write_LockAcquired() {
    recentLockContext.lockWrite();
    try {
      int readLockHoldsBefore = recentLockContext.readLockHolds();
      enumerator.markCorrupted();

      int readLockHoldsAfter = recentLockContext.readLockHolds();
      assertEquals(readLockHoldsBefore,
                   readLockHoldsAfter, "Number of storage.readLock acquisitions must not change");
    }
    finally {
      recentLockContext.unlockWrite();
    }
  }
}
