#!/usr/bin/env bun

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

import {existsSync, readFileSync, writeFileSync} from "node:fs"
import {basename, dirname, join, relative, resolve} from "node:path"
import process from "node:process"
import {fileURLToPath} from "node:url"

export const checkFailedExitCode = 1
export const usageExitCode = 2

export const beginMarker = "# BEGIN rust-tools: generated from community/build/rust-tools/lints.toml by sync.mjs. Edit that file."
export const endMarker = "# END rust-tools"

/** The files that each workspace directory carries as a copy: the source here, with `copyHeader` as the first line. */
export const configFiles = ["rustfmt.toml", "clippy.toml"]

/**
 * The manifests that carry a copy of the tables, relative to the ultimate root. The directory of each manifest gets a
 * copy of every file of `configFiles`.
 */
export const manifestPaths = [
  "community/build/dist-tools/Cargo.toml",
  "community/tools/bt/Cargo.toml",
  "community/tools/vm/Cargo.toml",
  "docs/ij-void/portal-server/Cargo.toml",
  "plugins/air/native/Cargo.toml",
  "plugins/air/sandbox-runtime/Cargo.toml",
]

/**
 * The copies that a workspace of `manifestPaths` does not carry yet, by manifest: the names of `configFiles` in
 * `skip`, and the reason. The script writes the tables and every other copy of such a workspace, and names each
 * skipped copy with the reason. A skipped copy that exists is left as it is.
 */
export const skippedCopies = {}

/**
 * The added clippy sources of a workspace of `manifestPaths`, by manifest. Each is a TOML file here with one or both of
 * the arrays of `clippyArrays` and only comments outside them. The copy of `clippy.toml` of such a workspace gets the
 * entries of each array after the entries of the same array of `clippy.toml`. `.bazelrc` gives Bazel only
 * `clippy.toml`, so each crate of such a workspace gives its copy to rules_rust as `clippy_config`. A Bazel test of the
 * workspace then compares the copy with the text of `--render`.
 */
export const clippyAdditions = {
  "plugins/air/native/Cargo.toml": ["clippy-preserve-order.toml", "clippy-air.toml"],
}

/**
 * The copies of `clippy.toml` in crate directories of a workspace of `manifestPaths`, by manifest. clippy reads the
 * nearest `clippy.toml` above a crate, so the copy in a crate directory replaces the copy of the workspace for that
 * crate. A crate copy holds the entries of the workspace copy, then the entries of the added sources `additions`, as in
 * `clippyAdditions`. `crates` names the crate directories, relative to the directory of the manifest. A Bazel crate in
 * such a directory gives its copy to rules_rust as `clippy_config`, and a Bazel test compares it with `--render`.
 */
export const clippyCrateCopies = {
  "plugins/air/native/Cargo.toml": {
    // The sans-IO core crates. The rule `sans-io` of `plugins/air/code-rules.toml` names the same crates, and also the
    // modules `fold` of the crates `host/air-session-rows-<agent>`, which do IO.
    additions: ["clippy-sans-io.toml"],
    crates: [
      "host/air-acp-load-replay",
      "host/air-acp-owner",
      "host/air-builtin-skills",
      "host/air-mcp",
      "host/air-session-rows",
      "host/air-skills",
      "host/air-transport-mask",
      "host/pi/air-pi-catalog",
      "ide/air-app-catalog",
      "ide/air-app-flight",
      "ide/air-app-model",
      "ide/air-composer-view",
      "ide/air-frames",
      "ide/air-genui-charts",
      "ide/air-genui-swing",
      "ide/air-genui-swing-wire",
      "ide/air-ide-terminal-prompts",
      "ide/air-ide-terminal-record",
      "ide/air-sandbox-sessions",
      "shared/air-agent-routing",
      "shared/air-chat-model",
      "shared/air-chat-read",
      "shared/air-code-notes",
      "shared/air-cron",
      "shared/air-event-log",
      "shared/air-git-patch",
      "shared/air-groups",
      "shared/air-identities",
      "shared/air-messenger-gui",
      "shared/air-messenger-state",
      "shared/air-moves",
      "shared/air-presets",
      "shared/air-prompt-queue",
      "shared/air-requests",
      "shared/air-session-activity",
      "shared/air-session-drafts",
      "shared/air-session-facts",
      "shared/air-terminal-state",
      "shared/air-terminals",
      "shared/air-watch-state",
    ],
  },
}

