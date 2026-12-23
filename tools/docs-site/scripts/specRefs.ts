// The reference check and the style check of the specs of a site. The spec roots, the spec style, and the template
// sections come from `specs` of the site config. The prose docs are the guides, the explainers, the extra folders, the
// decisions (the designs of the archived changes with an `x-topic`), and the extra docs of `docs`.
//
// The reference rules apply to every site:
//   - targets: the `targets:` frontmatter list of a spec is not empty, and each entry names an existing file. An entry
//     is relative to the folder of the spec, or to the repository root in an OpenSpec root. An entry with `*` or `?`
//     is a glob.
//   - test-link: each `[@test]` link of a spec names an existing file, on the same base as a target.
//   - test-name: each test name in parentheses after a `[@test]` path is a test that the file declares (testNames.ts).
//   - link, anchor: each relative `.md` link of a spec or a prose doc names an existing file, and its `#anchor` names
//     a heading of that file by its GitHub slug.
//   - proposal: a section whose heading ends with ` (Proposed)` holds no `[@test]` line, and a spec names it in quotes
//     only with the mark (specProposals.ts). The rule reads each spec of the config, and no delta.
//   - backlink: each `// @spec <path>` line of a Kotlin or Java file under `sourceRoots` names an existing file, by its
//     path from the repository root. A config without `sourceRoots` reads no source.
// The style rules apply when `specs.style` is `plain-1`, to each spec that declares `style: plain-1`:
//   - sentence: a sentence has at most 25 words. The words of ASD-STE100 for a descriptive sentence. The prose check
//     splits and counts the same way (sentences.ts): a code span is one word, and a link target is no word.
//   - requirement: a list item under `## Requirements` has at most 20 words in each sentence, unless
//     `specs.requirementBudget` is false.
//   - section: each `##` heading is one of `specs.templateSections`, when the site gives them.
//   - style: each spec of a suffix root declares `style: plain-1`.
// The OpenSpec rules apply to each spec of an OpenSpec root (`specs.openspec`), with the style `openspec-1`:
//   - style: the spec declares `style: openspec-1`.
//   - sentence: as for `plain-1`.
//   - requirement: the text of a requirement, between its `###` heading and its first `####` scenario, has at most 20
//     words in each sentence, and it holds no `[@test]` line and no table.
//   - heading: each `###` heading under `## Requirements` is `Requirement: <Group>: <behaviour>` and unique in the
//     spec, and the requirements of one group stand together.
//   - group: the slug of a group is not the slug of a `##` heading. A link `#<group slug>` names the first
//     requirement of the group.
//   - section: each `##` heading is one of `specs.openspec.templateSections`.
// A delta spec of an active change gets the test-link, link, sentence, requirement and heading rules. It has no
// frontmatter. Its links resolve from the folder of its main spec, because the archive copies the text there.
// The structure rules of OpenSpec itself, such as a Purpose, a SHALL or MUST, and a scenario, belong to the CLI.
// The scan is broken when an OpenSpec root has no `config.yaml`, when it finds no spec of a root whose `specs/` holds a
// `spec.md`, or when it finds no spec and the site has a suffix root. So an OpenSpec root with its `config.yaml` and no
// spec passes.
//
// The check is one owner for two callers: the `check` script of a site, and the gate of a site, which runs on bun
// without node_modules. So it imports nothing from npm. It throws with every finding.

import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs'
import { basename, dirname, join, relative, resolve, sep } from 'node:path'
import { lineAt } from './lineIndex.ts'
import { contentDir, isMainModule, openspecArchiveDesigns, openspecDeltaFiles, posixRelative, repoRoot, runCheck, SPEC_SKIP_DIRS, specFiles, walkFiles } from './paths.ts'
import { countWords, type LinedText, normalize, splitSentences } from './sentences.ts'
import { readSourceFile } from './sourceCache.ts'
import { proposalFindings } from './specProposals.ts'
import type { SiteConfig } from './siteConfig.ts'
import { OPENSPEC_SPEC_FILE, requirementGroup } from './sourcePaths.ts'
import { declaresTest, testLinkNames } from './testNames.ts'

