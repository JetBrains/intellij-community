// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fixtures;

/** No unit; its static nested class with a test is a unit. */
abstract class AbstractHolder {
  public static class NestedTest {
    @Test
    public void nested() {
    }
  }
}

/** No unit; its member class, which is static, is a unit. */
interface InterfaceHolder {
  class NestedTest {
    @Test
    public void nested() {
    }
  }
}

/** A unit by its inner class with a test, as a `@Nested` class makes its outer class one. */
class JavaNestedOuter {
  class Inner {
    @Test
    public void inner() {
    }
  }
}

/** No unit, and its local and anonymous classes with tests are no units either. */
class JavaLocalHolder {
  Runnable make() {
    class LocalTest {
      @Test
      public void local() {
      }
    }
    new LocalTest().local();
    return new Runnable() {
      @Test
      public void anonymous() {
      }

      @Override
      public void run() {
      }
    };
  }
}

/** No unit; its private static nested class with a test is a unit. */
class PrivateHolder {
  private static class Hidden {
    @Test
    void hidden() {
    }
  }
}