/** The arrays of a clippy source that a copy merges with the arrays of its added sources. */
export const clippyArrays = ["disallowed-methods", "disallowed-types"]

const scriptPath = fileURLToPath(import.meta.url)
const sharedDir = dirname(scriptPath)

export function isMainModule() {
  const currentScript = process["argv"]?.[1]
  return currentScript !== undefined && resolve(currentScript) === scriptPath
}

export function printUsage() {
  return [
    "Usage:",
    "  bun community/build/rust-tools/sync.mjs [--check]",
    "  bun community/build/rust-tools/sync.mjs --render <manifest> <file> <out>",
    "",
    "Description:",
    "  Copies the [workspace.lints] tables of community/build/rust-tools/lints.toml into every",
    "  workspace Cargo.toml that carries the rust-tools markers, and copies rustfmt.toml and",
    "  clippy.toml into the directory of each such Cargo.toml. The clippy.toml of a workspace",
    "  that clippyAdditions names also gets the bans of its added sources. Each crate directory",
    "  of clippyCrateCopies gets a clippy.toml with the bans of the workspace and of its added",
    "  sources. A manifest outside this checkout (a community-only checkout has no ultimate",
    "  paths) is skipped with a note.",
    "",
    "Options:",
    "  --check   Exit 1 and name each copy that differs or is missing; write nothing",
    "  --render  Write the copy <file> of the workspace of <manifest> to <out>, and nothing else.",
    "            <manifest> is a path of manifestPaths, such as plugins/air/native/Cargo.toml.",
    "            <file> is a file of configFiles or a crate copy, such as host/air-mcp/clippy.toml.",
    "            A Bazel test compares a copy with this text.",
    "  --help    Print this help",
  ].join("\n")
}

/**
 * The two checkout layouts. `community` is the directory that holds `build/rust-tools`. `ultimate` is its parent
 * when that parent is the ultimate root, otherwise null.
 */
export function detectRoots(communityDir = resolve(sharedDir, "../.."), exists = existsSync) {
  const parent = resolve(communityDir, "..")
  const isUltimate =
    exists(join(parent, "MODULE.bazel")) && exists(join(parent, "bazel.cmd")) && resolve(parent, "community") === communityDir
  return {community: communityDir, ultimate: isUltimate ? parent : null}
}

/** Resolves `manifestPaths` against the roots. A path of the ultimate root resolves to null in a community checkout. */
export function resolveManifests(roots) {
  return manifestPaths.map((path) => {
    const communityPrefix = "community/"
    if (path.startsWith(communityPrefix)) {
      return {path, file: join(roots.community, path.slice(communityPrefix.length))}
    }
    return {path, file: roots.ultimate === null ? null : join(roots.ultimate, path)}
  })
}

/** The block that replaces the text between the markers: the markers and the lint tables. */
export function renderBlock(lintsToml) {
  const tables = lintsToml.split("\n").filter((line, index, lines) => {
    // Drop the file header: every line before the first table.
    const firstTable = lines.findIndex((candidate) => candidate.startsWith("["))
    return index >= firstTable
  })
  return [beginMarker, ...trimBlankEdges(tables), endMarker].join("\n")
}

function trimBlankEdges(lines) {
  let start = 0
  let end = lines.length
  while (start < end && lines[start].trim() === "") start++
  while (end > start && lines[end - 1].trim() === "") end--
  return lines.slice(start, end)
}

/** Replaces the lines from the begin marker to the end marker, both included, with `block`. */
export function applyBlock(manifest, block) {
  const lines = manifest.split("\n")
  const begin = lines.indexOf(beginMarker)
  const end = lines.indexOf(endMarker)
  if (begin === -1 || end === -1 || end < begin) {
    throw new Error(`the manifest has no rust-tools markers; add the lines\n${beginMarker}\n${endMarker}\nwhere the tables belong`)
  }
  return [...lines.slice(0, begin), ...block.split("\n"), ...lines.slice(end + 1)].join("\n")
}

