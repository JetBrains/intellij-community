// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.ex.DocumentText;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/**
 * The logical columns of all lines of a document text, in pages of consecutive lines.
 * <p>
 * A tree is immutable for its callers. A method that changes a tree returns a new tree.
 * The new tree shares the pages and the batches of the unchanged lines with this tree.
 * A lookup of a line takes constant time.
 */
final class LogicalLinesTree {
  private static final int PAGE_MAX_LINE_COUNT = 1024;
  private static final int PAGE_MIN_LINE_COUNT = PAGE_MAX_LINE_COUNT / 4;
  private static final int PAGE_TARGET_LINE_COUNT = PAGE_MAX_LINE_COUNT * 3 / 4;
  private static final int BLOCK_LINE_COUNT = PAGE_MAX_LINE_COUNT / 2;
  private static final int BLOCK_SHIFT = Integer.numberOfTrailingZeros(BLOCK_LINE_COUNT);

  private final LogicalLinesPage @NotNull [] pages;
  private final int @NotNull [] pageEnds; // index: page, value: the line after the page
  private final int @NotNull [] blockPages; // index: line >>> BLOCK_SHIFT, value: the page of the first line of the block

  private LogicalLinesTree(LogicalLinesPage @NotNull [] pages, int @NotNull [] pageEnds, int @NotNull [] blockPages) {
    this.pages = pages;
    this.pageEnds = pageEnds;
    this.blockPages = blockPages;
  }

  /**
   * Returns a tree of {@code lineCount} lines with unknown columns.
   */
  static @NotNull LogicalLinesTree unknown(int lineCount) {
    var pages = pages(lineCount, (firstLine, pageLineCount) -> LogicalLinesPage.unknown(pageLineCount));
    return create(pages);
  }

  int lineCount() {
    return pageEnds.length == 0 ? 0 : pageEnds[pageEnds.length - 1];
  }

  /**
   * Returns the columns of {@code line}.
   * The first request of a line with unknown columns computes the columns of its batch from {@code document}.
   */
  @NotNull LogicalColumns columns(@NotNull DocumentText document, int tabSize, int line) {
    int page = pageAt(line);
    int pageStart = pageStart(page);
    return pages[page].columns(document, tabSize, pageStart, line - pageStart);
  }

  /**
   * Returns true when the columns of the lines {@code [fromLine, toLine)} are known and trivial.
   */
  boolean isTrivial(int fromLine, int toLine) {
    int line = fromLine;
    while (line < toLine) {
      int page = pageAt(line);
      int pageStart = pageStart(page);
      int end = Math.min(pageEnds[page], toLine);
      if (!pages[page].isTrivial(line - pageStart, end - pageStart)) {
        return false;
      }
      line = end;
    }
    return true;
  }

