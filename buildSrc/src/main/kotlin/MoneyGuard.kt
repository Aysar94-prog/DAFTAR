import java.io.File

/**
 * Enforces two non-negotiable rules (IMPLEMENTATION-GUIDE §3, DR-10, 06 §11):
 *  1. No binary floating point for money: a money-like name typed as Double/Float is rejected.
 *  2. No money values in android.util.Log calls.
 * A line may opt out with the marker comment `money-guard:ignore` (requires reviewer approval).
 */
object MoneyGuard {
    data class Violation(val file: String, val line: Int, val rule: String, val text: String) {
        override fun toString() = "$file:$line [$rule] ${text.trim()}"
    }

    private const val IGNORE = "money-guard:ignore"
    private const val MONEY_WORDS = "amount|money|balance|price|total|minor|fee|payment|debt|income|expense"

    private val floatMoney = Regex(
        """\b\w*(?:$MONEY_WORDS)\w*\s*:\s*(?:Double|Float)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val logMoney = Regex(
        """\bLog\.[vdiwe]\s*\(.*\b(?:Money|$MONEY_WORDS)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun scanText(fileName: String, text: String): List<Violation> =
        text.lineSequence().mapIndexedNotNull { index, line ->
            when {
                line.contains(IGNORE) -> null
                floatMoney.containsMatchIn(line) -> Violation(fileName, index + 1, "FLOAT_MONEY", line)
                logMoney.containsMatchIn(line) -> Violation(fileName, index + 1, "LOG_MONEY", line)
                else -> null
            }
        }.toList()

    fun scanTree(root: File): List<Violation> =
        root.walkTopDown()
            .onEnter { it.name !in setOf("build", ".gradle", ".git", "buildSrc", "docs", ".ai-planner") }
            .filter { it.isFile && it.extension in setOf("kt", "kts", "java") }
            .filter { file -> file.invariantSeparatorsPath.let { "/src/main/" in it || "/src/debug/" in it || "/src/release/" in it } }
            .flatMap { scanText(it.relativeTo(root).path, it.readText()) }
            .toList()
}
