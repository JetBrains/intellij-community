package com.jetbrains.python.validation;

import com.intellij.lang.annotation.AnnotationHolder;
import com.intellij.lang.annotation.AnnotationSession;
import com.intellij.lang.annotation.Annotator;
import com.intellij.openapi.util.Key;
import com.intellij.psi.PsiElement;
import com.jetbrains.python.ast.PyAstFile;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@ApiStatus.Internal
public abstract class PyAnnotatorBase implements Annotator {
  private static final Key<Map<Class<?>, Boolean>> ACCEPTED_ANNOTATORS = Key.create("python.acceptedAnnotators");

  @Override
  public final void annotate(@NotNull PsiElement element, @NotNull AnnotationHolder holder) {
    AnnotationSession session = holder.getCurrentAnnotationSession();
    if (!(session.getFile() instanceof PyAstFile pyFile) || isAccepted(pyFile, session)) {
      annotate(element, new PyAnnotationHolder(holder));
    }
  }

  // The visitor filters answer for the file, so one answer serves all elements of a session
  private boolean isAccepted(@NotNull PyAstFile file, @NotNull AnnotationSession session) {
    Map<Class<?>, Boolean> accepted = session.getUserData(ACCEPTED_ANNOTATORS);
    if (accepted == null) {
      // A race makes two maps with the same answers
      accepted = new ConcurrentHashMap<>();
      session.putUserData(ACCEPTED_ANNOTATORS, accepted);
    }
    return accepted.computeIfAbsent(getClass(), file::isAcceptedFor);
  }

  protected abstract void annotate(@NotNull PsiElement element, @NotNull PyAnnotationHolder holder);
}
