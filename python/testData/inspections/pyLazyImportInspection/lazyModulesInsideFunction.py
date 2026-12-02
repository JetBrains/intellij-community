__lazy_modules__ = ["os"]

def f():
    <warning descr="lazy imports should appear at module level (will be evaluated eagerly)">import</warning> os
