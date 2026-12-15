import java.util.ArrayList;
import java.util.List;

class A<T> {
  void foo(List<T> l) {}
}
class B<U> extends A<U> {
  void foo(List<U> l) {
    Object o = <selection>new ArrayList<U>()</selection>;
  }
}
class C<V> extends A<V> {
  void foo(List<V> l) {}
}
