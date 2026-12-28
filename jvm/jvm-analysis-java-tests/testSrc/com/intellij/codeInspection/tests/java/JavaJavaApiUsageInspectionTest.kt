package com.intellij.codeInspection.tests.java

import com.intellij.jvm.analysis.internal.testFramework.javaApiUsageInspectionFixture
import com.intellij.jvm.analysis.internal.testFramework.jvmSdkProjectFixture
import com.intellij.jvm.analysis.testFramework.JvmLanguage
import com.intellij.openapi.module.LanguageLevelUtil
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class JavaJavaApiUsageInspectionTest {
  companion object {
    private val projectFixture = jvmSdkProjectFixture(LanguageLevel.JDK_25)
  }

  private val myFixture by javaApiUsageInspectionFixture(projectFixture)

  @Test
  fun `test constructor`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_4)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      class Constructor {
        void foo() {
          throw new <error descr="Usage of API documented as @since 1.5+">IllegalArgumentException</error>("", new RuntimeException());
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test ignored`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_6)
    myFixture.addClass("""
      package java.awt.geom;
      
      public class GeneralPath {
        public void moveTo(int x, int y) { }
      }
    """.trimIndent())
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.awt.geom.GeneralPath;
      
      class Ignored {
        void foo() {
          GeneralPath path = new GeneralPath();
          path.moveTo(0,0);
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test qualified reference`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_6)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.nio.charset.StandardCharsets;
      import java.nio.charset.Charset;
      
      class Main {
        void foo() {
          Charset utf = <error descr="Usage of API documented as @since 1.7+">StandardCharsets</error>.<error descr="Usage of API documented as @since 1.7+">UTF_8</error>;
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test annotation`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_6)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.lang.SafeVarargs;
      class Annotation {
        @<error descr="Usage of API documented as @since 1.7+">SafeVarargs</error>
        public final void a(java.util.List<String>... ls) {}
      }
    """.trimIndent())
  }

  @Test
  fun `test override annotation`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_6)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.util.Map;

      abstract class OverrideAnnotation implements Map<String, String> {
        @<error descr="Usage of API documented as @since 1.8+">Override</error>
        public String getOrDefault(Object key, String defaultValue) {
          return null;
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test minimum since highlighting`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_7)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.util.stream.IntStream;

      class MinimumSince {
        void test() {
          "foo".<error descr="Usage of API documented as @since 1.8+">chars</error>();
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test no highlighting in javadoc`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_7)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      class Javadoc {
        /**
         * {@link java.util.function.Predicate}
         */
        void test() {
          return;
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test minimum since no highlighting`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_8)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.util.stream.IntStream;

      class MinimumSince {
        void test() {
          "foo".chars();
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test default methods`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_6)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.util.Iterator;
      
      class <error descr="Default method 'remove' is not overridden. It would cause compilation problems with JDK 6">DefaultMethods</error> implements Iterator<String> {
        @Override
        public boolean hasNext() {
          return false;
        }

        @Override
        public String next() {
          return null;
        }

        static class T implements Iterator<String> {
          @Override
          public boolean hasNext() {
            return false;
          }

          @Override
          public String next() {
            return null;
          }

          @Override
          public void remove() {}
        }

        {
          Iterator<String> it = new <error descr="Default method 'remove' is not overridden. It would cause compilation problems with JDK 6">Iterator</error><String>() {
            @Override
            public boolean hasNext(){
              return false;
            }
            
            @Override
            public String next(){
              return null;
            }
          };
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test raw inherit from newly generified`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_6)
    myFixture.addClass("""
      package javax.swing;
      
      public class AbstractListModel<K> {}
    """.trimIndent())
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      class RawInheritFromNewlyGenerified {
        private AbstractCCM<String> myModel;
      }      
      
      abstract class AbstractCCM<T> extends javax.swing.AbstractListModel { }
    """.trimIndent())
  }

  @Test
  fun `test generified`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_6)
    myFixture.addClass("""
      package javax.swing;
      
      public interface ListModel<E> { }
    """.trimIndent())
    myFixture.addClass("""
      package javax.swing;
      
      public class AbstractListModel<K> implements ListModel<E> { }
    """.trimIndent())
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import javax.swing.AbstractListModel;
      
      abstract class AbstractCCM<T> extends <error descr="Usage of generified after 1.6 API which would cause compilation problems with JDK 6">AbstractListModel<T></error> { }
    """.trimIndent())
  }

  @Test
  fun `test language level 14`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_14)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      class Main {
        {
          g("%s".<error descr="Usage of API documented as @since 15+">formatted</error>(1),
            "".<error descr="Usage of API documented as @since 15+">stripIndent</error>(),
            "".<error descr="Usage of API documented as @since 15+">translateEscapes</error>());
        }

        private void g(String formatted, String stripIndent, String translateEscapes) {}
      }
    """.trimIndent())
  }

  @Test
  fun `test language level 15`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_15)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      class Main {
        {
          String.class.<error descr="Usage of API documented as @since 16+">isRecord</error>();
          Class.class.<error descr="Usage of API documented as @since 16+">getRecordComponents</error>();
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test language level 16`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_16)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      class Main {
        {
          String.class.isRecord();
          String.class.<error descr="Usage of API documented as @since 17+">isSealed</error>();
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test language level 17`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_17)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.time.Duration;
      
      class Main {
        {
          try {
            Thread.<error descr="Usage of API documented as @since 19+">sleep</error>(Duration.ofSeconds(5));
          } catch (InterruptedException e) { }
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test language level quick fix`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_17)
    myFixture.configureByText("Main.java", """
      import java.time.Duration;
      
      class Main {
        static {
          try {
            Thread.sl<caret>eep(Duration.ofSeconds(5));
          } catch (InterruptedException e) { }
        }
      }
    """.trimIndent())
    myFixture.runQuickFix("Set language level to 19 - No new language features")
    assertEquals(LanguageLevel.JDK_19, LanguageLevelUtil.getEffectiveLanguageLevel(myFixture.module))
  }

  @Test
  fun `test override with different since version`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_8)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.io.FilterOutputStream;
      import java.io.IOException;
      import java.nio.charset.StandardCharsets;
      
      class Main {
        public static void main(String[] args) throws IOException {
          byte[] buff = "hello\n".getBytes(StandardCharsets.UTF_8);
          System.out.write(buff); // call to PrintStream in JDK 14
          ((FilterOutputStream) System.out).write(buff); // call to FilterOutputStream in JDK below 14
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test method from new interface called`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_8)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.util.List;
      
      class Indubitably {
        String x(List<String> list) {
          return list.<error descr="Usage of API documented as @since 21+">getFirst</error>();
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test import for static methods`() {
    myFixture.addClass("""
      package java.lang;
      public class IO {
        public static void println() {}
        public static void println(Object o) {}
      }
    """.trimIndent())
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_8)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import static java.lang.<error descr="Usage of API documented as @since 25+">IO</error>.println;

      class SimpleClass {
          public static void main(String[] args) {
          }
          void foo() {
              String s = "";
              <error descr="Usage of API documented as @since 25+">println</error>();
          }
      }
    """.trimIndent())
  }
  
  @Test
  fun `test non preview level suggested`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_11)
    // Expect 15+, not 13+, as it was in preview in JDK 13
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      class X {
        void test() {
          "xyz".<error descr="Usage of API documented as @since 15+">translateEscapes</error>();
        }
      }
    """)
  }

  @Test
  fun `test language level 24 with JDK 25`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_24)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import <error descr="java.util.concurrent.StructuredTaskScope is a preview API and is disabled by default">java.util.concurrent.StructuredTaskScope</error>;

        class Main {
          static void main() {
              <error descr="Usage of preview API documented as @since 21+"><error descr="java.util.concurrent.StructuredTaskScope is a preview API and is disabled by default">StructuredTaskScope</error></error> a; // JEP 505
              <error descr="Usage of preview API documented as @since 25+"><error descr="java.lang.StableValue is a preview API and is disabled by default">StableValue<String></error></error> b = <error descr="Usage of preview API documented as @since 25+"><error descr="java.lang.StableValue is a preview API and is disabled by default"><caret>StableValue</error></error>.<error descr="Usage of API documented as @since 25+">of</error>("foo");
          }
      }
    """.trimIndent())

    myFixture.runQuickFix("Set language level to 25 (Preview) - Primitive types in patterns, instanceof, and switch (3rd preview)")
    assertEquals(LanguageLevel.JDK_25_PREVIEW, LanguageLevelUtil.getEffectiveLanguageLevel(myFixture.module))
  }

  @Test
  fun `test language level 24 preview with JDK 25`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_24_PREVIEW)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.util.concurrent.StructuredTaskScope;

        class Main {
          static void main() {
              StructuredTaskScope a; // JEP 505
              <error descr="Usage of preview API documented as @since 25+">StableValue<String></error> b = <error descr="Usage of preview API documented as @since 25+"><caret>StableValue</error>.<error descr="Usage of API documented as @since 25+">of</error>("foo");
          }
      }
    """.trimIndent())

    myFixture.runQuickFix("Set language level to 25 (Preview) - Primitive types in patterns, instanceof, and switch (3rd preview)")
    assertEquals(LanguageLevel.JDK_25_PREVIEW, LanguageLevelUtil.getEffectiveLanguageLevel(myFixture.module))
  }

  @Test
  fun `test gatherer language level 22 with JDK 25`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_22)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.util.stream.Gatherers;
      
      class Main {
          public static void main(String[] args) {
              <error descr="Usage of API documented as @since 24+">Gatherers</error> gatherers = null;
          }
      }
    """.trimIndent())
  }

  @Test
  fun `test gatherer language level 22 preview with JDK 25`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_22_PREVIEW)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.util.stream.Gatherers;
      
      class Main {
          public static void main(String[] args) {
              Gatherers gatherers = null;
          }
      }
    """.trimIndent())
  }

  @Test
  fun `test method that will be overridden in a future Java version`() {
    myFixture.setLanguageLevel(LanguageLevel.JDK_1_7)
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import java.util.Comparator;
      
      class MyComparator implements Comparator<String> {
          @Override
          public int compare(String o1, String o2) {
              return 0;
          }
      
          // this method is introduced in Java 8
          public Comparator<String> reversed() { 
              return this;
          }
      }
    """)
  }
}