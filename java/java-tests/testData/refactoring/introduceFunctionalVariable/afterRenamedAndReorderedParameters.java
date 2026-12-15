import java.util.Comparator;

class Test {
    void foo(int a, int b) {
        Comparator<Integer> integerComparator = (b1, first) -> first - b1;
        int r = integerComparator.compare(b, a);
    }
}