class Base {
    int foo(int anObject) {
        return 0;
    }
}
class A extends Base {
    int foo(int anObject) {
        return anObject;
    }
}
class B extends Base {
    int foo(int anObject) {
        return super.foo(anObject) + 1;
    }
}
