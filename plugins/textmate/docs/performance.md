# TextMate lexer performance notes

This note records the performance work on the TextMate lexer. Each section describes one change:
what the code did, why it was slow, what the change does, and the measured effect.

## How the numbers are measured

- Benchmark: `TextMateLexerPerformanceTest` in the module `intellij.textmate.tests`.
- The run needs `-Didea.performance.tests=true`. The flag enables `@PerformanceUnitTest` classes and hides every other test.
- Every number is the median of three runs on one machine. The case noise is about 5 %.
- `testPerformanceNoCache` is the control case. It must stay within about 2 % across a comparison.
- `testPerformancePowerShell` wires the matcher as `TextMateSyntaxHighlighterFactory` wires it, so it tracks the editor.

Example command:

```bash
./community/tools/bt.cmd --module intellij.textmate.tests \
  --filter 'org.jetbrains.plugins.textmate.language.syntax.TextMateLexerPerformanceTest#testPerformancePowerShell' \
  --no-cache -- --test_arg=--jvm_flag=-Didea.performance.tests=true --test_output=all
```

## Background: IJPL-255461 (September 2026)

A JFR record of a 12 000-line PowerShell file showed that only about 60 % of the lexer time went
to the regex engine. The rest was bookkeeping in the caches around the matcher, plus objects the
lexer built and dropped for every token. Four changes removed that bookkeeping. The details and
the profile are in the first comment of
[IJPL-255461](https://youtrack.jetbrains.com/issue/IJPL-255461).

Three ideas were measured there and rejected. Do not retry them without a new profile:

- Skip the state object when a child pattern does not match. The premise was wrong: TextMate
  matches with a regex search, so most child patterns match somewhere later in the line.
- Intern the not-matched state per rule. Flat on time, and it retains one state per node.
- A same-thread Caffeine executor. Inside the noise.

## Changes

<!-- One section per commit. Filled in as the commits land. -->

### The line hash is computed once per line (October 2026)

**What the code did.** The match-rule cache keys a lookup by the rule, the offset, the scope, and
the line (`TextMateMatchRuleCacheKey` in `TextMateCachingSyntaxMatcherCore.kt`). Its `hashCode`
called `TextMateStringImpl.hashCode`, which recomputed `bytes.contentHashCode()` on every call.

**Why it was slow.** The lexer calls `matchRule` once per step of `parseLine`, so a line of N
bytes with M steps hashed N×M bytes. The cost is quadratic in the line length. IJPL-255461 named
this cost as the next place to look.

**The change.** `TextMateStringImpl` computes the content hash on the first `hashCode` call and
keeps it, with the 0-as-absent convention of `String.hashCode`. The bytes are immutable, so the
hash cannot go stale. The first, eager variant hashed every string at creation. It was discarded:
a capture rule re-encodes a line prefix into a new string for each capture, and most of those
strings never reach a cache key.

**Measured effect** (best attempt.min of 3 runs / median of the 3 run medians):

| Case | Before | After |
|---|---|---|
| `testPerformanceLongLines` | 645 / 690 ms | 486 / 515 ms (−25 %) |
| `testPerformancePowerShell` | 1073 / 1386 ms | 1206 / 1402 ms (noise) |
| `testPerformance` | 285 / 424 ms | 289 / 317 ms (noise) |
| `testPerformanceNoCache` (control) | 9791 / 14473 ms | 6273 / 12061 ms (noise) |

The gain shows only on the long-line case, as the quadratic model predicts. The average line of
`EditorImpl.java` is short, so the other cases stay inside the noise.

### A byte offset converts to a char offset without a scan from zero (October 2026)

**What the code did.** `TextMateStringImpl.charRangeByByteRange` counted the UTF-16 units from
byte 0 up to the start of the range on every call. The lexer converts a range for every token,
for every capture group, and for every end or while match.

**Why it was slow.** Each conversion cost O(start offset). A line with M tokens paid O(line × M),
so the cost is quadratic in the line length, like the hash in the previous section.

**The change.** Two parts:

- An ASCII fast path. The string checks once whether every byte is ASCII. When it is, a char
  offset equals the byte offset and no scan runs. Most code lines are pure ASCII.
- An anchor for the non-ASCII case. The string remembers the last converted start offset as a
  `(byte offset, char offset)` pair. A later query counts only from the anchor. The lexer walks
  a line left to right, so the count covers the short span since the previous token. A query
  left of the anchor falls back to a count from zero. The anchor is unsynchronized; only the
  thread that lexes the line converts offsets, and a comment in the class states that contract.

**Measured effect** (best attempt.min of 3 runs / median of the 3 run medians):

| Case | Before | After |
|---|---|---|
| `testPerformanceLongLines` | 486 / 515 ms | 275 / 277 ms (−43 %) |
| `testPerformancePowerShell` | 1206 / 1402 ms | 1123 / 1144 ms (−7 %) |
| `testPerformance` | 289 / 317 ms | 291 / 423 ms (noise) |
| `testPerformanceNoCache` (control) | 6273 / 12061 ms | 6939 / 16121 ms (noise) |

The long-line case drops by almost half, and even `testPerformancePowerShell` gains a little,
because the fast path removes the scans on every line. The control case swings by more than
30 % between runs in every measurement set, so its movement here carries no signal.

### The regex cache has no expiry by time (December 2026)

**What the code did.** `CaffeineCachingRegexProvider` kept the compiled regexes in a Caffeine cache with
`maximumSize(1000)` and `expireAfterAccess(1 min)`. The matcher reads the cache once per child rule
per lexer step.

**Why it was slow.** The expiry policy reads the clock, checks the expiry and writes the access time on each read.
IJPL-263626 shows the cost in JetBrains Light. A synchronous open of `FileEditorManagerImpl.kt` (3260 lines) waits
for the first lex of the file. The IDE spends 1.5 to 4.7 s in that lex. In a test JVM the same lex takes about 2 s
with `-Xint`. So the slow IDE lex is probably interpreted code shortly after the start.
A JFR profile of that `-Xint` lex gives 14 % to the Caffeine bookkeeping and 11 % to joni.
An idle minute also expired every regex, and the next lex compiled them again.

**The change.** The size bound alone limits the cache. The removal listener still closes an evicted facade.

**Measured effect** (`testPerformanceKotlinFirstLex`, three runs). The `-Xint` row is the first lex in a new JVM.
It is measured outside the benchmark, because the benchmark framework does not start with `-Xint`.

| Case | Before | After |
|---|---|---|
| first attempt, JIT on (warmup.attempt) | 157 to 184 ms | 129 to 131 ms (−20 %) |
| attempt.median, JIT on | 30 to 33 ms | 25 to 27 ms (−17 %) |
| first lex, `-Xint` | 1986 to 2045 ms | 1434 to 1448 ms (−28 %) |

Three ideas were measured and rejected for this case:

- A `ConcurrentHashMap` regex cache: −35 % with `-Xint`, but it has no size bound.
- The SLRU regex provider of the core: −25 % with `-Xint`, and it takes one global lock for each read.
- A same-thread Caffeine executor, a lazy `TextMateLexerState` hash, and an index loop over the child rules.
  All three stay inside the noise.

### The matcher searches the child rules of a node from a compiled form (December 2026)

**What the code did.** `TextMateSyntaxMatcherImpl.matchRule` walked the child rules of a node on each lexer step.
It searched each child pattern from the current offset, and it walked each grouping child with a recursive call.
On `FileEditorManagerImpl.kt`, 10 014 steps made 152 821 regex calls.
The match-rule cache had a hit rate of 19 %.

**Why it was slow.** Most searches repeated an earlier search of the same line.
A search from an earlier offset that found no match, or a match after the new offset, gives the same result.
`RememberingLastMatchRegexFactory` knows this rule, but each call still went through the regex provider.
With `-Xint`, the provider, the recursion and the state objects took more time than joni.

**The change.** It has these parts:

- `TextMateCompiledRule` holds the child rules of a node in a flat form.
  It inlines the grouping children, keeps the fold of each group, and gives each distinct pattern one slot.
  A per-thread search cache keeps the last search of each slot for the current line.
  The cache uses the reuse rule above. A `\G` or `\A` pattern needs the same start and the same flags.
- A `\K` pattern reuses a match only for the same start. `RememberingLastMatchRegexFactory` had the same error.
- `RegexFirstBytes` finds the bytes that can start a match from the pattern text.
  When the line holds none of them, the matcher gives no match without joni.
- `LiteralAlternation` searches the patterns `(a|b)`, `(?:a|b)` and `\b(a|b)\b` of ASCII literals without joni.
  The keyword and operator lists of most grammars have this form.
- The IDE wiring drops the match-rule cache. A miss is now cheaper than a lookup.
- The editor perf cases follow the new IDE wiring.

The token dumps of 9 grammar samples stay the same at each commit.

**Measured effect** on `FileEditorManagerImpl.kt`, thread CPU of one lex, median of three JVMs.
"Before" has the regex cache change of the previous section:

| Case | Before | After |
|---|---|---|
| first lex, `-Xint` | 1451 ms | 409 ms (−72 %) |
| first lex, JIT on | 121 ms | 66 ms (−45 %) |
| warm lex, JIT on | 22 ms | 6 ms (−73 %) |

`TextMateLexerPerformanceTest`, median of the attempt.median of three runs. The editor cases use the new wiring after the change.
The PowerShell, long-line and Java cases swing by about 25 % between runs:

| Case | Before | After |
|---|---|---|
| `testPerformance` | 215 ms | 189 ms |
| `testPerformanceSlruCache` | 297 ms | 239 ms |
| `testPerformanceCaffeineRegexFactoryCache` | 426 ms | 238 ms |
| `testPerformanceNoCache` | 6207 ms | 2301 ms |
| `testPerformancePowerShell` | 1229 ms | 761 ms |
| `testPerformanceLongLines` | 337 ms | 221 ms |
| `testPerformanceKotlinFirstLex` | 22 ms | 4 ms |

**The part of each change.** Each row removes one part from the whole change and measures the first lex of
`FileEditorManagerImpl.kt` again. The whole change gives 409 ms with `-Xint`, 66 ms with JIT and 6 ms warm:

| Removed part | `-Xint` | JIT | warm |
|---|---|---|---|
| the compiled form, with the filter and the literal search | 1505 ms | 118 ms | 24 ms |
| `RegexFirstBytes` | 583 ms | 74 ms | 8 ms |
| `LiteralAlternation` | 815 ms | 84 ms | 10 ms |
| the `(a\|b)` form of `LiteralAlternation` | 510 ms | 72 ms | 6 ms |
| the match-rule cache drop of the IDE wiring | 517 ms | 74 ms | 6 ms |
| no expiry of the regex cache | 432 ms | 69 ms | 6 ms |

The regex cache change also gives `testPerformancePowerShell` 1002 ms -> 761 ms.

Ideas that were measured or examined and rejected:

- Flatten the groups into one list. The fold of each group can choose another match, so the tokens change.
- Keep the regex facades in the compiled rule. The provider can close a facade after `withRegex`.
- Drop the match-rule cache before the other changes. The gain was inside the noise.
- A first-byte filter for `(?i)` patterns. PowerShell needs it, but case folding makes the analysis larger. It is left for later.
