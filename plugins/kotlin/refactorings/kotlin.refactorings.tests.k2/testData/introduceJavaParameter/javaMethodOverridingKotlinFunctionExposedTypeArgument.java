// APPLY_TO_SUPER
class A {
    int x;

    A(int x) {
        this.x = x;
    }
}

class J extends K {
    @Override
    public int foo(int a, int b) {
        return <selection>java.util.Collections.singletonList(new A(a + b))</selection>.size();
    }
}
