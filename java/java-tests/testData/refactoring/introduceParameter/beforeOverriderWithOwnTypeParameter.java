import java.util.ArrayList;
import java.util.List;

class A<T> {
  void foo(List<T> l) {
    Object o = <selection>new ArrayList<T>()</selection>;
  }
}
class B<U> extends A<U> {
  void foo(List<U> l) {}
}