/**
 * The first line of a copy of `file` with the added sources `additions`. Both files are TOML, so the line is a
 * comment.
 */
export function copyHeader(file, additions = []) {
  if (additions.length === 0) {
    return `# Generated from community/build/rust-tools/${file} by sync.mjs. Edit that file.`
  }
  const names = [file, ...additions]
  return `# Generated from community/build/rust-tools/${names.slice(0, -1).join(", ")} and ${names.at(-1)} by sync.mjs. Edit those files.`
}

/**
 * The copy of `file` in a workspace directory: the header line, then the source bytes. Each added source of
 * `additions`, `{name, text}`, gives the entries of each of its arrays of `clippyArrays` after the entries of the same
 * array of the source. An array that the source does not have goes at the end of the copy. An added source with a line
 * outside its arrays that is not blank and not a comment is refused, because the copy does not take that line.
 */
export function renderCopy(file, source, additions = []) {
  const header = copyHeader(file, additions.map(({name}) => name))
  if (additions.length === 0) {
    return `${header}\n${source}`
  }
  const target = clippySource(file, source)
  if (!target.arrays.some(({key}) => key === clippyArrays[0])) {
    throw new Error(`${file} has no line \`${arrayLine(clippyArrays[0])}\` with a line \`]\` after it`)
  }
  const added = new Map()
  for (const {name, text} of additions) {
    const addition = clippySource(name, text)
    if (addition.arrays.length === 0) {
      throw new Error(`${name} has no line ${clippyArrays.map((key) => `\`${arrayLine(key)}\``).join(" or ")} with a line \`]\` after it`)
    }
    const outside = addition.lines.find(
      (line, index) =>
        !addition.arrays.some(({begin, end}) => index >= begin && index <= end) && line.trim() !== "" && !line.trimStart().startsWith("#"),
    )
    if (outside !== undefined) {
      throw new Error(`${name} has the line \`${outside}\` outside its arrays, and a copy takes only the arrays`)
    }
    for (const {key, begin, end} of addition.arrays) {
      added.set(key, [...(added.get(key) ?? []), ...addition.lines.slice(begin + 1, end)])
    }
  }
  const lines = []
  let next = 0
  for (const {key, end} of target.arrays.toSorted((a, b) => a.end - b.end)) {
    lines.push(...target.lines.slice(next, end), ...(added.get(key) ?? []))
    next = end
  }
  lines.push(...target.lines.slice(next))
  const last = lines.at(-1) === "" ? lines.pop() : undefined
  for (const key of clippyArrays) {
    if (added.has(key) && !target.arrays.some((array) => array.key === key)) {
      lines.push("", arrayLine(key), ...added.get(key), "]")
    }
  }
  if (last !== undefined) {
    lines.push(last)
  }
  return [header, ...lines].join("\n")
}

/**
 * The copies of a workspace of `manifestPaths`, by their paths relative to the directory of its manifest `path`: each
 * file of `configFiles`, then the copy of `clippy.toml` of each crate of `clippyCrateCopies`.
 */
export function copyNames(path, crateCopies = clippyCrateCopies) {
  return [...configFiles, ...(crateCopies[path]?.crates ?? []).map((crate) => `${crate}/clippy.toml`)]
}

/**
 * The copy `name` of `copyNames` in the directory of the manifest `path` of `manifestPaths`. `readSource` gives the
 * text of a source here by its file name.
 */
export function workspaceCopy(path, name, readSource, additionsByManifest = clippyAdditions, crateCopies = clippyCrateCopies) {
  const file = basename(name)
  const workspaceAdditions = file === "clippy.toml" ? (additionsByManifest[path] ?? []) : []
  const crateAdditions = name === file ? [] : (crateCopies[path]?.additions ?? [])
  const additions = [...workspaceAdditions, ...crateAdditions]
  return renderCopy(file, readSource(file), additions.map((addition) => ({name: addition, text: readSource(addition)})))
}

