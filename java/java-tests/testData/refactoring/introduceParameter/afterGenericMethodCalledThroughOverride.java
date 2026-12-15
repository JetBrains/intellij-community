import java.util.ArrayList;

class A {
  <T> void foo(T t, ArrayList<T> anObject) {
    Object o = anObject;
  }
}
class B extends A {
  @Override
  <T> void foo(T t, ArrayList<T> anObject) {}

  void bar() {
    foo("x", new ArrayList<String>());
  }
}
