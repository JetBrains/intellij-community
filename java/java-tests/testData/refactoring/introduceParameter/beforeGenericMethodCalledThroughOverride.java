import java.util.ArrayList;

class A {
  <T> void foo(T t) {
    Object o = <selection>new ArrayList<T>()</selection>;
  }
}
class B extends A {
  @Override
  <T> void foo(T t) {}

  void bar() {
    foo("x");
  }
}
