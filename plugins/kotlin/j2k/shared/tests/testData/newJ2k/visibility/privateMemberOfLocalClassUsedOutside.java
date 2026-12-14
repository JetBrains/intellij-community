class Outer {
    int f() {
        class Local {
            private int x = 1;
        }
        return new Local().x;
    }
}
