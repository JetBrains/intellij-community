// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

// The bash half of the polyglot wrappers, without Bazel: the Git Bash hand-off, the roots in both checkout layouts,
// the override, the user cache, the build step and the cached build steps of bt and code-gates against a stand-in
// `bazel.cmd`.
// The event file reader of the CMD half runs when a PowerShell is on PATH.
// Run with `node --test community/tools/polyglot-wrapper.test.mjs`.

import {after, before, describe, it} from "node:test"
import {deepEqual, equal, match} from "node:assert/strict"
import {spawnSync} from "node:child_process"
import {createHash} from "node:crypto"
import {existsSync} from "node:fs"
import {chmod, copyFile, mkdir, mkdtemp, readdir, realpath, rm, stat, utimes, writeFile} from "node:fs/promises"
import {tmpdir} from "node:os"
import {dirname, join} from "node:path"
import process from "node:process"
import {fileURLToPath} from "node:url"

const toolsDir = dirname(fileURLToPath(import.meta.url))

/** @type {string} */
let scratch
/** A directory first on PATH that makes bash believe it runs in Git Bash. */
let gitBashStubs

/**
 * @param {string} dir
 * @param {string} name
 * @param {string} body
 */
async function writeExecutable(dir, name, body) {
  const path = join(dir, name)
  await writeFile(path, `#!/bin/sh\n${body}\n`)
  await chmod(path, 0o755)
  return path
}

/**
 * @param {string[]} args
 * @param {{cwd?: string, env?: Record<string, string>}} [options]
 */
function bash(args, options = {}) {
  const env = {...process.env, ...options.env}
  for (const name of ["JSCPD_BIN", "BT_BIN", "AIR_VM_BIN", "AIR_TRACE_BIN", "CODE_GATES_BIN"]) {
    if (!(name in (options.env ?? {}))) {
      delete env[name]
    }
  }
  const result = spawnSync("bash", args, {cwd: options.cwd ?? toolsDir, env, encoding: "utf8"})
  return {status: result.status, stdout: result.stdout, stderr: result.stderr}
}

before(async () => {
  scratch = await realpath(await mkdtemp(join(tmpdir(), "polyglot-wrapper-")))
  gitBashStubs = join(scratch, "git-bash")
  await mkdir(gitBashStubs)
  await writeExecutable(gitBashStubs, "uname", 'echo "MINGW64_NT-10.0-26100"')
  await writeExecutable(gitBashStubs, "cygpath", 'echo "W:$2"')
  await writeExecutable(gitBashStubs, "cmd.exe", 'for a in "$@"; do printf "%s\\n" "$a"; done')
})

after(async () => {
  await rm(scratch, {recursive: true, force: true})
})

describe("the Git Bash hand-off", () => {
  for (const wrapper of ["code-gates.cmd", "bt.cmd"]) {
    it(`${wrapper} hands its arguments to the CMD half through cmd.exe`, () => {
      const script = join(toolsDir, wrapper)
      const result = bash([script, "a", "b c"], {env: {PATH: `${gitBashStubs}:${process.env.PATH}`}})
      equal(result.status, 0, result.stderr)
      deepEqual(result.stdout.split("\n").filter(Boolean), ["//c", "call", `W:${script}`, "a", "b c"])
    })
  }
})

describe("the roots", () => {
  /**
   * @param {string} cwd the checkout root to run from
   * @param {string} selfDir the wrapper directory, relative to cwd
   */
  async function findRoots(cwd, selfDir) {
    await mkdir(join(cwd, selfDir), {recursive: true})
    await copyFile(join(toolsDir, "polyglot-wrapper.sh"), join(cwd, selfDir, "polyglot-wrapper.sh"))
    const script = `. "${selfDir}/polyglot-wrapper.sh"; polyglot_find_roots "${selfDir}"; printf "%s\\n%s\\n%s\\n" "$community_root" "$root" "$label_prefix"`
    const result = bash(["-c", script], {cwd})
    equal(result.status, 0, result.stderr)
    const [communityRoot, root, labelPrefix] = result.stdout.split("\n")
    return {communityRoot, root, labelPrefix}
  }

  it("a Community checkout is its own root", async () => {
    const checkout = join(scratch, "community-only")
    deepEqual(await findRoots(checkout, "tools"), {communityRoot: checkout, root: checkout, labelPrefix: "//"})
  })

  it("an Ultimate checkout is the parent, and the label goes through @community", async () => {
    const checkout = join(scratch, "ultimate")
    await mkdir(checkout, {recursive: true})
    await writeFile(join(checkout, "MODULE.bazel"), "")
    await writeFile(join(checkout, "bazel.cmd"), "")
    const expected = {communityRoot: join(checkout, "community"), root: checkout, labelPrefix: "@community//"}
    deepEqual(await findRoots(checkout, "community/tools"), expected)
  })

  it("an unrelated community directory next to the checkout does not make it Ultimate", async () => {
    const parent = join(scratch, "decoy")
    await mkdir(join(parent, "community"), {recursive: true})
    await writeFile(join(parent, "MODULE.bazel"), "")
    await writeFile(join(parent, "bazel.cmd"), "")
    const checkout = join(parent, "other")
    deepEqual(await findRoots(parent, "other/tools"), {communityRoot: checkout, root: checkout, labelPrefix: "//"})
  })
})