  /**
   * Returns a tree where {@code newLineCount} lines replace the {@code oldLineCount} lines from {@code startLine}.
   * The new lines have trivial columns when {@code trivial} is true, and unknown columns otherwise.
   */
  @NotNull LogicalLinesTree replaceLines(int startLine, int oldLineCount, int newLineCount, boolean trivial) {
    checkReplacedLines(startLine, oldLineCount, newLineCount);
    int lineCount = lineCount();
    if (lineCount == 0) {
      var columns = new LogicalColumns[newLineCount];
      if (trivial) {
        Arrays.fill(columns, LogicalColumns.getTrivial());
      }
      var newPages = pages(
        newLineCount,
        (firstLine, pageLineCount) -> LogicalLinesPage.create(columns, firstLine, pageLineCount)
      );
      return create(newPages);
    }
    int firstPage = pageAt(Math.min(startLine, lineCount - 1));
    int lastLine = Math.min(Math.max(startLine, startLine + oldLineCount - 1), lineCount - 1);
    int endPage = pageAt(lastLine) + 1;
    int windowLineCount = pageEnds[endPage - 1] - pageStart(firstPage) - oldLineCount + newLineCount;
    if (endPage - firstPage == 1 && fitsOnePage(windowLineCount)) {
      int pageStart = pageStart(firstPage);
      var page = pages[firstPage].replaceLines(startLine - pageStart, oldLineCount, newLineCount, trivial);
      if (oldLineCount == newLineCount) {
        return withPage(firstPage, page);
      }
      return withPages(firstPage, endPage, new LogicalLinesPage[]{page});
    }
    while (windowLineCount < PAGE_MIN_LINE_COUNT) {
      if (endPage < pages.length) {
        windowLineCount += pages[endPage].lineCount();
        endPage++;
      } else if (firstPage > 0) {
        firstPage--;
        windowLineCount += pages[firstPage].lineCount();
      } else {
        break;
      }
    }
    int windowStart = pageStart(firstPage);
    int newStart = startLine - windowStart;
    var columns = new LogicalColumns[windowLineCount];
    copyKnownColumns(windowStart, startLine, columns, 0);
    if (trivial) {
      Arrays.fill(columns, newStart, newStart + newLineCount, LogicalColumns.getTrivial());
    }
    copyKnownColumns(startLine + oldLineCount, pageEnds[endPage - 1], columns, newStart + newLineCount);
    var newPages = pages(
      windowLineCount,
      (firstLine, pageLineCount) -> LogicalLinesPage.create(columns, firstLine, pageLineCount)
    );
    return withPages(firstPage, endPage, newPages);
  }

  /**
   * Returns a tree of the same lines that keeps only the known trivial columns.
   */
  @NotNull LogicalLinesTree withTrivialColumnsOnly() {
    var newPages = new LogicalLinesPage[pages.length];
    for (int i = 0; i < pages.length; i++) {
      newPages[i] = pages[i].withTrivialColumnsOnly();
    }
    return new LogicalLinesTree(newPages, pageEnds, blockPages);
  }

  void validateState(@NotNull DocumentText document, int tabSize) {
    if (lineCount() != document.lineCount()) {
      throw new IllegalStateException("Line count: " + document.lineCount() + ", index line count: " + lineCount());
    }
    int minLineCount = pages.length == 1 ? 1 : PAGE_MIN_LINE_COUNT;
    for (int i = 0; i < pages.length; i++) {
      int pageStart = pageStart(i);
      int pageLineCount = pages[i].lineCount();
      if (pageEnds[i] != pageStart + pageLineCount) {
        throw new IllegalStateException("Wrong end of the page at line " + pageStart);
      }
      if (pageLineCount < minLineCount || pageLineCount > PAGE_MAX_LINE_COUNT) {
        throw new IllegalStateException("Wrong page size " + pageLineCount + " at line " + pageStart);
      }
      pages[i].validateState(document, tabSize, pageStart);
    }
    if (!Arrays.equals(blockPages, blockPages(pageEnds))) {
      throw new IllegalStateException("Wrong block index");
    }
  }

  private void checkReplacedLines(int startLine, int oldLineCount, int newLineCount) {
    if (startLine < 0 || oldLineCount < 0 || newLineCount < 0 || startLine + oldLineCount > lineCount()) {
      throw new IllegalArgumentException(
        "Wrong replaced lines: start " + startLine +
        ", old count " + oldLineCount +
        ", new count " + newLineCount +
        ", line count " + lineCount()
      );
    }
  }

  private boolean fitsOnePage(int lineCount) {
    int minLineCount = pages.length == 1 ? 1 : PAGE_MIN_LINE_COUNT;
    return lineCount >= minLineCount && lineCount <= PAGE_MAX_LINE_COUNT;
  }

  private int pageAt(int line) {
    int page = blockPages[line >>> BLOCK_SHIFT];
    while (line >= pageEnds[page]) {
      page++;
    }
    return page;
  }

  private int pageStart(int page) {
    return page == 0 ? 0 : pageEnds[page - 1];
  }

