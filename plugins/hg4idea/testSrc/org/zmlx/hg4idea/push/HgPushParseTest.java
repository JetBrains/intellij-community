/*
 * Copyright 2000-2014 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.zmlx.hg4idea.push;

import com.intellij.execution.process.ProcessOutput;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;
import org.zmlx.hg4idea.execution.HgCommandResult;

import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@ParameterizedClass(name = "{0}")
@MethodSource("createData")
public class HgPushParseTest {

  @NotNull private final String myOutput;
  private final int myExpected;

  @SuppressWarnings({"UnusedParameters"})
  public HgPushParseTest(@NotNull String name, @NotNull String output, int expected) {
    myOutput = output;
    myExpected = expected;
  }

  public static Collection<Object[]> createData() {
    return List.of(new Object[][]{
      {"DEFAULT_1", """
pushing to /Users/user/TTT/AHG
searching for changes
adding changesets
adding manifests
adding file changes
added 1 changesets with 1 changes to 1 files""", 1},
      {"DEFAULT_2", """
pushing to /Users/user/TTT/AHG
searching for changes
adding changesets
adding manifests
adding file changes
added 2 changesets with 3 changes to 1 files""", 2},
      {"EXTENSION_KILN_ONE", """
hg push http://<my repo>
pushing to http://<my repo>
searching for changes
              "remote: kiln: successfully pushed one changeset""", 1},
      {"EXTENSION_KILN_4", """
hg push http://<my repo>
pushing to http://<my repo>
searching for changes
remote: kiln: successfully pushed 4 changesets""", 4}
    });
  }

  @Test
  public void testValid() {
    ProcessOutput processOutput = new ProcessOutput(0);
    processOutput.appendStdout(myOutput);
    assertEquals(myExpected, HgPusher.getNumberOfPushedCommits(new HgCommandResult(processOutput)),
                 " Wrong commits number for " + myOutput);
  }
}
