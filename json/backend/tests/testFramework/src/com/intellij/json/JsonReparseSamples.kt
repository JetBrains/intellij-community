// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json

import com.intellij.openapi.project.Project
import com.intellij.testFramework.ChildrenReparseTestSupport
import com.intellij.testFramework.ChildrenReparseTestSupport.Companion.createFileWithDocument

/**
 * The samples and the chars of the reparse checks of JSON, for `JsonLeafReparseTest` and the exploratory test of JSON.
 * The samples have each leaf type of the leaf reparse, next to an unparsed object and an error.
 */
object JsonReparseSamples {
  val SAMPLES: List<Pair<String, String>> = listOf(
    """{"a": "b\n", "c": [1.5e3, -2]} // x""" to "a.json",
    """{"a" 1, "b": {"c": "d"}, "e": /* f */ "g"}""" to "a.json",
    """{key: 'v', n: +Infinity, h: 0x1F, // c""" + "\n" + """m: "a\""" + "\n" + """b"}""" to "a.json5",
  )

  const val CHARS: String = "a1\"' \\/*}\n"

  /** The support of the reparse checks with a new file without an editor for each case. */
  fun support(project: Project): ChildrenReparseTestSupport =
    ChildrenReparseTestSupport(project, open = { text, fileName -> createFileWithDocument(project, fileName, text) },
                               editor = { error("no editor") }, defaultFileName = "a.json")
}
