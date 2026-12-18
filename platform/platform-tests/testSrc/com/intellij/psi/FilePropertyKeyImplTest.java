// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi;

import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileWithId;
import com.intellij.openapi.vfs.newvfs.FileAttribute;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import static com.intellij.testFramework.ProjectModelTestUtil.newVirtualFile;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.vfsDeletedTempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
@ParameterizedClass(name = "{0}")
@MethodSource("samples")
public class FilePropertyKeyImplTest<T> {
  private final TestFixture<Path> tempDirFixture = vfsDeletedTempPathFixture();

  private enum TestEnum {
    ONE, TWO
  }

  private static final FilePropertyKey<String> STRING_KEY =
    FilePropertyKeyImpl.createPersistentStringKey("test_string_attr", new FileAttribute("string_key", 1, true));
  private static final FilePropertyKey<Integer> INT_KEY =
    FilePropertyKeyImpl.createPersistentIntKey("test_int_attr", "test_int_attr", 1);

  private static final FilePropertyKey<TestEnum> ENUM_KEY =
    FilePropertyKeyImpl.createPersistentEnumKey("test_enum_attr", "test_enum_attr", 1, TestEnum.class);

  @Parameter(0)
  public FilePropertyKey<T> key;
  @Parameter(1)
  public T sample1;
  @Parameter(2)
  public T sample2;

  private Key<?> memKey;

  @BeforeEach
  void setUp() {
    memKey = ((FilePropertyKeyImpl<T, ?>)key).getUserDataKey();
  }

  private VirtualFile createVirtualFile(String name, String content) {
    VirtualFile file = newVirtualFile(tempDirFixture.get(), name, content.getBytes(StandardCharsets.UTF_8));

    // this should be new physical file with no any data associated with it
    assertInstanceOf(VirtualFileWithId.class, file, "VirtualFile should be VirtualFileWithId, actual type is " + file.getClass());
    assertNull(memKey.get(file), "File [" + file + "] should be fresh, no data associated with it");
    assertNull(key.getPersistentValue(file), "File [" + file + "] should be fresh, no data associated with it");
    return file;
  }

  @Test
  public void testLightVirtualFile() {
    LightVirtualFile file = new LightVirtualFile();
    assertFalse(file instanceof VirtualFileWithId, "VirtualFile should NOT be VirtualFileWithId, actual type is " + file.getClass());

    assertTrue(key.setPersistentValue(file, sample1));
    assertEquals(sample1, key.getPersistentValue(file));
    assertTrue(key.setPersistentValue(file, null));
    assertNull(key.getPersistentValue(file));
  }

  @Test
  public void testReadFromFile_PersistenceEnabled() {
    VirtualFile file = createVirtualFile("Foo.java", "");
    assertTrue(key.setPersistentValue(file, sample1), "Write sample1 to file");
    assertEquals(sample1, key.getPersistentValue(file));

    memKey.set(file, null); // clear memory data
    assertEquals(sample1, key.getPersistentValue(file), "Should read previous value from file");
    assertFalse(key.setPersistentValue(file, sample1), "Should not update sample1>sample1 value in file");
    assertEquals(sample1, key.getPersistentValue(file), "Should read sample1 from memory (after write)");

    assertTrue(key.setPersistentValue(file, null), "Write null to file");
    assertNull(key.getPersistentValue(file));
    memKey.set(file, null); // clear memory data
    assertNull(key.getPersistentValue(file), "Should read null from file");
  }

  @Test
  public void testGetFromEmpty() {
    VirtualFile file = createVirtualFile("Foo.java", "");
    assertNull(key.getPersistentValue(file), "No previous value in vfs, should read null");
    assertNull(key.getPersistentValue(file), "Second read should also return null");
  }

  @Test
  public void testSetGetTwoSamples() {
    VirtualFile file = createVirtualFile("Foo.java", "");
    assertTrue(key.setPersistentValue(file, sample1), "First set should change null to sample1");
    assertFalse(key.setPersistentValue(file, sample1), "Second set should not change existing value");
    assertEquals(sample1, key.getPersistentValue(file));

    assertTrue(key.setPersistentValue(file, sample2), "First set should change sample1 to sample2");
    assertFalse(key.setPersistentValue(file, sample2), "Second set should not change existing value");
    assertEquals(sample2, key.getPersistentValue(file));
  }

  @Test
  public void testSetGetNulls() {
    VirtualFile file = createVirtualFile("Foo.java", "");
    assertNull(key.getPersistentValue(file), "Initial value is null");
    assertTrue(key.setPersistentValue(file, sample1), "Write something not-null");
    assertEquals(sample1, key.getPersistentValue(file));

    assertTrue(key.setPersistentValue(file, null), "Write null, should change previous value");
    assertFalse(key.setPersistentValue(file, null), "Second set should not change existing value");
    assertNull(key.getPersistentValue(file), "We still can read null");
  }

  @Test
  public void testStringNotModifiedWhenPersisted() {
    assumeTrue(key == STRING_KEY);
    VirtualFile file = createVirtualFile("Foo.java", "");

    List<String> values = Arrays.asList("value", "s p a c e s", ",", "", " ", "\t", "null", null);
    for (String value : values) {
      STRING_KEY.setPersistentValue(file, value);
      assertEquals(value, STRING_KEY.getPersistentValue(file), "Should read exactly the same string (read from memory)");

      memKey.set(file, null); // clear memory data
      assertFalse(STRING_KEY.setPersistentValue(file, value), "Should not update to the same string: '" + value + "'");
      assertEquals(value, STRING_KEY.getPersistentValue(file), "Should read exactly the same string (read from memory)");

      memKey.set(file, null); // clear memory data
      assertEquals(value, STRING_KEY.getPersistentValue(file), "Should read exactly the same string (read from file)");
    }
  }

  public static Collection samples() {
    return Arrays.asList(new Object[][]{
      {STRING_KEY, "sample1", "sample2"},
      {INT_KEY, 1, 42},
      {ENUM_KEY, TestEnum.ONE, TestEnum.TWO}
    });
  }
}