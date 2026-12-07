// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight;

import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A class that represents nullability of a type, including the nullability itself, and the nullability source.
 */
public final class TypeNullability {
  /**
   * Unknown nullability without the source 
   */
  public static final TypeNullability UNKNOWN = new TypeNullability(Nullability.UNKNOWN, NullabilitySource.Standard.NONE);
  /**
   * Mandated not-null nullability
   */
  public static final TypeNullability NOT_NULL_MANDATED = new TypeNullability(Nullability.NOT_NULL, NullabilitySource.Standard.MANDATED);
  /**
   * Known not-null nullability
   */
  public static final TypeNullability NOT_NULL_KNOWN = new TypeNullability(Nullability.NOT_NULL, NullabilitySource.Standard.KNOWN);
  /**
   * Mandated nullable nullability
   */
  public static final TypeNullability NULLABLE_MANDATED = new TypeNullability(Nullability.NULLABLE, NullabilitySource.Standard.MANDATED);
  
  private final @NotNull Nullability myNullability;
  private final @NotNull NullabilitySource mySource;

  public TypeNullability(@NotNull Nullability nullability, @NotNull NullabilitySource source) {
    myNullability = nullability;
    mySource = source;
    if (nullability != Nullability.UNKNOWN && source == NullabilitySource.Standard.NONE) {
      throw new IllegalArgumentException("Source must be specified for non-unknown nullability");
    }
  }

  /**
   * @return the nullability of the type
   */
  public @NotNull Nullability nullability() {
    return myNullability;
  }

  /**
   * @return the source of the nullability information
   */
  public @NotNull NullabilitySource source() {
    return mySource;
  }

  /**
   * @return the same nullability but marked as inherited from a bound.
   * @see NullabilitySource.ExtendsBound
   */
  public @NotNull TypeNullability inherited() {
    NullabilitySource inherited = mySource.inherited();
    return inherited.equals(mySource) ? this : new TypeNullability(myNullability, inherited);
  }

  /**
   * The inverse of {@link #inherited()}
   * @return the same nullability with the {@code inherited from a bound} marker removed
   */
  public @NotNull TypeNullability uninherited() {
    return mySource instanceof NullabilitySource.ExtendsBound
           ? new TypeNullability(myNullability, ((NullabilitySource.ExtendsBound)mySource).boundSource())
           : this;
  }

  /**
   * @param nullability instantiation nullability
   * @return the nullability of the instantiated type parameter,
   * assuming that this object is the declared nullability of the type parameter.
   */
  public @NotNull TypeNullability instantiatedWith(@NotNull TypeNullability nullability) {
    if (this.nullability() == nullability.nullability()) {
      //if we instantiate, let's try to get rid of ExtendsBound, and of an empty source: a usage written outside a null-marked
      //scope has an unspecified nullness that is not backed by anything, so the instantiation keeps its own source
      if (this.source() instanceof NullabilitySource.ExtendsBound || this.source() == NullabilitySource.Standard.NONE) {
        return nullability;
      }
      else {
        return this;
      }
    }
    if (this.nullability() == Nullability.NOT_NULL) {
      return this;
    }
    if (this.nullability() == Nullability.NULLABLE && this.source() instanceof NullabilitySource.ExtendsBound) {
      return nullability;
    }
    if (nullability.nullability() == Nullability.NOT_NULL && this.source() instanceof NullabilitySource.ExtendsBound) {
      return nullability;
    }
    //  Given (in a @NullMarked scope)
    //
    //   interface Cache<V extends @Nullable Object> {}
    //   interface CacheFactory<V extends @Nullable Object> { Cache<@NullnessUnspecified V> createCache(); }
    //
    // createCache() returns Cache<@NullnessUnspecified Object> for a CacheFactory<Object>, but Cache<@Nullable Object>
    // for a CacheFactory<@Nullable Object>.
    if (isUnknownNullability() &&
        nullability.nullability() == Nullability.NULLABLE &&
        !(nullability.source() instanceof NullabilitySource.ExtendsBound)) {
      return nullability;
    }
    if (this.source() == NullabilitySource.Standard.NONE) {
      return nullability;
    }
    return this;
  }

  public @NotNull TypeNullability join(@NotNull TypeNullability other) {
    if (this.nullability() == other.nullability()) {
      if (this.source().equals(other.source())) return this;
      return new TypeNullability(this.nullability(), NullabilitySource.multiSource(Arrays.asList(this.source(), other.source())));
    }
    if (this.nullability() == Nullability.NULLABLE) {
      return this;
    }
    if (other.nullability() == Nullability.NULLABLE) {
      return other;
    }
    return this.nullability() == Nullability.UNKNOWN ? this : other;
  }
  
