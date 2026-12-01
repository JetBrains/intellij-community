// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages;

import com.intellij.openapi.util.io.ByteArraySequence;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.util.Objects;

import static com.intellij.platform.util.io.storages.PersistentFormatLayouts.JAVA_INT_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class CommonKeyDescriptors {
  private CommonKeyDescriptors() {
    throw new AssertionError("Bug: not for instantiation");
  }

  public static InlineKeyDescriptorEx<Integer> integer() {
    return INTEGER_DESCRIPTOR;
  }

  public static KeyDescriptorEx<ByteArraySequence> byteArraySequence() {
    return BYTE_ARRAY_SEQUENCE_DESCRIPTOR;
  }

  /**
   * Stores/loads strings as standard UTF8 bytes
   * <b>BEWARE</b>: invalid UTF-8 chars are replaced with '?' on write/read cycle -- i.e. it is not byte-by-byte equivalence format.
   */
  public static KeyDescriptorEx<String> stringAsUTF8() {
    return STRING_AS_UTF8_DESCRIPTOR;
  }

  /**
   * Stores/loads strings as modified UTF-8: the same format as {@link java.io.DataOutputStream#writeUTF(String)} produces, just
   * without its 2-byte length prefix, because the record size is the length, and without size limit (65535)
   * Unlike {@link #stringAsUTF8()}, any String is restored exactly, byte-by-byte, including isolated surrogates and NUL chars.
   */
  public static KeyDescriptorEx<String> stringAsModifiedUTF8() {
    return STRING_AS_MODIFIED_UTF8_DESCRIPTOR;
  }

  private static final InlineKeyDescriptorEx<Integer> INTEGER_DESCRIPTOR = new InlineKeyDescriptorEx<>() {
    @Override
    public int getHashCode(@NotNull Integer value) {
      return value.hashCode();
    }

    @Override
    public boolean isEqual(@NotNull Integer key1,
                           @NotNull Integer key2) {
      return Objects.equals(key1, key2);
    }

    @Override
    public int toInt(@NotNull Integer value) {
      return value;
    }

    @Override
    public Integer fromInt(int code) {
      return code;
    }

    @Override
    public Integer read(@NotNull MemorySegment input) {
      return input.get(JAVA_INT_UNALIGNED, 0);
    }

    @Override
    public KnownSizeRecordWriter writerFor(@NotNull Integer value) {
      return new IntegerRecordWriter(value.intValue());
    }

    @Override
    public int recordSizeIfConstant() {
      return Integer.BYTES;
    }

    @Override
    public String toString() {
      return "KeyDescriptorEx[Int32]";
    }

    private record IntegerRecordWriter(int value) implements KnownSizeRecordWriter {
      @Override
      public void write(@NotNull MemorySegment target, long startingOffset) {
        target.set(JAVA_INT_UNALIGNED, startingOffset, value);
      }

      @Override
      public int recordSize() {
        return Integer.BYTES;
      }
    }
  };


  private static final KeyDescriptorEx<ByteArraySequence> BYTE_ARRAY_SEQUENCE_DESCRIPTOR = new KeyDescriptorEx<>() {
    @Override
    public int getHashCode(@NotNull ByteArraySequence value) {
      return value.hashCode();
    }

    @Override
    public boolean isEqual(@NotNull ByteArraySequence key1,
                           @NotNull ByteArraySequence key2) {
      return Objects.equals(key1, key2);
    }

    @Override
    public ByteArraySequence read(@NotNull MemorySegment input) {
      return ByteArraySequence.create(input.toArray(JAVA_BYTE));
    }

    @Override
    public KnownSizeRecordWriter writerFor(@NotNull ByteArraySequence value) {
      return DataExternalizerEx.fromBytes(value);
    }

    @Override
    public String toString() {
      return "KeyDescriptorEx[ByteArraySequence]";
    }
  };

  /**
   * Stores/loads strings as standard UTF8 bytes
   * <b>BEWARE</b>: invalid UTF-8 chars are replaced with '?' on write/read cycle -- i.e. it is not byte-by-byte equivalence format.
   */
  private static final KeyDescriptorEx<String> STRING_AS_UTF8_DESCRIPTOR = new KeyDescriptorEx<>() {
    private static final int THREAD_LOCAL_READ_BUFFER_SIZE = 256;
    private final ThreadLocal<byte[]> tempReadBuffer = ThreadLocal.withInitial(() -> new byte[THREAD_LOCAL_READ_BUFFER_SIZE]);

    @Override
    public int getHashCode(@NotNull String value) {
      return value.hashCode();
    }

    @Override
    public boolean isEqual(@NotNull String key1,
                           @NotNull String key2) {
      return key1.equals(key2);
    }

    @Override
    public @NotNull String read(@NotNull MemorySegment input) {
      int size = Math.toIntExact(input.byteSize());
      if (size > THREAD_LOCAL_READ_BUFFER_SIZE) {
        return new String(input.toArray(JAVA_BYTE), UTF_8);
      }
      byte[] buffer = tempReadBuffer.get();
      MemorySegment.copy(input, JAVA_BYTE, 0, buffer, 0, size);
      return new String(buffer, 0, size, UTF_8);
    }

    @Override
    public KnownSizeRecordWriter writerFor(@NotNull String key) {
      return DataExternalizerEx.fromBytes(key.getBytes(UTF_8));
    }

    @Override
    public String toString() {
      return "StringAsUTF8";
    }
  };

  private static final KeyDescriptorEx<String> STRING_AS_MODIFIED_UTF8_DESCRIPTOR = new ModifiedUtf8StringDescriptor();

  /**
   * Stores/loads strings as modified UTF-8: the same format as {@link java.io.DataOutputStream#writeUTF(String)} produces, just
   * without its 2-byte length prefix, because the record size is the length.
   * Unlike {@link #STRING_AS_UTF8_DESCRIPTOR}, any String is restored exactly, byte-by-byte, including isolated surrogates and NUL chars.
   * <p/>
   * The 65535 bytes limit of {@code writeUTF} does not apply here.
   */
  private static final class ModifiedUtf8StringDescriptor implements KeyDescriptorEx<String> {
    private static final int THREAD_LOCAL_READ_BUFFER_SIZE = 256;
    private final ThreadLocal<byte[]> tempReadBuffer = ThreadLocal.withInitial(() -> new byte[THREAD_LOCAL_READ_BUFFER_SIZE]);
    private final ThreadLocal<char[]> tempReadChars = ThreadLocal.withInitial(() -> new char[THREAD_LOCAL_READ_BUFFER_SIZE]);

    @Override
    public int getHashCode(@NotNull String value) {
      return value.hashCode();
    }

    @Override
    public boolean isEqual(@NotNull String key1,
                           @NotNull String key2) {
      return key1.equals(key2);
    }

    @Override
    public @NotNull String read(@NotNull MemorySegment input) throws IOException {
      int size = Math.toIntExact(input.byteSize());
      byte[] bytes = (size <= THREAD_LOCAL_READ_BUFFER_SIZE) ? tempReadBuffer.get() : new byte[size];
      MemorySegment.copy(input, JAVA_BYTE, 0, bytes, 0, size);

      // a byte <= 0 is either a non-ASCII byte or NUL: both need the slow path
      boolean ascii = true;
      for (int i = 0; i < size; i++) {
        if (bytes[i] <= 0) {
          ascii = false;
          break;
        }
      }
      if (ascii) {
        return new String(bytes, 0, size, ISO_8859_1);
      }

      // one char takes at least one byte, so `size` chars is always enough
      char[] chars = (size <= THREAD_LOCAL_READ_BUFFER_SIZE) ? tempReadChars.get() : new char[size];
      int charsCount = 0;
      int position = 0;
      while (position < size) {
        int b = bytes[position] & 0xFF;
        if (b < 0x80) {
          chars[charsCount++] = (char)b;
          position++;
        }
        else if ((b & 0xE0) == 0xC0 && position + 1 < size && isContinuation(bytes[position + 1])) {
          chars[charsCount++] = (char)(((b & 0x1F) << 6) | (bytes[position + 1] & 0x3F));
          position += 2;
        }
        else if ((b & 0xF0) == 0xE0 && position + 2 < size && isContinuation(bytes[position + 1]) && isContinuation(bytes[position + 2])) {
          chars[charsCount++] = (char)(((b & 0x0F) << 12) | ((bytes[position + 1] & 0x3F) << 6) | (bytes[position + 2] & 0x3F));
          position += 3;
        }
        else {
          // modified UTF-8 has no 4-byte form, so such bytes mean a corrupted record
          throw new IOException("Malformed modified UTF-8 at offset " + position + " of " + size);
        }
      }
      return new String(chars, 0, charsCount);
    }

    @Override
    public KnownSizeRecordWriter writerFor(@NotNull String key) {
      int size = encodedSize(key);
      return new KnownSizeRecordWriter() {
        @Override
        public void write(@NotNull MemorySegment target, long startingOffset) {
          // the whole target range must be valid before the first byte is written
          Objects.checkFromIndexSize(startingOffset, size, target.byteSize());
          long position = startingOffset;
          for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c != 0 && c < 0x80) {
              target.set(JAVA_BYTE, position++, (byte)c);
            }
            else if (c < 0x800) {
              target.set(JAVA_BYTE, position++, (byte)(0xC0 | (c >> 6)));
              target.set(JAVA_BYTE, position++, (byte)(0x80 | (c & 0x3F)));
            }
            else {
              target.set(JAVA_BYTE, position++, (byte)(0xE0 | (c >> 12)));
              target.set(JAVA_BYTE, position++, (byte)(0x80 | ((c >> 6) & 0x3F)));
              target.set(JAVA_BYTE, position++, (byte)(0x80 | (c & 0x3F)));
            }
          }
        }

        @Override
        public int recordSize() {
          return size;
        }
      };
    }

    private static boolean isContinuation(byte b) {
      return (b & 0xC0) == 0x80;
    }

    private static int encodedSize(String key) {
      int length = key.length();
      long binarySize = length;
      for (int i = 0; i < length; i++) {
        char c = key.charAt(i);
        if (c == 0 || c >= 0x80) {
          binarySize += (c >= 0x800) ? 2 : 1;
        }
      }
      return Math.toIntExact(binarySize);
    }

    @Override
    public String toString() {
      return "StringAsModifiedUTF8";
    }
  }
}