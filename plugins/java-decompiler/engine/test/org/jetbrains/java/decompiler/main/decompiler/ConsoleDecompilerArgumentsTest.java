// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.java.decompiler.main.decompiler;

import org.jetbrains.java.decompiler.main.collectors.LimitContainer;
import org.jetbrains.java.decompiler.main.extern.IFernflowerPreferences;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Regression tests for the command-line argument parser of {@link ConsoleDecompiler}.
 *
 * <p>README documents 37 options and promises {@code java -jar fernflower.jar [-<option>=<value>]* [<source>]+ <destination>}.
 * Two properties of that promise were untested: every documented option has to be accepted, and an option must not
 * disturb the options that follow it. The parser used to key on {@code arg.charAt(4) == '='}, which limits keys to
 * exactly three characters, so the documented four-character {@code ucrc} fell through to the "source path" branch --
 * and because that branch clears {@code isOption}, every option after it was silently dropped too.
 *
 * <p>Each test drives {@code main} rather than the engine API on purpose: the whole class of defect lives in argument
 * handling, which the rest of this suite bypasses by constructing {@link ConsoleDecompiler} with an options map.
 */
public class ConsoleDecompilerArgumentsTest {

  @TempDir
  Path tempDir;

  /** Control: a three-character option is consumed and never reported as a source. */
  @Test
  public void threeCharacterOptionIsAccepted() {
    String output = run("-hes=0");
    assertFalse(output.contains("missing '-hes=0'"), output);
  }

  /** README documents {@code ucrc}; a documented option has to be accepted. */
  @Test
  public void documentedFourCharacterOptionIsAccepted() {
    String output = run("-ucrc=0");
    assertFalse(output.contains("missing '-ucrc=0'"), output);
  }

  /** An option that follows an unrecognised one must still be parsed, not demoted to a source path. */
  @Test
  public void optionFollowingAFourCharacterOptionIsStillParsed() {
    String output = run("-ucrc=0", "-hes=0");
    assertFalse(output.contains("missing '-ucrc=0'"), output);
    assertFalse(output.contains("missing '-hes=0'"), output);
  }

  /**
   * Command-line values are Strings while programmatic callers pass Integers, and the parser fix above makes the
   * integer-valued options reachable from the command line for the first time. A bare {@code (int)} cast on such a
   * String would throw {@code ClassCastException}, so both forms are pinned here.
   */
  @Test
  public void limitOptionsAcceptBothCommandLineAndApiValues() {
    assertDoesNotThrow(() -> new LimitContainer(Map.of(IFernflowerPreferences.MAX_DIRECT_NODES_COUNT, "20000",
                                                      IFernflowerPreferences.MAX_DIRECT_VARIABLE_NODE_COUNT, "30000")));
    assertDoesNotThrow(() -> new LimitContainer(Map.of(IFernflowerPreferences.MAX_DIRECT_NODES_COUNT, 20000,
                                                      IFernflowerPreferences.MAX_DIRECT_VARIABLE_NODE_COUNT, 30000)));
    assertDoesNotThrow(() -> new LimitContainer(Map.of()));
  }

  /** Empty source directory: no class is decompiled, so only the argument handling is exercised. */
  private String run(String... options) {
    Path source = Path.of(tempDir.toString(), "source");
    Path destination = Path.of(tempDir.toString(), "destination");
    source.toFile().mkdirs();
    destination.toFile().mkdirs();

    String[] args = new String[options.length + 2];
    System.arraycopy(options, 0, args, 0, options.length);
    args[options.length] = source.toString();
    args[options.length + 1] = destination.toString();

    PrintStream original = System.out;
    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    try {
      System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
      ConsoleDecompiler.main(args);
    }
    catch (Exception e) {
      return "threw " + e;
    }
    finally {
      System.setOut(original);
    }
    return buffer.toString(StandardCharsets.UTF_8);
  }
}
