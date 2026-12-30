// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
// Checks the Bazel command of `run_build_target.sh` and `run_build_target.ps1`. A fake `bazel.cmd` records its arguments.

import assert from "node:assert/strict"
import {spawnSync} from "node:child_process"
import {chmodSync, mkdtempSync, readFileSync, rmSync, writeFileSync} from "node:fs"
import {tmpdir} from "node:os"
import {delimiter, dirname, join} from "node:path"
import test from "node:test"
import {fileURLToPath} from "node:url"

const BUILD_DIR = dirname(fileURLToPath(import.meta.url))
const WINDOWS = process.platform === "win32"
const HOST_OS = {darwin: "mac", linux: "linux", win32: "windows"}[process.platform]
const HOST_ARCH = process.arch === "arm64" ? "aarch64" : "x64"
const TARGET = "//build:installers"
const DATE_FLAG = "--ide_build_date_in_seconds=1700000000"
const PYREFLY_FLAG = "--@community//python/pluginCore:pyrefly_bundle=false"
const BROKEN_PLUGINS_FLAG = "--repo_env=BROKEN_PLUGINS_PROVIDED_AT=/lists/brokenPlugins.json"

/** The flags that each installer build gets after the ones of its choice. */
const VALUE_FLAGS = [DATE_FLAG, PYREFLY_FLAG, BROKEN_PLUGINS_FLAG]

const FAKE_BAZEL = WINDOWS
  // `shift` splits an argument at `=`, so the file gets the command line as it is
  ? "@echo off\r\n>\"%~dp0arguments.txt\" echo(%*\r\nexit /b 7\r\n"
  : "printf '%s\\n' \"$@\" >\"$(dirname \"$0\")/arguments.txt\"\nexit 7\n"

