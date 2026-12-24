class J {
    int foo(int a) {
        int[] <caret>ns = {a};
        return ns.length;
    }
}