  private void copyKnownColumns(int fromLine, int toLine, LogicalColumns @NotNull [] destination, int destinationPosition) {
    int line = fromLine;
    while (line < toLine) {
      int page = pageAt(line);
      int pageStart = pageStart(page);
      int end = Math.min(pageEnds[page], toLine);
      pages[page].copyKnownColumns(line - pageStart, end - pageStart, destination, destinationPosition + line - fromLine);
      line = end;
    }
  }

  /**
   * Returns a tree where {@code newPage} of the same line count replaces the page {@code index}.
   */
  private @NotNull LogicalLinesTree withPage(int index, @NotNull LogicalLinesPage newPage) {
    var resultPages = pages.clone();
    resultPages[index] = newPage;
    return new LogicalLinesTree(resultPages, pageEnds, blockPages);
  }

  /**
   * Returns a tree where {@code newPages} replace the pages {@code [firstPage, endPage)}.
   */
  private @NotNull LogicalLinesTree withPages(int firstPage, int endPage, LogicalLinesPage @NotNull [] newPages) {
    int pageCount = pages.length - (endPage - firstPage) + newPages.length;
    int afterNewPages = firstPage + newPages.length;
    var resultPages = new LogicalLinesPage[pageCount];
    System.arraycopy(pages, 0, resultPages, 0, firstPage);
    System.arraycopy(newPages, 0, resultPages, firstPage, newPages.length);
    System.arraycopy(pages, endPage, resultPages, afterNewPages, pages.length - endPage);
    var resultEnds = new int[pageCount];
    System.arraycopy(pageEnds, 0, resultEnds, 0, firstPage);
    int end = pageStart(firstPage);
    for (int i = 0; i < newPages.length; i++) {
      end += newPages[i].lineCount();
      resultEnds[firstPage + i] = end;
    }
    int shift = end - pageStart(endPage);
    for (int i = endPage; i < pages.length; i++) {
      resultEnds[afterNewPages + i - endPage] = pageEnds[i] + shift;
    }
    return new LogicalLinesTree(resultPages, resultEnds, blockPages(resultEnds));
  }

  private static @NotNull LogicalLinesTree create(LogicalLinesPage @NotNull [] pages) {
    var pageEnds = new int[pages.length];
    int end = 0;
    for (int i = 0; i < pages.length; i++) {
      end += pages[i].lineCount();
      pageEnds[i] = end;
    }
    return new LogicalLinesTree(pages, pageEnds, blockPages(pageEnds));
  }

  /**
   * Splits {@code lineCount} lines into the fewest pages of near-equal sizes up to {@link #PAGE_TARGET_LINE_COUNT} lines.
   */
  private static LogicalLinesPage @NotNull [] pages(int lineCount, @NotNull PageFactory factory) {
    int pageCount = Math.ceilDiv(lineCount, PAGE_TARGET_LINE_COUNT);
    var pages = new LogicalLinesPage[pageCount];
    int firstLine = 0;
    for (int i = 0; i < pageCount; i++) {
      int pageLineCount = lineCount / pageCount + (i < lineCount % pageCount ? 1 : 0);
      pages[i] = factory.create(firstLine, pageLineCount);
      firstLine += pageLineCount;
    }
    return pages;
  }

  private static int @NotNull [] blockPages(int @NotNull [] pageEnds) {
    int lineCount = pageEnds.length == 0 ? 0 : pageEnds[pageEnds.length - 1];
    var blockPages = new int[Math.ceilDiv(lineCount, BLOCK_LINE_COUNT)];
    int page = 0;
    for (int block = 0; block < blockPages.length; block++) {
      int firstLine = block << BLOCK_SHIFT;
      while (pageEnds[page] <= firstLine) {
        page++;
      }
      blockPages[block] = page;
    }
    return blockPages;
  }

  @FunctionalInterface
  private interface PageFactory {
    @NotNull LogicalLinesPage create(int firstLine, int lineCount);
  }
}