/** The part of the site config that the check reads. The backlink rule reads the sources of `sourceRoots`, when it is given. */
export type SpecRefsConfig = Pick<SiteConfig, 'contentRoot' | 'docs' | 'specs'> & Partial<Pick<SiteConfig, 'sourceRoots'>>

/** The style version of a spec that the style rules check. See `community/.ai/spec/SPEC_GUIDE.md`. */
export const PLAIN_STYLE = 'plain-1'

/** The style of a spec of an OpenSpec root. See `community/.ai/spec/SPEC_GUIDE.md`, section "OpenSpec roots". */
export const OPENSPEC_STYLE = 'openspec-1'

/** The `##` sections of a delta spec whose `###` headings are requirements. */
const REQUIREMENTS_SECTION = /^(?:(?:ADDED|MODIFIED|REMOVED|RENAMED) )?Requirements$/

/** The most words in a descriptive sentence of a `plain-1` spec. The limit of ASD-STE100. */
export const MAX_SENTENCE_WORDS = 25

/** The most words in a requirement sentence of a `plain-1` spec. */
export const MAX_REQUIREMENT_WORDS = 20

/** One spec that the check read. */
export interface CheckedSpec {
  /** The spec id, for example `composition` (`specIdOfRepoPath`). */
  id: string
  /** The repository-relative POSIX path. */
  path: string
}

/** What the check read. */
export interface SpecRefs {
  specs: CheckedSpec[]
  /** The repository-relative POSIX paths of the prose docs, sorted. */
  proseDocs: string[]
  /** The repository-relative POSIX paths of the existing files that a markdown link names, sorted. */
  linkTargets: string[]
}

/** One sentence of a spec, with the line of its first character. The text has each code span compacted and each link target removed. */
export interface SpecSentence {
  line: number
  text: string
  wordCount: number
}

const TEST_LINK = /\[@test]\s*\(?([^\s)]+)\)?/g

/** A `// @spec <path>` backlink of a source line: group 1 is the path from the repository root. */
const BACKLINK = /^[ \t]*\/\/\s*@spec\s+(\S+)/gm

/** The extensions of the sources whose backlinks the check reads. */
const BACKLINK_SOURCES: readonly string[] = ['.kt', '.java']