describe("the override", () => {
  it("code-gates runs CODE_GATES_BIN with the arguments and nothing else", async () => {
    const binary = await writeExecutable(scratch, "fake-code-gates", 'for a in "$@"; do printf "%s\\n" "$a"; done')
    const result = bash([join(toolsDir, "code-gates.cmd"), "x", "y z"], {env: {CODE_GATES_BIN: binary}})
    equal(result.status, 0, result.stderr)
    deepEqual(result.stdout.split("\n").filter(Boolean), ["x", "y z"])
  })

  it("code-gates exits 78 for a CODE_GATES_BIN that is not an executable file", () => {
    const result = bash([join(toolsDir, "code-gates.cmd")], {env: {CODE_GATES_BIN: join(scratch, "missing")}})
    equal(result.status, 78)
    match(result.stderr, /^code-gates: CODE_GATES_BIN is not an executable file: /)
  })

  it("bt keeps its own exit code, 6", () => {
    const result = bash([join(toolsDir, "bt.cmd")], {env: {BT_BIN: join(scratch, "missing")}})
    equal(result.status, 6)
    match(result.stderr, /^bt: BT_BIN is not an executable file: /)
  })
})

describe("the user cache", () => {
  const dash = spawnSync("dash", ["-c", "exit 0"]).status === 0

  /**
   * Runs `polyglot_user_cache` in `shell` and answers its exit code and the value of `user_cache`.
   *
   * @param {Record<string, string | undefined>} variables the values of HOME, OSTYPE and the like, undefined to unset one
   * @param {{name?: string, shell?: string, path?: string}} [options]
   */
  function userCache(variables, options = {}) {
    const assignments = Object.entries(variables)
      .map(([name, value]) => (value === undefined ? `unset ${name}` : `${name}='${value}'`))
      .join("; ")
    const name = options.name ?? "openspec"
    const script = `. "${toolsDir}/polyglot-wrapper.sh"; ${assignments}; polyglot_user_cache '${name}'; printf "%s|%s" "$?" "$user_cache"`
    const env = {...process.env, ...(options.path === undefined ? {} : {PATH: options.path})}
    const result = spawnSync(options.shell ?? "bash", ["-c", script], {env, encoding: "utf8"})
    equal(result.stderr, "")
    const [status, value] = result.stdout.split("|")
    return {status: Number(status), value}
  }

  it("is the cache of the monorepo tools on macOS", () => {
    deepEqual(userCache({HOME: "/home/u", OSTYPE: "darwin25"}), {
      status: 0,
      value: "/home/u/Library/Caches/JetBrains/monorepo-tools/openspec",
    })
  })

  it("is the cache of the monorepo tools on Linux", () => {
    deepEqual(userCache({HOME: "/home/u", OSTYPE: "linux-gnu"}), {
      status: 0,
      value: "/home/u/.cache/JetBrains/monorepo-tools/openspec",
    })
  })

  it("is the cache itself, with no trailing slash, for an empty name", () => {
    deepEqual(userCache({HOME: "/home/u", OSTYPE: "darwin25"}, {name: ""}), {
      status: 0,
      value: "/home/u/Library/Caches/JetBrains/monorepo-tools",
    })
  })

  it("returns 1 and an empty path without HOME", () => {
    deepEqual(userCache({HOME: undefined, OSTYPE: "darwin25"}), {status: 1, value: ""})
  })

  it("is LOCALAPPDATA as written in Git Bash without cygpath", () => {
    deepEqual(userCache({HOME: "/home/u", OSTYPE: "msys", LOCALAPPDATA: "C:\\x"}, {path: "/usr/bin:/bin"}), {
      status: 0,
      value: "C:\\x/JetBrains/monorepo-tools/openspec",
    })
  })

  it("is LOCALAPPDATA through cygpath in Git Bash", () => {
    deepEqual(
      userCache({HOME: "/home/u", OSTYPE: "msys", LOCALAPPDATA: "C:\\x"}, {path: `${gitBashStubs}:/usr/bin:/bin`}),
      {status: 0, value: "W:C:\\x/JetBrains/monorepo-tools/openspec"},
    )
  })

  it("returns 1 in Git Bash without LOCALAPPDATA", () => {
    deepEqual(userCache({HOME: "/home/u", OSTYPE: "msys", LOCALAPPDATA: undefined}), {status: 1, value: ""})
  })

  it("is the macOS path without OSTYPE when the home has Library/Caches", async () => {
    const home = join(scratch, "home-with-library")
    await mkdir(join(home, "Library", "Caches"), {recursive: true})
    deepEqual(userCache({HOME: home, OSTYPE: undefined}), {
      status: 0,
      value: `${home}/Library/Caches/JetBrains/monorepo-tools/openspec`,
    })
  })

  it("is the Linux path without OSTYPE when the home has no Library/Caches", () => {
    deepEqual(userCache({HOME: "/home/u", OSTYPE: undefined}), {
      status: 0,
      value: "/home/u/.cache/JetBrains/monorepo-tools/openspec",
    })
  })

  it("parses and runs under dash, which accio.cmd, kotlin.cmd and jbdu.cmd may run in", {skip: !dash && "no dash"}, () => {
    const parse = spawnSync("dash", ["-n", join(toolsDir, "polyglot-wrapper.sh")], {encoding: "utf8"})
    equal(parse.status, 0, parse.stderr)
    deepEqual(userCache({HOME: "/home/u"}, {shell: "dash"}), {
      status: 0,
      value: "/home/u/.cache/JetBrains/monorepo-tools/openspec",
    })
  })
})

