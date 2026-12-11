import assert from 'node:assert/strict'
import { describe, it } from 'node:test'
import { lineAt } from './lineIndex.ts'

/** The line by a count of the line feeds before `offset`. */
function countedLine(text: string, offset: number): number {
  return text.slice(0, offset).split('\n').length
}

describe('lineAt', () => {
  it('gives the line of each offset, also at a line feed and past the end', () => {
    const text = 'a\nbc\n\nd\r\ne\n'
    for (let offset = 0; offset <= text.length + 1; offset++) {
      assert.equal(lineAt(text, offset), countedLine(text, offset), `offset ${offset}`)
    }
  })

  it('gives line 1 for a text without a line feed', () => {
    assert.equal(lineAt('', 0), 1)
    assert.equal(lineAt('abc', 2), 1)
  })

  it('answers for each text when two texts alternate', () => {
    const first = 'x\ny\nz'
    const second = '\n\n\n\nw'
    assert.equal(lineAt(first, 4), 3)
    assert.equal(lineAt(second, 4), 5)
    assert.equal(lineAt(first, 2), 2)
    assert.equal(lineAt(second, 0), 1)
  })
})
