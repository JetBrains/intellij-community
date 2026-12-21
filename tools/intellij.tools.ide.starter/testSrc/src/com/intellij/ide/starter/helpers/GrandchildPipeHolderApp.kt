package com.intellij.ide.starter.helpers

import java.nio.file.Files
import java.nio.file.Path

/**
 * Test helper that simulates two exit patterns for `ProcessExecutor` tests.
 *
 * In `spawn-pipe-holder` mode, the process starts [SleepingApp] with inherited standard streams,
 * writes the child PID to a file, prints one line to stdout and one to stderr, and exits with code 0.
 *
 * In `fast-output` mode, the process writes a requested number of lines to stdout and stderr and exits with code 0.
 */
object GrandchildPipeHolderApp {
  @JvmStatic
  fun main(args: Array<String>) {
    require(args.isNotEmpty()) { "Mode argument is required" }
    when (args[0]) {
      "spawn-pipe-holder" -> {
        require(args.size == 4) { "Expected: spawn-pipe-holder <javaBin> <classpathArgFile> <pidFile>" }
        val javaBin = args[1]
        val classpathArgFile = args[2]
        val pidFile = Path.of(args[3])

        val grandchild = ProcessBuilder(javaBin, "-cp", "@$classpathArgFile", SleepingApp::class.java.name)
          .inheritIO()
          .start()
        check(grandchild.isAlive) { "The grandchild process failed to start" }

        Files.writeString(pidFile, grandchild.pid().toString())
        println("parent-stdout-ready")
        System.out.flush()
        System.err.println("parent-stderr-ready")
        System.err.flush()
      }
      "fast-output" -> {
        require(args.size == 2) { "Expected: fast-output <lineCount>" }
        val lineCount = args[1].toInt()
        for (index in 1..lineCount) {
          println("stdout-line-$index")
          System.err.println("stderr-line-$index")
        }
        System.out.flush()
        System.err.flush()
      }
      else -> error("Unknown mode: ${args[0]}")
    }
  }
}
