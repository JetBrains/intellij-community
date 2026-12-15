class Base {
    int foo(int a, int b) {
        return 0;
    }
}
class A extends Base {
    int foo(int a, int b) {
        return <selection>a + b</selection>;
    }
}
class B extends Base {
    int foo(int a, int b) {
        return super.foo(a, b) + 1;
    }
}