/** A relative markdown link to a `.md` file, or a same-document anchor: group 1 is the path, group 2 the anchor. */
const MARKDOWN_LINK = /]\(([^)#\s]*\.md)?(?:#([^)\s]*))?\)/g

/** A table header separator such as `|---|---|`. */
const TABLE_RULE = /^\|?[\s:|-]+\|?$/

const LIST_MARKER = /^(?:[-*+]|\d+\.)\s+/

function lines(text: string): string[] {
  return text.split(/\r\n|\n|\r/)
}

/**
 * Converts a path glob to a regex: a single star matches inside one path segment, a double star also crosses segments,
 * and a double star with a slash can match no directory.
 */
export function globToRegex(glob: string): RegExp {
  let pattern = '^'
  let i = 0
  while (i < glob.length) {
    if (glob.startsWith('**/', i)) {
      pattern += '(?:.*/)?'
      i += 3
    }
    else if (glob.startsWith('**', i)) {
      pattern += '.*'
      i += 2
    }
    else if (glob[i] === '*') {
      pattern += '[^/]*'
      i += 1
    }
    else if (glob[i] === '?') {
      pattern += '[^/]'
      i += 1
    }
    else {
      pattern += glob[i].replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
      i += 1
    }
  }
  return new RegExp(`${pattern}$`)
}

/** The GitHub slug of a heading: lower case, letters, digits, `-` and `_` kept, each space a hyphen. */
export function headingSlug(heading: string): string {
  let slug = ''
  for (const c of heading.toLowerCase()) {
    if (/[\p{L}\p{Nd}_-]/u.test(c)) {
      slug += c
    }
    else if (c === ' ') {
      slug += '-'
    }
  }
  return slug
}

/** The index of the closing `---` line of the frontmatter, or -1 when the text has no frontmatter block. */
function frontmatterEnd(all: readonly string[]): number {
  if (all[0]?.trim() !== '---') {
    return -1
  }
  const end = all.slice(1).findIndex(line => line.trim() === '---')
  return end < 0 ? -1 : end + 1
}

/** The `targets` list of the frontmatter, each entry with its 1-based line, or null when the file has no frontmatter. */
export function frontmatterTargets(text: string): { target: string, line: number }[] | null {
  const all = lines(text)
  const end = frontmatterEnd(all)
  if (end < 0) {
    return null
  }
  const targets: { target: string, line: number }[] = []
  let inTargets = false
  for (let index = 1; index < end; index++) {
    const trimmed = all[index].trim()
    if (trimmed === 'targets:') {
      inTargets = true
    }
    else if (inTargets && trimmed.startsWith('- ')) {
      targets.push({ target: trimmed.slice(2).trim(), line: index + 1 })
    }
    else if (inTargets && trimmed.length > 0) {
      inTargets = false
    }
  }
  return targets
}

/** The `style` field of the frontmatter, or null when the file declares none. */
export function frontmatterStyle(text: string): string | null {
  const all = lines(text)
  const end = frontmatterEnd(all)
  if (end < 0) {
    return null
  }
  for (const line of all.slice(1, end)) {
    if (line.startsWith(' ') || line.startsWith('\t')) {
      continue
    }
    const colon = line.indexOf(':')
    if (colon >= 0 && line.slice(0, colon).trim() === 'style') {
      const value = line.slice(colon + 1).trim().replace(/^["']+|["']+$/g, '')
      return value.length > 0 ? value : null
    }
  }
  return null
}

/** Where a sentence stands in a spec, for the rule that takes it. */
export interface SentencePlace {
  /** True for the text of an OpenSpec requirement: between its `###` heading and its first `####` scenario. */
  inRequirementText: boolean
  /** True for the cell of a table row. */
  isTableCell: boolean
}

/**
 * The sentences of a spec that `accept` takes, each with the line of its first character.
 *
 * Skips what a word budget cannot judge: the frontmatter, fenced code, headings, and `[@test]` inventory lines. Each
 * cell of a table row is its own block. Soft-wrapped lines join back into one block first, because a markdown sentence
 * wraps across lines, and a count per line measures the wrapping, not the prose. Then the prose check splits and
 * counts the block (sentences.ts).
 */
export function sentencesOf(text: string, accept: (section: string, isListItem: boolean, place: SentencePlace) => boolean): SpecSentence[] {
  const all = lines(text)
  const end = frontmatterEnd(all)
  let index = end < 0 ? 0 : end + 1

  const sentences: SpecSentence[] = []
  let block: LinedText = { text: '', lines: [] }
  let blockIsListItem = false
  let blockPlace: SentencePlace = { inRequirementText: false, isTableCell: false }
  let section = ''
  let inRequirementText = false
  let inFence = false

  const flush = (): void => {
    const joined = block
    block = { text: '', lines: [] }
    if (joined.text.trim().length === 0 || !accept(section, blockIsListItem, blockPlace)) {
      return
    }
    for (const { text: sentenceText, line } of splitSentences(normalize(joined))) {
      sentences.push({ line, text: sentenceText, wordCount: countWords(sentenceText) })
    }
  }

  const append = (lineNumber: number, content: string, isListItem: boolean, isTableCell: boolean = false): void => {
    if (block.text.length === 0) {
      blockIsListItem = isListItem
      blockPlace = { inRequirementText, isTableCell }
    }
    else {
      block.text += ' '
      block.lines.push(lineNumber)
    }
    block.text += content
    block.lines.push(...Array.from({ length: content.length }, () => lineNumber))
  }

  for (; index < all.length; index++) {
    const trimmed = all[index].trim()
    if (trimmed.startsWith('```')) {
      flush()
      inFence = !inFence
    }
    else if (inFence) {
      // fenced code is not prose
    }
    else if (trimmed.startsWith('## ')) {
      flush()
      section = trimmed.slice('## '.length).trim()
      inRequirementText = false
    }
    else if (trimmed.startsWith('### ')) {
      flush()
      inRequirementText = REQUIREMENTS_SECTION.test(section)
    }
    else if (trimmed.length === 0 || trimmed.startsWith('#') || trimmed.startsWith('[@test]')) {
      flush()
      if (trimmed.startsWith('#')) {
        inRequirementText = false
      }
    }
    else if (trimmed.startsWith('|')) {
      flush()
      if (!TABLE_RULE.test(trimmed)) {
        for (const cell of trimmed.replace(/^\|+|\|+$/g, '').split('|')) {
          append(index + 1, cell.trim(), false, true)
          flush()
        }
      }
    }
    else if (LIST_MARKER.test(trimmed)) {
      flush()
      append(index + 1, trimmed.replace(LIST_MARKER, ''), true)
    }
    else {
      append(index + 1, trimmed, false)
    }
  }
  flush()
  return sentences
}

/** Every prose sentence of a spec. */
export function proseSentences(text: string): SpecSentence[] {
  return sentencesOf(text, () => true)
}

/**
 * The sentences of the list items under `## Requirements`. Only a list item is a requirement. The prose and the tables
 * of the section explain the requirements and take the sentence budget.
 */
export function requirementSentences(text: string): SpecSentence[] {
  return sentencesOf(text, (section, isListItem) => section === 'Requirements' && isListItem)
}

/**
 * The sentences of the requirement texts of an OpenSpec spec or delta: the prose and the list items between a
 * requirement heading and its first scenario. A table cell takes the sentence budget, as in a `plain-1` spec.
 */
export function openspecRequirementSentences(text: string): SpecSentence[] {
  return sentencesOf(text, (_section, _isListItem, place) => place.inRequirementText && !place.isTableCell)
}

/** One finding of the heading rules of an OpenSpec spec, with its 1-based line. */
interface LineFinding {
  line: number
  rule: string
  message: string
}

/**
 * The heading, group and requirement-text findings of an OpenSpec spec or delta. `sections` is null for a delta,
 * whose sections are the delta operations, and the set of the template sections for a main spec. The requirements of a
 * group stand together in each section: a delta can modify one requirement of a group and add another.
 */
export function openspecStructureFindings(text: string, sections: ReadonlySet<string> | null): LineFinding[] {
  const all = lines(text)
  const end = frontmatterEnd(all)
  const findings: LineFinding[] = []
  const sectionSlugs = new Map<string, number>()
  const groupSlugs = new Map<string, { group: string, line: number }>()
  const names = new Map<string, number>()
  const closedGroups = new Set<string>()
  let currentGroup: string | null = null
  let section = ''
  let inRequirementText = false
  let inFence = false
  for (let index = end < 0 ? 0 : end + 1; index < all.length; index++) {
    const line = all[index]
    const trimmed = line.trim()
    const lineNumber = index + 1
    if (trimmed.startsWith('```')) {
      inFence = !inFence
      continue
    }
    if (inFence) {
      continue
    }
    if (line.startsWith('## ')) {
      section = line.slice('## '.length).trim()
      inRequirementText = false
      closedGroups.clear()
      currentGroup = null
      sectionSlugs.set(headingSlug(section), lineNumber)
      if (sections !== null && !sections.has(section)) {
        findings.push({ line: lineNumber, rule: 'section', message: `'${section}' is not a template section; use one of ${[...sections].join(', ')}, or fold the content into the section that owns it` })
      }
      continue
    }
    if (line.startsWith('### ') && REQUIREMENTS_SECTION.test(section)) {
      const heading = line.slice('### '.length).trim()
      inRequirementText = true
      const group = requirementGroup(heading)
      if (!heading.startsWith('Requirement: ') || group === null) {
        findings.push({ line: lineNumber, rule: 'heading', message: `'${heading}' is not 'Requirement: <Group>: <behaviour>'` })
        continue
      }
      const first = names.get(heading)
      if (first !== undefined) {
        findings.push({ line: lineNumber, rule: 'heading', message: `'${heading}' repeats the requirement of line ${first}; give each requirement its own name` })
      }
      else {
        names.set(heading, lineNumber)
      }
      if (group !== currentGroup) {
        if (closedGroups.has(group)) {
          findings.push({ line: lineNumber, rule: 'heading', message: `the requirements of the group '${group}' stand apart; move them together` })
        }
        if (currentGroup !== null) {
          closedGroups.add(currentGroup)
        }
        currentGroup = group
      }
      const slug = headingSlug(group)
      if (!groupSlugs.has(slug)) {
        groupSlugs.set(slug, { group, line: lineNumber })
      }
      continue
    }
    if (trimmed.startsWith('#')) {
      inRequirementText = false
      continue
    }
    if (inRequirementText && trimmed.startsWith('[@test]')) {
      findings.push({ line: lineNumber, rule: 'requirement', message: 'a [@test] line stands in the text of a requirement; put it under the last step of the scenario that the test proves' })
    }
    else if (inRequirementText && trimmed.startsWith('|')) {
      findings.push({ line: lineNumber, rule: 'requirement', message: 'a table stands in the text of a requirement; put it into the body of a scenario' })
      inRequirementText = false
    }
  }
  for (const [slug, { group, line }] of groupSlugs) {
    if (sectionSlugs.has(slug)) {
      findings.push({ line, rule: 'group', message: `the group '${group}' has the slug of the section on line ${sectionSlugs.get(slug)}, so '#${slug}' is ambiguous; rename the group` })
    }
  }
  return findings.sort((a, b) => a.line - b.line)
}

/** The subdirectories and the files of one directory, as absolute paths. */
interface DirectoryEntries {
  dirs: string[]
  files: string[]
}

/** The entries of each directory that a glob read, by its absolute path. Many globs of the specs share a directory. */
const directoryEntries = new Map<string, DirectoryEntries>()

function entriesOf(dir: string): DirectoryEntries {
  let entries = directoryEntries.get(dir)
  if (entries === undefined) {
    entries = { dirs: [], files: [] }
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const path = join(dir, entry.name)
      // a symbolic link to a directory is not entered, as a Java file walk does not follow it
      if (entry.isDirectory()) {
        entries.dirs.push(path)
      }
      else if (entry.isFile() || (entry.isSymbolicLink() && existsSync(path) && statSync(path).isFile())) {
        entries.files.push(path)
      }
    }
    directoryEntries.set(dir, entries)
  }
  return entries
}

/** True when a file under `dir` matches `regex` by its POSIX path below `base`. */
function anyFileMatches(dir: string, base: string, regex: RegExp): boolean {
  const { dirs, files } = entriesOf(dir)
  for (const file of files) {
    if (regex.test(relative(base, file).split(sep).join('/'))) {
      return true
    }
  }
  return dirs.some(child => anyFileMatches(child, base, regex))
}

/**
 * True when `reference`, relative to the folder `specDir`, names at least one existing file. A reference with `*` or
 * `?` is a glob: the segments before the first wildcard name the directory to walk, and the rest matches the paths
 * below it.
 */
export function resolvesReference(specDir: string, reference: string): boolean {
  if (!reference.includes('*') && !reference.includes('?')) {
    return existsSync(resolve(specDir, reference))
  }
  const segments = reference.split('/')
  const firstWildcard = segments.findIndex(segment => segment.includes('*') || segment.includes('?'))
  const dir = resolve(specDir, ...segments.slice(0, firstWildcard))
  if (!existsSync(dir) || !statSync(dir).isDirectory()) {
    return false
  }
  return anyFileMatches(dir, dir, globToRegex(segments.slice(firstWildcard).join('/')))
}

/** The heading slugs of a markdown file. A line in a fenced block is not a heading. */
function headingSlugs(text: string): Set<string> {
  const slugs = new Set<string>()
  let inFence = false
  for (const line of lines(text)) {
    if (line.trimStart().startsWith('```')) {
      inFence = !inFence
    }
    if (inFence || !line.startsWith('#')) {
      continue
    }
    const heading = line.replace(/^#+/, '').trim()
    slugs.add(headingSlug(heading))
    // a link to the group of an OpenSpec requirement names its first requirement
    const group = line.startsWith('### ') ? requirementGroup(heading) : null
    if (group !== null) {
      slugs.add(headingSlug(group))
    }
  }
  return slugs
}

function entries(dir: string, suffix: string): string[] {
  return existsSync(dir) ? readdirSync(dir).filter(entry => entry.endsWith(suffix)).sort() : []
}

/**
 * The absolute paths of the prose docs: the guides, the explainers, the extra folders, the designs of the archived
 * changes of the OpenSpec roots, and the extra docs. A design counts when its `.openspec.yaml` names an `x-topic`. A
 * design without one wrote its relative links for the folder of the active change, before the archive moved it.
 */
export function proseDocFiles(config: SpecRefsConfig, root: string = repoRoot): string[] {
  const content = contentDir(config, root)
  const { guides, explainers, extraFolders = [], extraReadmes } = config.docs
  const files = new Set<string>()
  for (const folder of [guides, explainers, ...extraFolders]) {
    for (const entry of entries(join(content, folder), '.md')) {
      files.add(join(content, folder, entry))
    }
  }
  for (const { file, topic } of openspecArchiveDesigns(config, root)) {
    if (topic !== null) {
      files.add(file)
    }
  }
  for (const path of extraReadmes) {
    const file = join(content, path)
    if (existsSync(file) && statSync(file).isFile()) {
      files.add(file)
    }
  }
  return [...files].sort()
}

/** Reads the specs and the prose docs and returns what they read and every finding, as `<path>:<line>: <rule>: <text>`. */
export function specRefFindings(config: SpecRefsConfig, root: string = repoRoot): SpecRefs & { findings: string[] } {
  const texts = new Map<string, string>()
  const text = (file: string): string => {
    let result = texts.get(file)
    if (result === undefined) {
      result = readFileSync(file, 'utf8')
      texts.set(file, result)
    }
    return result
  }
  const slugs = new Map<string, Set<string>>()
  const slugsOf = (file: string): Set<string> => {
    let result = slugs.get(file)
    if (result === undefined) {
      result = headingSlugs(text(file))
      slugs.set(file, result)
    }
    return result
  }
  const path = (file: string): string => posixRelative(root, file)

  const files = specFiles(config, root)
  const proseDocs = proseDocFiles(config, root).filter(file => !files.some(spec => spec.file === file))
  const findings: string[] = []
  // an OpenSpec root proves its path by its config.yaml, so a root with no spec yet is no broken scan. A spec.md under
  // its specs/ that the scan did not give is a broken scan. A suffix root proves its path only by a spec.
  const openspecRoots = config.specs.openspec?.roots ?? []
  for (const openspecRoot of openspecRoots) {
    if (!existsSync(join(root, openspecRoot, 'config.yaml'))) {
      findings.push(`${openspecRoot}: no config.yaml; the path names no OpenSpec root, so the scan is broken`)
      continue
    }
    const specsDir = join(root, openspecRoot, 'specs')
    if (!files.some(({ file }) => file.startsWith(specsDir + sep))) {
      let missed = 0
      walkFiles(specsDir, entry => entry.startsWith('.'), (file) => {
        if (basename(file) === OPENSPEC_SPEC_FILE) {
          missed++
        }
      })
      if (missed > 0) {
        findings.push(`${openspecRoot}: specs/ holds ${missed} ${OPENSPEC_SPEC_FILE} file(s), and the scan found no spec; the scan is broken`)
      }
    }
  }
  if (files.length === 0 && (config.specs.roots.length > 0 || openspecRoots.length === 0)) {
    findings.push(`${[...openspecRoots, ...config.specs.roots].join(', ')}: no spec file; the scan is broken`)
  }
  if (proseDocs.length === 0) {
    findings.push(`${config.docs.guides}: no guide, explainer, decision or extra doc; the scan is broken`)
  }

  const linkTargets = new Set<string>()
  // a link resolves from `base`: the folder of the file, or the folder of the main spec of a delta
  const markdownLinks = (file: string, base: string = dirname(file)): void => {
    const source = text(file)
    for (const match of source.matchAll(MARKDOWN_LINK)) {
      const link = match[1] ?? ''
      const anchor = match[2] ?? ''
      if (link.includes('://')) {
        continue
      }
      const at = `${path(file)}:${lineAt(source, match.index)}`
      const target = link.length === 0 ? file : resolve(base, link)
      if (!existsSync(target)) {
        findings.push(`${at}: link: '${link}' points to a missing file`)
        continue
      }
      linkTargets.add(path(target))
      if (anchor.length > 0 && target.endsWith('.md') && !slugsOf(target).has(anchor)) {
        findings.push(`${at}: anchor: '${link}#${anchor}' names no heading of ${path(target)}`)
      }
    }
  }

  const testLinks = (file: string, base: string): void => {
    const source = text(file)
    const seen = new Set<string>()
    for (const match of source.matchAll(TEST_LINK)) {
      const link = match[1].replace(/[),.]+$/, '')
      if (!seen.has(link)) {
        seen.add(link)
        if (!resolvesReference(base, link)) {
          findings.push(`${path(file)}:${lineAt(source, match.index)}: test-link: [@test] '${link}' matches no existing file`)
        }
      }
      const names = testLinkNames(source, match.index + match[0].length)
      const target = resolve(base, link)
      // a path that names no file, or a glob, has the test-link finding or names no test
      if (names.length === 0 || !existsSync(target) || !statSync(target).isFile()) {
        continue
      }
      for (const name of names) {
        if (!declaresTest(target, text(target), name)) {
          findings.push(`${path(file)}:${lineAt(source, match.index)}: test-name: [@test] '${link}' names '${name}', which that file declares nowhere; rename the link, or write the test`)
        }
      }
    }
  }

  const sentenceBudget = (file: string, source: string, requirements: SpecSentence[]): void => {
    for (const { line, text: sentenceText, wordCount } of proseSentences(source)) {
      if (wordCount > MAX_SENTENCE_WORDS) {
        findings.push(`${path(file)}:${line}: sentence: ${wordCount} words exceed the ${MAX_SENTENCE_WORDS}-word budget; split it: "${sentenceText.slice(0, 90)}…"`)
      }
    }
    for (const { line, text: sentenceText, wordCount } of requirements) {
      if (wordCount > MAX_REQUIREMENT_WORDS) {
        findings.push(`${path(file)}:${line}: requirement: ${wordCount} words exceed the ${MAX_REQUIREMENT_WORDS}-word budget; split it: "${sentenceText.slice(0, 90)}…"`)
      }
    }
  }

  const openspecSections = config.specs.openspec === undefined ? null : new Set(config.specs.openspec.templateSections)
  const plain = config.specs.style === PLAIN_STYLE
  const sections = config.specs.templateSections === null ? null : new Set(config.specs.templateSections)
  const requirementBudget = config.specs.requirementBudget ?? true
  for (const { file, rootPaths } of files) {
    const source = text(file)
    // a path of a spec of an OpenSpec root is from the repository root, because the archive moves the text of a delta
    const base = rootPaths ? root : dirname(file)
    const targets = frontmatterTargets(source)
    if (targets === null) {
      findings.push(`${path(file)}:1: targets: the spec has no YAML frontmatter`)
    }
    else if (targets.length === 0) {
      findings.push(`${path(file)}:1: targets: the frontmatter declares no targets`)
    }
    else {
      for (const { target, line } of targets) {
        if (!resolvesReference(base, target)) {
          findings.push(`${path(file)}:${line}: targets: '${target}' matches no existing file`)
        }
      }
    }

    testLinks(file, base)
    markdownLinks(file)

    if (rootPaths) {
      if (frontmatterStyle(source) !== OPENSPEC_STYLE) {
        findings.push(`${path(file)}:1: style: a spec of an OpenSpec root declares 'style: ${OPENSPEC_STYLE}'; see community/.ai/spec/SPEC_GUIDE.md, section "OpenSpec roots"`)
      }
      sentenceBudget(file, source, openspecRequirementSentences(source))
      for (const { line, rule, message } of openspecStructureFindings(source, openspecSections)) {
        findings.push(`${path(file)}:${line}: ${rule}: ${message}`)
      }
      continue
    }
    if (!plain) {
      continue
    }
    if (frontmatterStyle(source) !== PLAIN_STYLE) {
      findings.push(`${path(file)}:1: style: a spec of a suffix root declares 'style: ${PLAIN_STYLE}'; see community/.ai/spec/SPEC_GUIDE.md 'Writing Style'`)
      continue
    }
    sentenceBudget(file, source, requirementBudget ? requirementSentences(source) : [])
    if (sections !== null) {
      let inFence = false
      for (const [index, line] of lines(source).entries()) {
        if (line.trimStart().startsWith('```')) {
          inFence = !inFence
        }
        if (inFence || !line.startsWith('## ')) {
          continue
        }
        const heading = line.slice('## '.length).trim()
        if (!sections.has(heading)) {
          findings.push(`${path(file)}:${index + 1}: section: '${heading}' is not a template section; use one of ${[...sections].join(', ')}, or fold the content into the section that owns it`)
        }
      }
    }
  }

  // a delta has no frontmatter, and its text lands in the main spec: its paths are from the repository root, and its
  // links resolve from the folder of the main spec
  for (const { file, capabilityDir } of openspecDeltaFiles(config, root)) {
    const source = text(file)
    testLinks(file, root)
    markdownLinks(file, capabilityDir)
    sentenceBudget(file, source, openspecRequirementSentences(source))
    for (const { line, rule, message } of openspecStructureFindings(source, null)) {
      findings.push(`${path(file)}:${line}: ${rule}: ${message}`)
    }
  }

  findings.push(...proposalFindings(files.map(({ file }) => ({ path: path(file), text: text(file) }))))

  for (const file of proseDocs) {
    markdownLinks(file)
  }

  const sourceSkips = new Set([...SPEC_SKIP_DIRS, ...config.docs.skipDirs])
  for (const sourceRoot of config.sourceRoots ?? []) {
    walkFiles(join(root, sourceRoot), entry => sourceSkips.has(entry) || entry.startsWith('.'), (file) => {
      if (!BACKLINK_SOURCES.some(extension => file.endsWith(extension))) {
        return
      }
      // the shared cache: the harvest of a site reads the same sources again
      const source = readSourceFile(file)
      if (!source.includes('@spec')) {
        return
      }
      for (const match of source.matchAll(BACKLINK)) {
        if (!existsSync(join(root, match[1]))) {
          findings.push(`${path(file)}:${lineAt(source, match.index)}: backlink: '// @spec ${match[1]}' names no existing spec; fix the path, or delete the backlink`)
        }
      }
    })
  }

  const specs = files.map(({ file, id }) => ({ id, path: path(file) }))
  return { specs, proseDocs: proseDocs.map(path), linkTargets: [...linkTargets].sort(), findings }
}

/** Checks the specs and the prose docs of the site. Throws with every finding. Returns what the check read. */
export function checkSpecRefs(config: SpecRefsConfig, root: string = repoRoot): SpecRefs {
  const { findings, ...refs } = specRefFindings(config, root)
  if (findings.length > 0) {
    throw new Error(`specRefs: ${findings.length} finding(s); update the owning doc in the same change\n${findings.join('\n')}`)
  }
  return refs
}

// --- CLI: `node specRefs.ts <site.config.ts> [<root>]` ---------------------------------------------
// The root is the repository root by default. A test gives the root of a temporary tree.

if (isMainModule(import.meta.url)) {
  const root = process.argv[3] === undefined ? repoRoot : resolve(process.argv[3])
  await runCheck('specRefs', (config) => {
    const { specs, proseDocs } = checkSpecRefs(config, root)
    return `${specs.length} specs, ${proseDocs.length} prose docs`
  })
}