  public @NotNull TypeNullability meet(@NotNull TypeNullability other) {
    if (this.nullability() == other.nullability()) {
      if (this.source().equals(other.source())) return this;
      // A nullable bound of a type variable allows a not-null instantiation, so it is stricter than an explicit nullable.
      // For example, the meet of `T extends @Nullable Object` and `@Nullable Object` is `T`.
      if (this.nullability() == Nullability.NULLABLE) {
        boolean thisInherited = this.source() instanceof NullabilitySource.ExtendsBound;
        boolean otherInherited = other.source() instanceof NullabilitySource.ExtendsBound;
        if (thisInherited != otherInherited) return thisInherited ? this : other;
      }
      return new TypeNullability(this.nullability(), NullabilitySource.multiSource(Arrays.asList(this.source(), other.source())));
    }
    if (this.nullability() == Nullability.NOT_NULL) {
      return this;
    }
    if (other.nullability() == Nullability.NOT_NULL) {
      return other;
    }
    // The caller is PsiCapturedWildcardType#getUpperBound, which meets the bound of the wildcard with the bound of the
    // captured type parameter. For `Super<T extends @Nullable Object>` the upper bound of the capture of
    // `? extends @NullnessUnspecified Object` stays UNKNOWN
    TypeNullability unspecified = this.nullability() == Nullability.UNKNOWN ? this : other;
    if (unspecified.isUnknownNullability()) {
      return unspecified;
    }
    return this.nullability() == Nullability.NULLABLE ? this : other;
  }
  
  public static @NotNull TypeNullability ofTypeParameter(@NotNull PsiTypeParameter parameter) {
    TypeNullability nullability = intersect(ContainerUtil.map(parameter.getSuperTypes(), PsiType::getNullability)).inherited();
    if (!nullability.equals(UNKNOWN)) {
      return nullability;
    }
    NullableNotNullManager manager = NullableNotNullManager.getInstance(parameter.getProject());
    if (manager != null) {
      NullabilityAnnotationInfo effective = manager.findOwnNullabilityInfo(parameter);
      if (effective != null) {
        return effective.toTypeNullability().inherited();
      }
      NullabilityAnnotationInfo typeUseNullability = manager.findDefaultTypeUseNullability(parameter);
      if (typeUseNullability != null) {
        return typeUseNullability.toTypeNullability().inherited();
      }
    }
    return UNKNOWN;
  }

  /**
   * @param collection type nullabilities to intersect
   * @return the intersection of the type nullabilities in the collection
   */
  public static @NotNull TypeNullability intersect(@NotNull Collection<@NotNull TypeNullability> collection) {
    if (collection.isEmpty()) return UNKNOWN;
    if (collection.size() == 1) return collection.iterator().next();
    Map<Nullability, Set<NullabilitySource>> map = collection.stream().collect(Collectors.groupingBy(
      TypeNullability::nullability, Collectors.mapping(TypeNullability::source, Collectors.toSet())));
    // According to Jspecify the order is the next: NOT_NULL -> UNKNOWN -> NULLABLE.
    Set<NullabilitySource> sources = map.get(Nullability.NOT_NULL);
    if (sources != null) {
      return new TypeNullability(Nullability.NOT_NULL, NullabilitySource.multiSource(sources));
    }
    sources = map.get(Nullability.UNKNOWN);
    if (sources != null) {
      return new TypeNullability(Nullability.UNKNOWN, NullabilitySource.multiSource(sources));
    }
    sources = map.get(Nullability.NULLABLE);
    if (sources != null) {
      return new TypeNullability(Nullability.NULLABLE, NullabilitySource.multiSource(sources));
    }
    return UNKNOWN;
  }
  
  @Override
  public boolean equals(Object o) {
    if (o == null || getClass() != o.getClass()) return false;

    TypeNullability that = (TypeNullability)o;
    return myNullability == that.myNullability && mySource.equals(that.mySource);
  }

  @Override
  public int hashCode() {
    int result = myNullability.hashCode();
    result = 31 * result + mySource.hashCode();
    return result;
  }

  @Override
  public String toString() {
    return myNullability + " (" + mySource + ")";
  }

  /**
   * @return this object in the form of {@link NullabilityAnnotationInfo} if conversion is possible, null otherwise.
   */
  public @Nullable NullabilityAnnotationInfo toNullabilityAnnotationInfo() {
    NullabilitySource source = source();
    boolean isExtended = false;
    if (source instanceof NullabilitySource.ExtendsBound) {
      source = ((NullabilitySource.ExtendsBound)source).boundSource();
      isExtended = true;
    }
    if (source instanceof NullabilitySource.MultiSource) {
      source = ((NullabilitySource.MultiSource)source).sources().iterator().next();
    }
    if (source instanceof NullabilitySource.ExplicitAnnotation) {
      NullabilityAnnotationInfo info =
        new NullabilityAnnotationInfo(((NullabilitySource.ExplicitAnnotation)source).annotation(), nullability(), false);
      if (isExtended) {
        info = info.setExtendedBounds();
      }
      return info;
    }
    if (source instanceof NullabilitySource.ContainerAnnotation) {
      return new NullabilityAnnotationInfo(((NullabilitySource.ContainerAnnotation)source).annotation(), nullability(), true);
    }
    return null;
  }

  /**
   * @return true if this object represents unknown nullability, false otherwise
   */
  public boolean isUnknownNullability() {
    return myNullability == Nullability.UNKNOWN;
  }
}
