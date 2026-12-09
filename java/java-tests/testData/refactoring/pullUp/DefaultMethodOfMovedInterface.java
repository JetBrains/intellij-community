public class Parent {}

interface I {
  default void method() {}
}

class Child extends Parent implements I {
  <caret>
  public void method() {}
}