/** Runs the script with `args`, and gives the arguments that `bazel.cmd` gets. */
function bazelArguments(args, {installers = true, prepare = () => {}, env = {}, check = () => {}} = {}) {
  const root = mkdtempSync(join(tmpdir(), "run-build-target-"))
  const options = {encoding: "utf8", env: {...process.env, SOURCE_DATE_EPOCH: "1700000000", BROKEN_PLUGINS_PROVIDED_AT: "/lists/brokenPlugins.json", ...env}}
  try {
    const bazel = join(root, "bazel.cmd")
    writeFileSync(bazel, FAKE_BAZEL)
    chmodSync(bazel, 0o755)
    prepare(root)
    const result = WINDOWS
      ? spawnSync("powershell.exe", [
        "-NoLogo", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", join(BUILD_DIR, "run_build_target.ps1"),
        ...(installers ? ["-installers"] : []), root, TARGET, ...args,
      ], options)
      : spawnSync("/bin/bash", [
        join(BUILD_DIR, "run_build_target.sh"), ...(installers ? ["--installers"] : []), root, TARGET, ...args,
      ], options)
    assert.equal(result.status, 7, `the exit code of bazel.cmd: ${result.stdout}${result.stderr}`)
    check(root)
    const recorded = readFileSync(join(root, "arguments.txt"), "utf8").trimEnd()
    return WINDOWS ? recorded.match(/(?:"[^"]*"|\S)+/g).map(argument => argument.replaceAll('"', "")) : recorded.split("\n")
  }
  finally {
    rmSync(root, {recursive: true, force: true})
  }
}

test("a build without arguments gives Bazel the values of the installer files", () => {
  assert.deepEqual(bazelArguments([]), ["run", ...VALUE_FLAGS, TARGET, "--"])
})

test("each property of the choice becomes a flag of Bazel and stays a JVM option", () => {
  const properties = [
    "-Dintellij.build.target.os=linux",
    "-Dintellij.build.target.arch=x64",
    "-Dintellij.build.skip.build.steps=search_index,mac_dmg",
    "-Dintellij.build.unix.snaps=true",
    "-Dbuild.number=271.42",
  ]
  assert.deepEqual(bazelArguments(properties), [
    "run",
    "--@community//build:installer_target_os=linux",
    "--@community//build:installer_target_arch=x64",
    "--@community//build:installer_skip_steps=search_index,mac_dmg",
    "--@community//build:installer_snaps=true",
    "--ide_build_number=271.42",
    ...VALUE_FLAGS,
    TARGET,
    "--",
    ...properties.map(property => `--jvm_flag=${property}`),
  ])
})

test("`current` becomes the OS and the architecture of the host", () => {
  const args = bazelArguments(["-Dintellij.build.target.os=current", "-Dintellij.build.target.arch=current"])
  assert.deepEqual(args.slice(0, 3), [
    "run",
    `--@community//build:installer_target_os=${HOST_OS}`,
    `--@community//build:installer_target_arch=${HOST_ARCH}`,
  ])
})

test("the case of the OS has no effect", () => {
  assert.equal(bazelArguments(["-Dintellij.build.target.os=Linux"])[1], "--@community//build:installer_target_os=linux")
})

test("an empty value gives Bazel no flag", () => {
  const properties = ["-Dintellij.build.target.os=", "-Dintellij.build.target.arch=", "-Dintellij.build.skip.build.steps=", "-Dbuild.number="]
  assert.deepEqual(bazelArguments(properties).slice(0, 6), ["run", ...VALUE_FLAGS, TARGET, "--"])
})

test("the last value of a property wins", () => {
  const args = bazelArguments(["-Dintellij.build.target.os=mac", "-Dintellij.build.target.os=linux"])
  assert.deepEqual(args.slice(0, 3), ["run", "--@community//build:installer_target_os=linux", DATE_FLAG])
})

test("--debug is an argument of the Java launcher", () => {
  assert.deepEqual(bazelArguments(["--debug", "-Dx=y z"]), ["run", ...VALUE_FLAGS, TARGET, "--", "--debug", "--jvm_flag=-Dx=y z"])
})

test("a target without installers gets no flag of the choice", () => {
  const property = "-Dintellij.build.target.os=linux"
  assert.deepEqual(bazelArguments([property], {installers: false}), ["run", TARGET, "--", `--jvm_flag=${property}`])
})

test("a checkout of Git gives Bazel its revision", () => {
  let revision = ""
  const args = bazelArguments([], {
    prepare: root => {
      const git = (...args) => spawnSync("git", ["-C", root, "-c", "user.name=t", "-c", "user.email=t@t", ...args], {encoding: "utf8"})
      git("init", "-q")
      git("commit", "-q", "--allow-empty", "-m", "base")
      revision = git("rev-parse", "HEAD").stdout.trim()
    },
  })
  assert.match(revision, /^[0-9a-f]{40}$/)
  assert.ok(args.includes(`--ide_git_revision=${revision}`), args.join(" "))
})

test("a build without a number takes the one of `build.txt`", () => {
  const prepare = root => writeFileSync(join(root, "build.txt"), "271.SNAPSHOT\n")
  assert.ok(bazelArguments([], {prepare}).includes("--ide_build_number=271.SNAPSHOT"))
  assert.deepEqual(bazelArguments(["-Dbuild.number=271.42"], {prepare}).filter(it => it.startsWith("--ide_build_number")), ["--ide_build_number=271.42"])
})

test("the property of Pyrefly bundles it", () => {
  assert.ok(bazelArguments(["-Dpyrefly.bundle=true"]).includes("--@community//python/pluginCore:pyrefly_bundle=true"))
})

test("a build that skips the list of broken plugins gives Bazel no list", () => {
  assert.ok(!bazelArguments(["-Dintellij.build.skip.build.steps=mac_dmg,broken_plugins_list"]).includes(BROKEN_PLUGINS_FLAG))
})

test("a build without a list of broken plugins downloads it", {skip: WINDOWS && "a fake `curl` does not replace Invoke-WebRequest"}, () => {
  let list = ""
  const tools = mkdtempSync(join(tmpdir(), "run-build-target-tools-"))
  try {
    writeFileSync(join(tools, "curl"), "#!/bin/bash\nwhile [ \"$1\" != --output ]; do shift; done\necho '[]' >\"$2\"\n", {mode: 0o755})
    const args = bazelArguments([], {
      env: {BROKEN_PLUGINS_PROVIDED_AT: "", PATH: `${tools}${delimiter}${process.env.PATH}`},
      check: root => list = readFileSync(join(root, "out/brokenPlugins.json"), "utf8"),
    })
    assert.equal(list, "[]\n")
    assert.match(args.find(argument => argument.startsWith("--repo_env=")), /=BROKEN_PLUGINS_PROVIDED_AT=\/.*\/out\/brokenPlugins\.json$/)
  }
  finally {
    rmSync(tools, {recursive: true, force: true})
  }
})
