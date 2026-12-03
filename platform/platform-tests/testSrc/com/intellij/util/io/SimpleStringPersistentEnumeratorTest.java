// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.io;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.opentest4j.TestAbortedException;

import java.io.IOException;
import java.nio.file.Path;

import static com.intellij.util.io.DataEnumerator.NULL_ID;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class SimpleStringPersistentEnumeratorTest extends StringEnumeratorTestBase<SimpleStringPersistentEnumerator> {

  public SimpleStringPersistentEnumeratorTest() {
    super(/*valuesToTest: */ 1_000);
  }


  @Override
  @Test
  @Disabled
  public void runningMultiThreaded_valuesListedByForEach_alwaysKnownToTryEnumerate() throws Exception {
    throw new TestAbortedException("SimpleStringEnumerator doesn't satisfy the property (see comments in .forEach)");
  }

  @Override
  @Test
  public void nullValue_EnumeratedTo_NULL_ID() throws IOException {
    throw new TestAbortedException("Not satisfied now -- need to investigate why");
  }

  //TODO RC: move the test up, to StringEnumeratorTestBase (but: currently not all enumerators satisfy!)
  @Test
  public void ifEnumeratorIsAutoCloseable_itsMethodMustFailAfterCloseCalled() throws Exception {
    //assumeTrue(enumerator instanceof AutoCloseable);

    ((AutoCloseable)enumerator).close();

    assertThrows(Throwable.class,
                 () -> enumerator.enumerate("anything"),
                 ".enumerate() must fail since enumerator is already .close()-ed"
    );
    assertThrows(Throwable.class,
                 () -> enumerator.tryEnumerate("anything"),
                 ".tryEnumerate() must fail since enumerator is already .close()-ed"
    );
    assertThrows(Throwable.class,
                 () -> enumerator.valueOf(NULL_ID),
                 ".valueOf() must fail since enumerator is already .close()-ed"
    );
  }

  @Override
  protected SimpleStringPersistentEnumerator openEnumeratorImpl(@NotNull Path storagePath) throws IOException {
    return new SimpleStringPersistentEnumerator(storageFile);
  }
}
