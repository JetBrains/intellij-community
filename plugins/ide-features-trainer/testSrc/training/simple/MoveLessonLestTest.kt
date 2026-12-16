/*
 * Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
 */
package training.simple

import org.junit.jupiter.api.Test
import training.learn.lesson.general.checkSwapMoreThan2Lines
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MoveLessonLestTest {
  @Test
  fun testSeveralLinesMoved() {
    assertTrue {
      checkSwapMoreThan2Lines("""
        --------
        def hello
           puts "hello"
        end
        def world
           puts "world"
        end
        --------
      """.trimIndent(), """
        --------
        def world
           puts "world"
        end
        def hello
           puts "hello"
        end
        --------
      """.trimIndent())
    }
  }

  @Test
  fun testOnlyOneMoved() {
    assertFalse {
      checkSwapMoreThan2Lines("""
        --------
        def hello
           puts "hello"
        end
        def world
           puts "world"
        end
        --------
      """.trimIndent(), """
        --------
        def hello
           puts "hello"
        end
        puts "world"
        def world
        end
        --------
      """.trimIndent())
    }
  }

}