describe("the build step", () => {
  /**
   * An Ultimate-shaped checkout whose `bazel.cmd` is a stand-in: it prints one line of noise on stderr, and it
   * writes the event file that its `--build_event_json_file=` argument names, with the content of
   * `STUB_BAZEL_EVENTS`. `STUB_BAZEL_FAIL` makes it exit 1 before the event file, and `STUB_BAZEL_TOUCH` names a
   * file that it changes, as an edit during the build does.
   * @param {string} name
   * @param {string[]} wrappers
   */
  async function checkout(name, wrappers) {
    const root = join(scratch, name)
    const tools = join(root, "community", "tools")
    await mkdir(tools, {recursive: true})
    await writeFile(join(root, "MODULE.bazel"), "")
    await writeExecutable(root, "bazel.cmd", [
      'echo "bazel noise" >&2',
      '[ -n "${STUB_BAZEL_FAIL:-}" ] && exit 1',
      '[ -n "${STUB_BAZEL_TOUCH:-}" ] && echo changed >> "$STUB_BAZEL_TOUCH"',
      'for a in "$@"; do case "$a" in --build_event_json_file=*) events="${a#--build_event_json_file=}" ;; esac; done',
      'printf "%s\\n" "$STUB_BAZEL_EVENTS" > "$events"',
    ].join("\n"))
    for (const wrapper of [...wrappers, "polyglot-wrapper.sh"]) {
      await copyFile(join(toolsDir, wrapper), join(tools, wrapper))
    }
    return {root, tools}
  }

  /**
   * The stand-in for the binary a build makes. Its base name is what the reader matches, so it is the name of the
   * real binary, in a directory of the checkout `name`.
   * @param {string} name
   * @param {string} basename
   * @param {string} body
   */
  async function fakeBinary(name, basename, body) {
    const dir = join(scratch, name, "bin")
    await mkdir(dir, {recursive: true})
    return writeExecutable(dir, basename, body)
  }

  /**
   * One `namedSetOfFiles` record that names the given files, as `--nobuild_event_json_file_path_conversion` writes it.
   * @param {string[]} paths
   */
  function namedSetOfFiles(paths) {
    const files = paths.map((path) => `{"name":"${path.split("/").pop()}","uri":"file://${path}"}`)
    return `{"id":{"namedSet":{"id":"0"}},"namedSetOfFiles":{"files":[${files.join(",")}]}}`
  }

  it("polyglot_built_file answers the last file with the base name, across records", async () => {
    const events = join(scratch, "events.json")
    await writeFile(events, [
      namedSetOfFiles(["/out/a/bt.d", "/out/a/bt"]),
      '{"id":{"progress":{}},"progress":{"stderr":"\\"uri\\":\\"file:///decoy/bt\\" is text"}}',
      namedSetOfFiles(["/out/b/bt"]),
    ].join("\n"))
    const script = `. "${toolsDir}/polyglot-wrapper.sh"; polyglot_built_file "${events}" bt; polyglot_built_file "${events}" vm`
    const result = bash(["-c", script])
    equal(result.status, 0, result.stderr)
    deepEqual(result.stdout.split("\n"), ["/out/b/bt", "", ""])
  })

  it("bt runs the binary the event file names, and keeps the build noise off a piped stderr", async () => {
    const {root, tools} = await checkout("build-ok", ["bt.cmd"])
    const binary = await fakeBinary("build-ok", "bt", 'echo "$BUILD_WORKSPACE_DIRECTORY"; for a in "$@"; do printf "%s\\n" "$a"; done')
    const result = bash([join(tools, "bt.cmd"), "x", "y z"], {env: {STUB_BAZEL_EVENTS: namedSetOfFiles([binary])}})
    equal(result.status, 0, result.stderr)
    deepEqual(result.stdout.split("\n").filter(Boolean), [root, "x", "y z"])
    const log = `${root}/out/bt/build.`
    equal(result.stderr.startsWith(`bt: no cached bt for these sources, building @community//tools/bt:bt (the output goes to ${log}`), true, result.stderr)
    match(result.stderr, /\.log\)\n$/)
    equal(result.stderr.split("\n").length, 2, result.stderr)
  })

  it("bt gets the wall time of its build from the build metrics, and an empty value without them", async () => {
    const {tools} = await checkout("build-time", ["bt.cmd"])
    const binary = await fakeBinary("build-time", "bt", 'printf "[%s]\\n" "$BT_SELF_BUILD_MS"')
    const metrics = '{"id":{"buildMetrics":{}},"buildMetrics":{"timingMetrics":{"cpuTimeInMs":"700","wallTimeInMs":"2150"}}}'
    const timed = bash([join(tools, "bt.cmd")], {env: {STUB_BAZEL_EVENTS: [namedSetOfFiles([binary]), metrics].join("\n")}})
    equal(timed.status, 0, timed.stderr)
    equal(timed.stdout, "[2150]\n")
    const untimed = bash([join(tools, "bt.cmd")], {env: {STUB_BAZEL_EVENTS: namedSetOfFiles([binary])}})
    equal(untimed.status, 0, untimed.stderr)
    equal(untimed.stdout, "[]\n")
  })

  it("bt exits 6 when the build fails, and 6 when the event file names no binary", async () => {
    const {tools} = await checkout("build-fails", ["bt.cmd"])
    const failed = bash([join(tools, "bt.cmd")], {env: {STUB_BAZEL_FAIL: "1", STUB_BAZEL_EVENTS: ""}})
    equal(failed.status, 6)
    match(failed.stderr, /^bt: no cached bt for these sources, building @community\/\/tools\/bt:bt \(the output goes to .*\)\nbazel noise\nbt: could not build @community\/\/tools\/bt:bt; see the bazel output above\n$/)
    const unresolved = bash([join(tools, "bt.cmd")], {env: {STUB_BAZEL_EVENTS: namedSetOfFiles(["/out/other"])}})
    equal(unresolved.status, 6)
    match(unresolved.stderr, /bt: could not resolve bt from @community\/\/tools\/bt:bt \(got ''\)\n$/)
  })

  it("vm keeps the build noise off a piped stderr, and shows it when the build fails", async () => {
    const {tools} = await checkout("build-log", ["vm.cmd"])
    const binary = await fakeBinary("build-log", "vm", 'echo controller')
    const quiet = bash([join(tools, "vm.cmd")], {env: {STUB_BAZEL_EVENTS: namedSetOfFiles([binary])}})
    equal(quiet.status, 0, quiet.stderr)
    equal(quiet.stdout, "controller\n")
    equal(quiet.stderr, "")
    const failed = bash([join(tools, "vm.cmd")], {env: {STUB_BAZEL_FAIL: "1", STUB_BAZEL_EVENTS: ""}})
    equal(failed.status, 78)
    equal(failed.stderr, "bazel noise\nvm: could not build @community//tools/vm:vm; see the bazel output above\n")
  })

  it("leaves no event file or log behind", async () => {
    const {root, tools} = await checkout("build-clean", ["bt.cmd", "vm.cmd"])
    const bt = await fakeBinary("build-clean", "bt", 'exit 0')
    const vm = await fakeBinary("build-clean", "vm", 'exit 0')
    bash([join(tools, "bt.cmd")], {env: {STUB_BAZEL_EVENTS: namedSetOfFiles([bt])}})
    bash([join(tools, "vm.cmd")], {env: {STUB_BAZEL_EVENTS: namedSetOfFiles([vm])}})
    bash([join(tools, "vm.cmd")], {env: {STUB_BAZEL_FAIL: "1", STUB_BAZEL_EVENTS: ""}})
    deepEqual(await readdir(join(root, "out", "bt")), [])
    deepEqual(await readdir(join(root, "out", "vm")), [])
  })

  /**
   * A checkout for `code-gates.cmd` with every source path of its key, and a home of its own for the user cache.
   * @param {string} name
   */
  async function codeGatesCheckout(name) {
    const {root, tools} = await checkout(name, ["code-gates.cmd"])
    const community = join(root, "community")
    for (const dir of ["tools/code-gates/src", "build/dist-tools/crates/checkout-files", "build/dist-tools/crates/fscopy", "build/rust-tools"]) {
      await mkdir(join(community, dir), {recursive: true})
    }
    await writeFile(join(community, "tools/code-gates/src/main.rs"), "fn main() {}\n")
    await writeFile(join(community, "build/dist-tools/Cargo.lock"), "version = 4\n")
    const binary = await fakeBinary(name, "runner", 'echo "$BUILD_WORKSPACE_DIRECTORY"; for a in "$@"; do printf "%s\\n" "$a"; done')
    const env = {HOME: join(scratch, name, "home"), STUB_BAZEL_EVENTS: namedSetOfFiles([binary])}
    return {root, tools, community, env}
  }

  it("code-gates runs a cached copy of the runner with no Bazel once a build put it there", async () => {
    const {root, tools, env} = await codeGatesCheckout("gates-hit")
    const built = bash([join(tools, "code-gates.cmd"), "plugins/air", "--unused"], {env})
    equal(built.status, 0, built.stderr)
    deepEqual(built.stdout.split("\n").filter(Boolean), [root, "plugins/air", "--unused"])
    const cached = bash([join(tools, "code-gates.cmd"), "plugins/air"], {env: {...env, STUB_BAZEL_FAIL: "1"}})
    equal(cached.status, 0, cached.stderr)
    deepEqual(cached.stdout.split("\n").filter(Boolean), [root, "plugins/air"])
    equal(cached.stderr, "")
  })

  it("code-gates builds again after an edit, a new file or a deleted file of a source", async () => {
    const {tools, community, env} = await codeGatesCheckout("gates-miss")
    equal(bash([join(tools, "code-gates.cmd"), "a"], {env}).status, 0)
    const changes = [
      () => writeFile(join(community, "tools/code-gates/src/main.rs"), "fn main() { }\n"),
      () => writeFile(join(community, "build/rust-tools/new.bzl"), ""),
      () => rm(join(community, "build/dist-tools/Cargo.lock")),
    ]
    for (const change of changes) {
      await change()
      const missed = bash([join(tools, "code-gates.cmd"), "a"], {env: {...env, STUB_BAZEL_FAIL: "1"}})
      equal(missed.status, 78, `${change}`)
      match(missed.stderr, /code-gates: could not build @community\/\/tools\/code-gates:runner/)
      equal(bash([join(tools, "code-gates.cmd"), "a"], {env}).status, 0)
    }
  })

  it("code-gates keeps no copy of a build during which a source changed", async () => {
    const {tools, community, env} = await codeGatesCheckout("gates-race")
    const source = join(community, "tools/code-gates/src/main.rs")
    equal(bash([join(tools, "code-gates.cmd"), "a"], {env: {...env, STUB_BAZEL_TOUCH: source}}).status, 0)
    const missed = bash([join(tools, "code-gates.cmd"), "a"], {env: {...env, STUB_BAZEL_FAIL: "1"}})
    equal(missed.status, 78)
  })

  /**
   * A checkout for `bt.cmd` with every source path of its key (note 1 of `bt.cmd`), and a home of its own for the
   * user cache. The binary prints the value of `BT_SELF_BUILD_MS`.
   * @param {string} name
   */
  async function btCheckout(name) {
    const {root, tools} = await checkout(name, ["bt.cmd"])
    const community = join(root, "community")
    const files = [
      "tools/bt/bins/bt/src/main.rs",
      "build/dist-tools/crates/distpath/src/lib.rs",
      "build/dist-tools/Cargo.toml",
      "build/dist-tools/Cargo.lock",
      "build/dist-tools/.cargo/config.toml",
      "build/dist-tools/BUILD.bazel",
      "build/dist-tools/defs.bzl",
      "build/rust-tools/defs.bzl",
      "build/rules_rs-0.2.2-a.patch",
      "build/rules_rust-b.patch",
      "MODULE.bazel",
      ".bazelrc",
      "common.bazelrc",
      ".bazelversion",
    ]
    for (const file of files) {
      await mkdir(dirname(join(community, file)), {recursive: true})
      await writeFile(join(community, file), `${file}\n`)
    }
    await writeFile(join(root, ".bazelrc"), "import %workspace%/community/common.bazelrc\n")
    await writeFile(join(root, ".bazelversion"), "9.3.1\n")
    const binary = await fakeBinary(name, "bt", 'printf "[%s]\\n" "${BT_SELF_BUILD_MS-unset}"')
    const metrics = '{"id":{"buildMetrics":{}},"buildMetrics":{"timingMetrics":{"wallTimeInMs":"2150"}}}'
    const home = join(scratch, name, "home")
    const env = {HOME: home, STUB_BAZEL_EVENTS: [namedSetOfFiles([binary]), metrics].join("\n")}
    return {root, tools, community, home, env}
  }

  it("bt runs a cached copy with no Bazel once a build put it there, and names no build time", async () => {
    const {tools, env} = await btCheckout("bt-hit")
    const built = bash([join(tools, "bt.cmd")], {env})
    equal(built.status, 0, built.stderr)
    equal(built.stdout, "[2150]\n")
    const cached = bash([join(tools, "bt.cmd")], {env: {...env, STUB_BAZEL_FAIL: "1", BT_SELF_BUILD_MS: "999"}})
    equal(cached.status, 0, cached.stderr)
    equal(cached.stdout, "[unset]\n")
    equal(cached.stderr, "")
  })

  it("bt builds again after an edit of its sources, of the distpath crate, of a patch or of a root toolchain file", async () => {
    const {root, tools, community, env} = await btCheckout("bt-miss")
    equal(bash([join(tools, "bt.cmd")], {env}).status, 0)
    const changes = [
      () => writeFile(join(community, "tools/bt/bins/bt/src/main.rs"), "// a comment\n"),
      () => writeFile(join(community, "build/dist-tools/crates/distpath/src/lib.rs"), "// a comment\n"),
      () => writeFile(join(community, "build/rules_rust-c.patch"), ""),
      () => writeFile(join(community, "MODULE.bazel"), 'rust_toolchains.toolchain(version = "1.99.2")\n'),
      () => writeFile(join(root, "MODULE.bazel"), 'rust_toolchains.toolchain(version = "1.99.2")\n'),
      () => writeFile(join(root, ".bazelversion"), "9.3.2\n"),
    ]
    for (const change of changes) {
      await change()
      const missed = bash([join(tools, "bt.cmd")], {env: {...env, STUB_BAZEL_FAIL: "1"}})
      equal(missed.status, 6, `${change}`)
      match(missed.stderr, /bt: could not build @community\/\/tools\/bt:bt/)
      equal(bash([join(tools, "bt.cmd")], {env}).status, 0)
    }
  })

  it("bt builds on each run when a source path of its key is missing", async () => {
    const {community, tools, env} = await btCheckout("bt-missing-source")
    await rm(join(community, ".bazelversion"))
    equal(bash([join(tools, "bt.cmd")], {env}).status, 0)
    const missed = bash([join(tools, "bt.cmd")], {env: {...env, STUB_BAZEL_FAIL: "1"}})
    equal(missed.status, 6)
  })

  it("a hit sets the time of its entry to now, so a store keeps an entry in use", async () => {
    const {tools, home, env} = await btCheckout("bt-touch")
    equal(bash([join(tools, "bt.cmd")], {env}).status, 0)
    const cache = join(home, process.platform === "darwin" ? "Library/Caches" : ".cache", "JetBrains/monorepo-tools/bt")
    const [entry] = await readdir(cache)
    match(entry, /^[0-9a-f]{64}-/)
    const eightDaysAgo = new Date(Date.now() - 8 * 24 * 3600 * 1000)
    await utimes(join(cache, entry), eightDaysAgo, eightDaysAgo)
    equal(bash([join(tools, "bt.cmd")], {env: {...env, STUB_BAZEL_FAIL: "1"}}).status, 0)
    const age = Date.now() - (await stat(join(cache, entry))).mtimeMs
    equal(age < 3600 * 1000, true, `${age}`)
  })

  it("a store removes each entry of the wrapper that no store changed for 7 days", async () => {
    const {tools, home, env} = await btCheckout("bt-prune")
    const cache = join(home, process.platform === "darwin" ? "Library/Caches" : ".cache", "JetBrains/monorepo-tools/bt")
    const old = join(cache, "1-1-old")
    const recent = join(cache, "2-2-recent")
    for (const dir of [old, recent]) {
      await mkdir(dir, {recursive: true})
      await writeFile(join(dir, "bt"), "")
    }
    const eightDaysAgo = new Date(Date.now() - 8 * 24 * 3600 * 1000)
    await utimes(old, eightDaysAgo, eightDaysAgo)
    equal(bash([join(tools, "bt.cmd")], {env}).status, 0)
    const entries = await readdir(cache)
    equal(entries.includes("1-1-old"), false, `${entries}`)
    equal(entries.includes("2-2-recent"), true, `${entries}`)
    equal(entries.length, 2, `${entries}`)
  })

  it("the key is the SHA-256 of the paths and the contents, through shasum where sha256sum is missing", async () => {
    const checkoutDir = join(scratch, "sha-key")
    await mkdir(join(checkoutDir, "tools"), {recursive: true})
    await writeFile(join(checkoutDir, "tools", "a.txt"), "a\n")
    const key = (path) => {
      const script = `. "${toolsDir}/polyglot-wrapper.sh"; community_root="${checkoutDir}"; PATH="${path}"; polyglot_source_key tools`
      const result = spawnSync("/bin/bash", ["-c", script], {encoding: "utf8"})
      equal(result.status, 0, result.stderr)
      return result.stdout
    }
    const expected = createHash("sha256").update("tools/a.txt\na\n").digest("hex")
    equal(key(process.env.PATH ?? ""), expected)
    const shasumOnly = join(scratch, "shasum-only")
    await mkdir(shasumOnly, {recursive: true})
    await writeExecutable(shasumOnly, "shasum", 'echo "SHASUM:$*" >&2; exec "${REAL_SHASUM}" "$@"')
    const realShasum = spawnSync("/bin/bash", ["-c", "command -v shasum"], {encoding: "utf8"}).stdout.trim()
    const tools = ["find", "sort", "tr", "xargs", "cat"]
    for (const tool of tools) {
      const real = spawnSync("/bin/bash", ["-c", `command -v ${tool}`], {encoding: "utf8"}).stdout.trim()
      await writeExecutable(shasumOnly, tool, `exec "${real}" "$@"`)
    }
    if (realShasum !== "") {
      process.env.REAL_SHASUM = realShasum
      equal(key(shasumOnly), expected)
      delete process.env.REAL_SHASUM
    }
    await rm(join(shasumOnly, "shasum"))
    equal(key(shasumOnly), "")
  })

  it("code-gates runs CODE_GATES_BIN and asks no Bazel", async () => {
    const {tools, env} = await codeGatesCheckout("gates-override")
    const binary = await writeExecutable(scratch, "explicit-runner", 'echo explicit')
    const result = bash([join(tools, "code-gates.cmd"), "a"], {env: {...env, STUB_BAZEL_FAIL: "1", CODE_GATES_BIN: binary}})
    equal(result.status, 0, result.stderr)
    equal(result.stdout, "explicit\n")
  })
})

