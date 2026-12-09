public class Parent implements I {}

interface I {
  default void method() {}
}

class Child extends Parent {
  
  public void method() {}
}
