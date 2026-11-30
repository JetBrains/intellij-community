/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package com.jetbrains.python.run;

import com.intellij.execution.filters.Filter;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.LightVirtualFile;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.testing.pytest.PyTestTracebackParser;
import com.jetbrains.python.traceBackParsers.LinkInTrace;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Ensures we can parse python traces for links
 *
 * @author Ilya.Kazakevich
 */
@Subsystems.Run
@Layers.Functional
public class PyTracebackParserTest {


  /**
   * Ensures we find link in stack trace
   */
  @Test
  public void testLineWithLink() {
    final LinkInTrace linkInTrace = new PyTracebackParser().findLinkInTrace("File \"foo/bar.py\", line 42 failed");
    assertNotNull(linkInTrace, "Failed to parse line");
    assertEquals("foo/bar.py", linkInTrace.getFileName(), "Bad file name");
    assertEquals(42, linkInTrace.getLineNumber(), "Bad line number");
    assertEquals(6, linkInTrace.getStartPos(), "Bad start pos");
    assertEquals(16, linkInTrace.getEndPos(), "Bad end pos");
  }

  @Test
  public void testLineWithLink2() {
    final LinkInTrace linkInTrace = new PyTracebackParser().findLinkInTrace(
      "File ~/.pyenv/versions/3.10.11/lib/python3.10/threading.py:324, in Condition.wait(self, timeout)");
    assertNotNull(linkInTrace, "Failed to parse line");
    assertEquals("~/.pyenv/versions/3.10.11/lib/python3.10/threading.py", linkInTrace.getFileName(), "Bad file name");
    assertEquals(324, linkInTrace.getLineNumber(), "Bad line number");
    assertEquals(5, linkInTrace.getStartPos(), "Bad start pos");
    assertEquals(62, linkInTrace.getEndPos(), "Bad end pos");
  }

  @Test
  public void testLinkAfterHttpUrl() {
    final LinkInTrace linkInTrace = new PyTestTracebackParser().findLinkInTrace("http://localhost:8080 tests/foo.py:42");
    assertNotNull(linkInTrace, "Failed to parse link after URL");
    assertEquals("tests/foo.py", linkInTrace.getFileName(), "Bad file name");
    assertEquals(42, linkInTrace.getLineNumber(), "Bad line number");
    assertEquals(22, linkInTrace.getStartPos(), "Bad start pos");
    assertEquals(37, linkInTrace.getEndPos(), "Bad end pos");
  }

  @Test
  public void testSeveralLinksInOneLine() {
    final String line = "first.py:10 http://localhost:8080 subdirectory/second.py:20 https://example.com third.py:30";
    final Filter.Result result = createTracebackFilter().applyFilter(line, line.length());

    assertNotNull(result, "Failed to parse file links");
    final List<Filter.ResultItem> resultItems = result.getResultItems();
    assertEquals(3, resultItems.size());
    assertEquals("first.py:10", getHighlightedText(line, resultItems.get(0)));
    assertEquals("subdirectory/second.py:20", getHighlightedText(line, resultItems.get(1)));
    assertEquals("third.py:30", getHighlightedText(line, resultItems.get(2)));
    for (Filter.ResultItem resultItem : resultItems) {
      assertNotNull(resultItem.getHyperlinkInfo(), "Link is not clickable");
    }
  }

  @Test
  public void testMixedTracebackFormatsInOneLine() {
    final String line = "File \"a.py\", line 1 ... b.py:2";
    final Filter.Result result = createTracebackFilter().applyFilter(line, line.length());

    assertNotNull(result, "Failed to parse file links");
    final List<Filter.ResultItem> resultItems = result.getResultItems();
    assertEquals(2, resultItems.size());
    assertEquals("a.py", getHighlightedText(line, resultItems.get(0)));
    assertEquals("b.py:2", getHighlightedText(line, resultItems.get(1)));
    for (Filter.ResultItem resultItem : resultItems) {
      assertNotNull(resultItem.getHyperlinkInfo(), "Link is not clickable");
    }
  }

  @Test
  public void testSeveralStandardTracebackLinksInOneLine() {
    final String line = "File \"a.py\", line 1; File \"b.py\", line 2";
    final Filter.Result result = createTracebackFilter().applyFilter(line, line.length());

    assertNotNull(result, "Failed to parse file links");
    final List<Filter.ResultItem> resultItems = result.getResultItems();
    assertEquals(2, resultItems.size());
    assertEquals("a.py", getHighlightedText(line, resultItems.get(0)));
    assertEquals("b.py", getHighlightedText(line, resultItems.get(1)));
  }

  private static @NotNull PythonTracebackFilter createTracebackFilter() {
    return new PythonTracebackFilter(Mockito.mock(Project.class), null) {
      @Override
      protected @Nullable VirtualFile findFileByName(@NotNull String fileName) {
        return new LightVirtualFile(fileName);
      }
    };
  }

  private static @NotNull String getHighlightedText(@NotNull String line, @NotNull Filter.ResultItem resultItem) {
    return line.substring(resultItem.getHighlightStartOffset(), resultItem.getHighlightEndOffset());
  }

  /**
   * lines with out of file references should not have links
   */
  @Test
  public void testLineNoLink() {
    assertNull(new PyTracebackParser().findLinkInTrace("File \"foo/bar.py\""), "File with no lines should not work");
    assertNull(new PyTracebackParser().findLinkInTrace("line 42 failed"), "No file name provided, but link found");
  }
}
