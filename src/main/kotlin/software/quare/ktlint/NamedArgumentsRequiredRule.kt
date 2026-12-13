package software.quare.ktlint

import com.pinterest.ktlint.rule.engine.core.api.AutocorrectDecision
import com.pinterest.ktlint.rule.engine.core.api.ElementType.CALL_EXPRESSION
import com.pinterest.ktlint.rule.engine.core.api.ElementType.VALUE_ARGUMENT
import com.pinterest.ktlint.rule.engine.core.api.ElementType.VALUE_ARGUMENT_LIST
import com.pinterest.ktlint.rule.engine.core.api.children20
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.EditorConfig
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.EditorConfigProperty
import org.ec4j.core.model.PropertyType
import org.jetbrains.kotlin.com.intellij.lang.ASTNode
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

class NamedArgumentsRequiredRule :
    QuareRule(
        id = "named-arguments-required",
        usesEditorConfigProperties = setOf(IGNORED_CALLEES_PROPERTY),
    ) {
    private var ignoredCallees = emptySet<String>()

    // Why: their values (keys, flows, format arguments, items) fill one vararg, which a name would only wrap.
    private val varargFunctions = setOf(
        "CompositionLocalProvider",
        "DisposableEffect",
        "LaunchedEffect",
        "appendPathSegments",
        "arrayListOf",
        "arrayOf",
        "booleanArrayOf",
        "byteArrayOf",
        "charArrayOf",
        "combine",
        "commandLine",
        "compareValuesBy",
        "doubleArrayOf",
        "floatArrayOf",
        "flowOf",
        "format",
        "getPluralString",
        "getString",
        "hasLintViolations",
        "hasLintViolationsWithoutAutoCorrect",
        "hashMapOf",
        "hashSetOf",
        "intArrayOf",
        "linkedMapOf",
        "linkedSetOf",
        "listOf",
        "listOfNotNull",
        "longArrayOf",
        "mapOf",
        "maxOf",
        "merge",
        "minOf",
        "mutableListOf",
        "mutableMapOf",
        "mutableSetOf",
        "mutableStateListOf",
        "mutableStateMapOf",
        "parametersOf",
        "persistentListOf",
        "persistentMapOf",
        "persistentSetOf",
        "pluralStringResource",
        "produceState",
        "remember",
        "rememberSaveable",
        "sequenceOf",
        "setOf",
        "setOfNotNull",
        "shortArrayOf",
        "sortedMapOf",
        "sortedSetOf",
        "stringResource",
        "trim",
        "trimEnd",
        "trimStart",
    )

    override fun beforeFirstNode(editorConfig: EditorConfig) {
        ignoredCallees = editorConfig[IGNORED_CALLEES_PROPERTY]
            .split(' ', ',')
            .filter(String::isNotEmpty)
            .toSet()
    }

    override fun beforeVisitChildNodes(
        node: ASTNode,
        emit: (offset: Int, errorMessage: String, canBeAutoCorrected: Boolean) -> AutocorrectDecision,
    ) {
        if (node.elementType != VALUE_ARGUMENT_LIST) return
        val call = node.treeParent?.takeIf { it.elementType == CALL_EXPRESSION }?.psi as? KtCallExpression ?: return
        val calleeName = call.calleeExpression?.text ?: return
        if (calleeName in varargFunctions || calleeName in ignoredCallees) return
        // Why: a Gradle script mostly calls Java APIs (buildConfigField, resValue, commandLine), which take no names.
        if ((call.containingFile as? KtFile)?.isScript() == true) return

        val arguments = node.children20
            .filter { it.elementType == VALUE_ARGUMENT }
            .mapNotNull { it.psi as? KtValueArgument }
            .toList()
        if (arguments.size < MIN_ARGUMENTS) return
        // Why: a spread argument fills a vararg, which only takes a name through an extra `*arrayOf(...)`.
        if (arguments.any { it.getSpreadElement() != null }) return

        val firstPositional = arguments.firstOrNull { !it.isNamed() } ?: return
        // Why: a value of function type, like a callback parameter, can't be called with named arguments.
        if (call.isFunctionTypeValueCall(calleeName)) return
        // Why: a vararg helper of the same file, like a test's passage(book, vararg chapters), takes its values bare.
        if (call.isVarargFunctionOfSameFileCall(calleeName)) return
        emit(firstPositional.node.startOffset, VIOLATION_MESSAGE, false)
    }

    private fun KtCallExpression.isFunctionTypeValueCall(calleeName: String): Boolean {
        val valueName = if (calleeName == "invoke") {
            (parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == this }?.receiverExpression?.text
        } else {
            calleeName
        } ?: return false
        return parents.any { scope ->
            scope.findDeclaredValues().any { it.name == valueName && it.hasFunctionType() }
        }
    }

    private fun KtCallExpression.isVarargFunctionOfSameFileCall(calleeName: String): Boolean {
        val file = containingFile as? KtFile ?: return false
        return file
            .collectDescendantsOfType<KtNamedFunction> { function ->
                function.name == calleeName && function.valueParameters.any { it.isVarArg }
            }.isNotEmpty()
    }

    private fun PsiElement.findDeclaredValues(): List<KtCallableDeclaration> = when (this) {
        is KtFunction -> valueParameters
        is KtClassOrObject -> primaryConstructorParameters + declarations.filterIsInstance<KtProperty>()
        else -> emptyList()
    }

    private fun KtCallableDeclaration.hasFunctionType(): Boolean {
        val typeElement = typeReference?.typeElement
        val unwrapped = (typeElement as? KtNullableType)?.innerType ?: typeElement
        return unwrapped is KtFunctionType
    }

    companion object {
        /*
         * Why: Java methods and Kotlin/Native C or Objective-C functions can't take named arguments, and a linter
         * can't tell them apart from Kotlin ones, so each project lists the ones it calls.
         * PropertyType is a Java class, so its arguments can't be named.
         */
        @Suppress("ktlint:quare:named-arguments-required")
        val IGNORED_CALLEES_PROPERTY: EditorConfigProperty<String> =
            EditorConfigProperty(
                type = PropertyType(
                    "ktlint_quare_named_arguments_ignored_callees",
                    "Callee names whose calls may pass arguments by position, separated by spaces or commas",
                    PropertyType.PropertyValueParser.IDENTITY_VALUE_PARSER,
                    emptySet(),
                ),
                defaultValue = "",
            )

        private const val MIN_ARGUMENTS = 3
        private const val VIOLATION_MESSAGE = "A call with three or more arguments names each of them"
    }
}
