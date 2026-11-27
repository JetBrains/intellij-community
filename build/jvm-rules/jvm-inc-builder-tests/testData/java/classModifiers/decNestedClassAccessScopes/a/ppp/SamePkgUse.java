package ppp;
public class SamePkgUse { int x = Outer.Nested.f(); }  // same package: must stay legal and be recompiled (its InnerClasses entry keeps a copy of the flags of Nested)
