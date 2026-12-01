// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static java.lang.foreign.ValueLayout.JAVA_BYTE;

/// Compares write/read of a String key: `DataOutputStream.writeUTF/readUTF`, [CommonKeyDescriptors#stringAsUTF8()],
/// and [CommonKeyDescriptors#stringAsModifiedUTF8()].
///
/// The descriptors write into/read from a [MemorySegment], the JDK variant uses a stream: same as how each of them is used in real life.
/// The JDK read creates its streams on each call, the same as the stream-based adapters do.
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 2)
@Fork(1)
@Threads(1)
public class StringKeyDescriptorsBenchmark {
  /// A power of 2: the index is wrapped by a mask
  private static final int KEYS_COUNT = 4096;
  private static final int TARGET_SIZE = 16 * 1024;
  private static final String IDENTIFIER_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_";

  private static final KeyDescriptorEx<String> UTF8 = CommonKeyDescriptors.stringAsUTF8();
  private static final KeyDescriptorEx<String> MODIFIED_UTF8 = CommonKeyDescriptors.stringAsModifiedUTF8();

  @State(Scope.Thread)
  public static class Keys {
    @Param({"ascii-identifier", "ascii-300", "cyrillic", "cjk"})
    public String keyKind;

    private String[] keys;
    /// Records, exactly as the descriptors write them
    private MemorySegment[] utf8Records;
    private MemorySegment[] modifiedUtf8Records;
    /// Records of `DataOutputStream.writeUTF`, with the 2-byte length prefix
    private byte[][] writeUtfRecords;

    private final MemorySegment target = MemorySegment.ofArray(new byte[TARGET_SIZE]);
    private final ByteArrayOutputStream writeUtfBytes = new ByteArrayOutputStream(TARGET_SIZE);
    private final DataOutputStream writeUtfOutput = new DataOutputStream(writeUtfBytes);

    private int index;

    @Setup
    public void setup() throws IOException {
      var random = new Random(42);
      keys = new String[KEYS_COUNT];
      utf8Records = new MemorySegment[KEYS_COUNT];
      modifiedUtf8Records = new MemorySegment[KEYS_COUNT];
      writeUtfRecords = new byte[KEYS_COUNT][];
      for (int i = 0; i < KEYS_COUNT; i++) {
        String key = generateKey(keyKind, random);
        keys[i] = key;
        utf8Records[i] = MemorySegment.ofArray(encode(UTF8, key));
        modifiedUtf8Records[i] = MemorySegment.ofArray(encode(MODIFIED_UTF8, key));
        var bytes = new ByteArrayOutputStream();
        new DataOutputStream(bytes).writeUTF(key);
        writeUtfRecords[i] = bytes.toByteArray();

        // a benchmark of a variant that does not restore the key is meaningless
        check(key.equals(UTF8.read(utf8Records[i])), "stringAsUTF8", key);
        check(key.equals(MODIFIED_UTF8.read(modifiedUtf8Records[i])), "stringAsModifiedUTF8", key);
        check(key.equals(new DataInputStream(new ByteArrayInputStream(writeUtfRecords[i])).readUTF()), "writeUTF", key);
      }
    }

    private int nextIndex() {
      return (index++) & (KEYS_COUNT - 1);
    }

    private static byte[] encode(KeyDescriptorEx<String> descriptor, String key) throws IOException {
      var writer = descriptor.writerFor(key);
      var segment = MemorySegment.ofArray(new byte[writer.recordSize()]);
      writer.write(segment, 0);
      return segment.toArray(JAVA_BYTE);
    }

    private static void check(boolean ok, String variant, String key) {
      if (!ok) {
        throw new AssertionError(variant + " does not restore the key [" + key + "]");
      }
    }
  }

  @Benchmark
  public int _baseline_nextKey(Keys keys) {
    return keys.keys[keys.nextIndex()].length();
  }

  @Benchmark
  public int write_jdkWriteUTF(Keys keys) throws IOException {
    keys.writeUtfBytes.reset();

    String key = keys.keys[keys.nextIndex()];
    keys.writeUtfOutput.writeUTF(key);
    return keys.writeUtfBytes.size();
  }

  @Benchmark
  public int write_stringAsUTF8(Keys keys) throws IOException {
    String key = keys.keys[keys.nextIndex()];
    return write(UTF8, key, keys.target);
  }

  @Benchmark
  public int write_stringAsModifiedUTF8(Keys keys) throws IOException {
    String key = keys.keys[keys.nextIndex()];
    return write(MODIFIED_UTF8, key, keys.target);
  }

  @Benchmark
  public String read_jdkReadUTF(Keys keys) throws IOException {
    byte[] keyBytes = keys.writeUtfRecords[keys.nextIndex()];
    return new DataInputStream(new ByteArrayInputStream(keyBytes)).readUTF();
  }

  @Benchmark
  public String read_stringAsUTF8(Keys keys) throws IOException {
    MemorySegment keyBytes = keys.utf8Records[keys.nextIndex()];
    return UTF8.read(keyBytes);
  }

  @Benchmark
  public String read_stringAsModifiedUTF8(Keys keys) throws IOException {
    MemorySegment keyBytes = keys.modifiedUtf8Records[keys.nextIndex()];
    return MODIFIED_UTF8.read(keyBytes);
  }

  private static int write(KeyDescriptorEx<String> descriptor,
                           String key,
                           MemorySegment target) throws IOException {
    var writer = descriptor.writerFor(key);
    writer.write(target, 0);
    return writer.recordSize();
  }

  private static String generateKey(String keyKind, Random random) {
    return switch (keyKind) {
      // typical symbol names
      case "ascii-identifier" -> randomString(random, 6 + random.nextInt(35), IDENTIFIER_CHARS);
      case "ascii-300" -> randomString(random, 300, IDENTIFIER_CHARS);
      case "cyrillic" -> randomString(random, 6 + random.nextInt(25), 0x430, 0x20);
      case "cjk" -> randomString(random, 3 + random.nextInt(13), 0x4E00, 0x51FF);
      default -> throw new IllegalArgumentException("Unknown keyKind: " + keyKind);
    };
  }

  private static String randomString(Random random, int length, String alphabet) {
    var chars = new char[length];
    for (int i = 0; i < length; i++) {
      chars[i] = alphabet.charAt(random.nextInt(alphabet.length()));
    }
    return new String(chars);
  }

  private static String randomString(Random random, int length, int firstChar, int charsCount) {
    var chars = new char[length];
    for (int i = 0; i < length; i++) {
      chars[i] = (char)(firstChar + random.nextInt(charsCount));
    }
    return new String(chars);
  }
}