function arrayLine(key) {
  return `${key} = [`
}

/** The lines of a clippy source and each array of `clippyArrays` in it: its key, its first line and its line `]`. */
function clippySource(name, text) {
  const lines = text.split("\n")
  const arrays = []
  for (const key of clippyArrays) {
    const begin = lines.indexOf(arrayLine(key))
    if (begin === -1) {
      continue
    }
    const end = lines.indexOf("]", begin + 1)
    if (end === -1) {
      throw new Error(`${name} has no line \`]\` after the line \`${arrayLine(key)}\``)
    }
    arrays.push({key, begin, end})
  }
  return {lines, arrays}
}

function createDefaultIo() {
  return {
    stdout: (message) => process.stdout.write(`${message}\n`),
    stderr: (message) => process.stderr.write(`${message}\n`),
  }
}

export function runCli(argv = process.argv.slice(2), options = {}) {
  const io = options.io ?? createDefaultIo()
  const roots = options.roots ?? detectRoots()
  const sourceDir = options.sourceDir ?? sharedDir
  const readText = options.readText ?? ((file) => readFileSync(file, "utf8"))
  const writeText = options.writeText ?? ((file, text) => writeFileSync(file, text, "utf8"))
  const exists = options.exists ?? existsSync
  const skips = options.skippedCopies ?? skippedCopies
  const additionsByManifest = options.clippyAdditions ?? clippyAdditions
  const crateCopies = options.clippyCrateCopies ?? clippyCrateCopies

  const readSource = (name) => readText(join(sourceDir, name))

  if (argv[0] === "--render") {
    const [path, name, out, ...rest] = argv.slice(1)
    if (out === undefined || rest.length > 0 || !manifestPaths.includes(path) || !copyNames(path, crateCopies).includes(name)) {
      io.stderr(`--render takes a path of manifestPaths, a copy of its workspace and the output file: ${argv.slice(1).join(" ")}`)
      io.stderr(printUsage())
      return usageExitCode
    }
    writeText(out, workspaceCopy(path, name, readSource, additionsByManifest, crateCopies))
    return 0
  }

  const flags = new Set(argv)
  if (flags.has("--help")) {
    io.stdout(printUsage())
    return 0
  }
  const check = flags.delete("--check")
  if (flags.size > 0) {
    io.stderr(`unknown argument: ${[...flags].join(" ")}`)
    io.stderr(printUsage())
    return usageExitCode
  }

  const block = renderBlock(readSource("lints.toml"))
  const displayRoot = roots.ultimate ?? roots.community
  let differing = 0
  const sync = (file, current, updated, problem) => {
    if (updated === current) {
      return
    }
    if (check) {
      io.stderr(`${relative(displayRoot, file)} ${current === null ? "is missing" : problem}`)
      differing++
    } else {
      writeText(file, updated)
      io.stdout(`updated ${relative(displayRoot, file)}`)
    }
  }
  for (const {path, file} of resolveManifests(roots)) {
    if (file === null || !exists(file)) {
      io.stderr(`skipped ${path}: not in this checkout`)
      continue
    }
    const manifest = readText(file)
    sync(file, manifest, applyBlock(manifest, block), "differs from lints.toml")
    const skipped = skips[path]
    for (const name of copyNames(path, crateCopies)) {
      const copy = join(dirname(file), name)
      if (skipped?.skip.includes(name)) {
        io.stderr(`skipped ${relative(displayRoot, copy)}: ${skipped.reason}`)
        continue
      }
      const updated = workspaceCopy(path, name, readSource, additionsByManifest, crateCopies)
      sync(copy, exists(copy) ? readText(copy) : null, updated, `differs from ${basename(name)}`)
    }
  }
  if (differing > 0) {
    io.stderr(`${differing} file(s) differ. Run bun community/build/rust-tools/sync.mjs`)
    return checkFailedExitCode
  }
  return 0
}

if (isMainModule()) {
  process.exit(runCli())
}
