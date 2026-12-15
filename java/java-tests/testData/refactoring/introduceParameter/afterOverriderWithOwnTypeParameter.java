import java.util.ArrayList;
import java.util.List;

class A<T> {
  void foo(List<T> l, ArrayList<T> anObject) {
    Object o = anObject;
  }
}
class B<U> extends A<U> {
  void foo(List<U> l, ArrayList<U> anObject) {}
}