describe("the event file reader of the CMD half", () => {
  /** The first PowerShell on PATH: `pwsh` on any host, `powershell.exe` on a Windows host. */
  function powerShell() {
    const directories = (process.env.PATH ?? "").split(process.platform === "win32" ? ";" : ":").filter(Boolean)
    for (const name of ["pwsh", "pwsh.exe", "powershell.exe"]) {
      for (const directory of directories) {
        const candidate = join(directory, name)
        if (existsSync(candidate)) {
          return candidate
        }
      }
    }
    return undefined
  }

  const shell = powerShell()
  const skip = shell === undefined ? "no pwsh or powershell.exe on PATH" : false

  /**
   * @param {string} events
   * @param {string} name
   */
  function read(events, name) {
    const script = join(toolsDir, "polyglot-built-file.ps1")
    const args = ["-NoLogo", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script, events, name]
    const result = spawnSync(/** @type {string} */ (shell), args, {encoding: "utf8"})
    return {status: result.status, stdout: result.stdout, stderr: result.stderr}
  }

  it("answers the last file with the base name as a local path, across records", {skip}, async () => {
    const events = join(scratch, "reader-events.json")
    await writeFile(events, [
      '{"id":{"namedSet":{"id":"0"}},"namedSetOfFiles":{"files":[{"name":"bt.d","uri":"file:///C:/out/a/bt.d"},{"name":"bt.exe","uri":"file:///C:/out/a/bt.exe"}]}}',
      '{"id":{"progress":{}},"progress":{"stderr":"\\"uri\\":\\"file:///C:/decoy/bt.exe\\" is text"}}',
      '{"id":{"namedSet":{"id":"1"}},"namedSetOfFiles":{"files":[{"name":"bt.exe","uri":"file:///C:/out/b/bt.exe"}]}}',
    ].join("\n"))
    const found = read(events, "bt.exe")
    equal(found.status, 0, found.stderr)
    // `System.Uri` answers the path of the host: `C:\out\b\bt.exe` on Windows, `/C:/out/b/bt.exe` elsewhere.
    match(found.stdout.trim().replaceAll("\\", "/"), /^\/?C:\/out\/b\/bt\.exe$/)
    const missing = read(events, "vm.exe")
    equal(missing.status, 0, missing.stderr)
    equal(missing.stdout.trim(), "")
  })

  it("fails on an event file that is not there", {skip}, () => {
    const result = read(join(scratch, "no-such-events.json"), "bt.exe")
    equal(result.status, 1)
    match(result.stderr, /no-such-events\.json/)
  })

  /**
   * @param {string} rootDir
   * @param {string[]} paths
   */
  function sourceKey(rootDir, paths) {
    const script = join(toolsDir, "polyglot-source-key.ps1")
    const args = ["-NoLogo", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script, rootDir, ...paths]
    const result = spawnSync(/** @type {string} */ (shell), args, {encoding: "utf8"})
    return {status: result.status, stdout: result.stdout.trim(), stderr: result.stderr}
  }

  it("polyglot-source-key.ps1 hashes sources deterministically, skips target/, expands globs, and rejects missing paths", {skip}, async () => {
    const rootDir = join(scratch, "ps-source-key")
    await mkdir(join(rootDir, "tools/bt/target/debug"), {recursive: true})
    await mkdir(join(rootDir, "build"), {recursive: true})
    await writeFile(join(rootDir, "tools/bt/a.rs"), "fn a() {}\n")
    await writeFile(join(rootDir, "tools/bt/target/debug/bt.exe"), "ignored-1")
    await writeFile(join(rootDir, "build/rules_rs-1.patch"), "patch-1\n")

    const first = sourceKey(rootDir, ["tools/bt", "build/rules_rs-*.patch"])
    equal(first.status, 0, first.stderr)
    match(first.stdout, /^[0-9a-f]{64}$/)

    // Changes under target/ do not change the key.
    await writeFile(join(rootDir, "tools/bt/target/debug/bt.exe"), "ignored-2")
    const afterTargetEdit = sourceKey(rootDir, ["tools/bt", "build/rules_rs-*.patch"])
    equal(afterTargetEdit.status, 0, afterTargetEdit.stderr)
    equal(afterTargetEdit.stdout, first.stdout)

    // Editing a source changes the key.
    await writeFile(join(rootDir, "tools/bt/a.rs"), "fn a() { 1 }\n")
    const afterSourceEdit = sourceKey(rootDir, ["tools/bt", "build/rules_rs-*.patch"])
    equal(afterSourceEdit.status, 0, afterSourceEdit.stderr)
    equal(afterSourceEdit.stdout !== first.stdout, true)

    // Missing literal or unmatched glob outputs empty string so the wrapper rebuilds.
    equal(sourceKey(rootDir, ["tools/bt", "no-such-file"]).stdout, "")
    equal(sourceKey(rootDir, ["tools/bt", "build/no-such-*.patch"]).stdout, "")
  })
})
