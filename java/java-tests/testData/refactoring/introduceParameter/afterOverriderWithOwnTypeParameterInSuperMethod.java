import java.util.ArrayList;
import java.util.List;

class A<T> {
  void foo(List<T> l, ArrayList<T> anObject) {}
}
class B<U> extends A<U> {
  void foo(List<U> l, ArrayList<U> anObject) {
    Object o = anObject;
  }
}
class C<V> extends A<V> {
  void foo(List<V> l, ArrayList<V> anObject) {}
}
