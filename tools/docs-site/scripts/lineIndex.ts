// The line of an offset in a text. The checks and the harvests ask for the lines of many matches in one text in a row,
// so the module keeps the line starts of the last text and answers each lookup with a binary search.

/** The text of the last lookup. */
let lastText: string | null = null

/** The offset of each line feed of [lastText], in ascending order. */
let lastLineFeeds: Int32Array = new Int32Array(0)

function lineFeedsOf(text: string): Int32Array {
  if (text === lastText) {
    return lastLineFeeds
  }
  let count = 0
  for (let index = text.indexOf('\n'); index >= 0; index = text.indexOf('\n', index + 1)) {
    count++
  }
  const feeds = new Int32Array(count)
  let next = 0
  for (let index = text.indexOf('\n'); index >= 0; index = text.indexOf('\n', index + 1)) {
    feeds[next++] = index
  }
  lastText = text
  lastLineFeeds = feeds
  return feeds
}

/** The 1-based line of the character at `offset` in `text`: one more than the count of the line feeds before it. */
export function lineAt(text: string, offset: number): number {
  const feeds = lineFeedsOf(text)
  let low = 0
  let high = feeds.length
  while (low < high) {
    const middle = (low + high) >>> 1
    if (feeds[middle] < offset) {
      low = middle + 1
    }
    else {
      high = middle
    }
  }
  return low + 1
}
