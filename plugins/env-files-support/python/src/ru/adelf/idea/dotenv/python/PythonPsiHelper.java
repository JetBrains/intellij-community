package ru.adelf.idea.dotenv.python;

import com.intellij.psi.util.QualifiedName;
import com.jetbrains.python.ast.PyAstCallExpression;
import com.jetbrains.python.ast.PyAstExpression;
import com.jetbrains.python.ast.PyAstReferenceExpression;
import com.jetbrains.python.ast.PyAstSubscriptionExpression;

final class PythonPsiHelper {

    /**
     * Checks os.environ.get("") call
     * @param callExpression checking element
     * @return true if
     */
    static boolean checkGetMethodCall(PyAstCallExpression callExpression) {

        PyAstExpression callee = callExpression.getCallee();

        if(!(callee instanceof PyAstReferenceExpression)) {
            return false;
        }

        QualifiedName qualifiedName = ((PyAstReferenceExpression) (callee)).asQualifiedName();

        if(qualifiedName == null) {
            return false;
        }

        String name = qualifiedName.toString();

        return name.equals("os.environ.get") || name.equals("os.getenv");
    }

    /**
     * Checks os.environ[""] call
     * @param subscription checking element
     * @return true if
     */
    static boolean checkIndexCall(PyAstSubscriptionExpression subscription) {
        QualifiedName qualifiedName = subscription.asQualifiedName();

        if(qualifiedName == null) {
            return false;
        }

        String name = qualifiedName.toString();

        return name.equals("os.environ.__getitem__");
    }
}
