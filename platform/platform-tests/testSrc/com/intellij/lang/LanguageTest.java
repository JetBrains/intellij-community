// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.extensions.DefaultPluginDescriptor;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

public class LanguageTest {
  @Test
  public void testTransitiveDialects() {
    class MyLang extends Language {
      private MyLang() {
        super("MyTestLangID");
      }
    }
    MyLang MY_LANG = new MyLang();
    class MyLangDialect1 extends Language {
      private MyLangDialect1() {
        super(MY_LANG, "MyLangDialect1");
      }

      @Override
      public void registerDialect(@NotNull Language dialect) {
        super.registerDialect(dialect);
      }
    }
    MyLangDialect1 MY_LANG_DIALECT1 = new MyLangDialect1();
    class MyLangDialect11 extends Language {
      private MyLangDialect11() {
        super(MY_LANG_DIALECT1, "MyLangDialect11");
      }
    }
    MyLangDialect11 MY_LANG_DIALECT11 = new MyLangDialect11();

    try {
      assertThat(MY_LANG.getDialects()).containsExactlyInAnyOrder(MY_LANG_DIALECT1);
      assertThat(MY_LANG_DIALECT1.getDialects()).containsExactlyInAnyOrder(MY_LANG_DIALECT11);
      assertThat(MY_LANG_DIALECT11.getDialects()).isEmpty();

      assertThat(MY_LANG.getTransitiveDialects()).containsExactlyInAnyOrder(MY_LANG_DIALECT1, MY_LANG_DIALECT11);
      assertThat(MY_LANG_DIALECT1.getTransitiveDialects()).containsExactlyInAnyOrder(MY_LANG_DIALECT11);
      assertThat(MY_LANG_DIALECT11.getTransitiveDialects()).isEmpty();

      MY_LANG_DIALECT11.unregisterLanguage(new DefaultPluginDescriptor(PluginManagerCore.CORE_PLUGIN_ID));
      assertThat(MY_LANG.getDialects()).containsExactlyInAnyOrder(MY_LANG_DIALECT1);
      assertThat(MY_LANG_DIALECT1.getDialects()).isEmpty();

      assertThat(MY_LANG.getTransitiveDialects()).containsExactlyInAnyOrder(MY_LANG_DIALECT1);
      assertThat(MY_LANG_DIALECT1.getTransitiveDialects()).isEmpty();


      class MyLangDialect12 extends Language {
        private MyLangDialect12() {
          super("MyLangDialect12");
        }
      }
      MyLangDialect12 MY_LANG_DIALECT12 = new MyLangDialect12();
      MY_LANG_DIALECT1.registerDialect(MY_LANG_DIALECT12);
      assertThat(MY_LANG.getDialects()).containsExactlyInAnyOrder(MY_LANG_DIALECT1);
      assertThat(MY_LANG_DIALECT1.getDialects()).containsExactlyInAnyOrder(MY_LANG_DIALECT12);

      assertThat(MY_LANG.getTransitiveDialects()).containsExactlyInAnyOrder(MY_LANG_DIALECT1, MY_LANG_DIALECT12);
      assertThat(MY_LANG_DIALECT1.getTransitiveDialects()).containsExactlyInAnyOrder(MY_LANG_DIALECT12);

      MY_LANG_DIALECT12.unregisterLanguage(new DefaultPluginDescriptor(PluginManagerCore.CORE_PLUGIN_ID));
      // MyLangDialect12 might leak because of leaky "MY_LANG_DIALECT1.registerDialect(MY_LANG_DIALECT12);" API, so the manual "unregisterDialect" is needed
      MY_LANG_DIALECT1.unregisterDialect(MY_LANG_DIALECT12);

      MY_LANG_DIALECT1.unregisterLanguage(new DefaultPluginDescriptor(PluginManagerCore.CORE_PLUGIN_ID));
      assertThat(MY_LANG.getDialects()).isEmpty();

      assertThat(MY_LANG.getTransitiveDialects()).isEmpty();
    }
    finally {
      MY_LANG.unregisterLanguage(new DefaultPluginDescriptor(PluginManagerCore.CORE_PLUGIN_ID));
    }
  }
}

