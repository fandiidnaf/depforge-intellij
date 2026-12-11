package dev.fandiidnaf.depforge.repo

enum class VersionBump(val label: String) {
    PATCH("Patch"),
    MINOR("Minor"),
    MAJOR("Major"),
    OTHER("Update")
}

object VersionComparator : Comparator<String> {

    private val preReleaseRegex = Regex("""(?i)(?:^|[-_.])(alpha|beta|rc|cr|m\d+|dev|snapshot|preview|eap)(?:[-_.\d]|$)""")
    private val tokenSplitRegex = Regex("""(?<=\d)(?=\D)|(?<=\D)(?=\d)|[.\-_+]""")

    fun isPreRelease(version: String): Boolean = preReleaseRegex.containsMatchIn(version)

    override fun compare(a: String, b: String): Int {
        val tokensA = tokenize(a)
        val tokensB = tokenize(b)
        val maxLen = maxOf(tokensA.size, tokensB.size)

        for (i in 0 until maxLen) {
            val ta = tokensA.getOrNull(i)
            val tb = tokensB.getOrNull(i)

            if (ta == null && tb == null) return 0
            if (ta == null) {
                return if (tb != null && isQualifier(tb)) 1 else -1
            }
            if (tb == null) {
                return if (isQualifier(ta)) -1 else 1
            }

            val numA = ta.toLongOrNull()
            val numB = tb.toLongOrNull()

            val cmp = when {
                numA != null && numB != null -> numA.compareTo(numB)
                numA != null -> 1 // numeric beats pre-release qualifier
                numB != null -> -1
                else -> qualifierRank(ta).compareTo(qualifierRank(tb)).let {
                    if (it != 0) it else ta.lowercase().compareTo(tb.lowercase())
                }
            }
            if (cmp != 0) return cmp
        }
        return 0
    }

    fun classifyBump(current: String, candidate: String): VersionBump {
        val curParts = numericPrefix(current)
        val newParts = numericPrefix(candidate)
        if (curParts.isEmpty() || newParts.isEmpty()) return VersionBump.OTHER
        val cMaj = curParts.getOrElse(0) { 0 }
        val cMin = curParts.getOrElse(1) { 0 }
        val cPat = curParts.getOrElse(2) { 0 }
        val nMaj = newParts.getOrElse(0) { 0 }
        val nMin = newParts.getOrElse(1) { 0 }
        val nPat = newParts.getOrElse(2) { 0 }
        return when {
            nMaj != cMaj -> VersionBump.MAJOR
            nMin != cMin -> VersionBump.MINOR
            nPat != cPat -> VersionBump.PATCH
            else -> VersionBump.OTHER
        }
    }

    fun numericPrefix(version: String): List<Long> {
        val core = version.substringBefore('-').substringBefore('+')
        return core.split('.').mapNotNull { it.toLongOrNull() }
    }

    private fun tokenize(version: String): List<String> {
        return version.split(tokenSplitRegex).filter { it.isNotBlank() }
    }

    private fun isQualifier(token: String): Boolean {
        return token.toLongOrNull() == null
    }

    private fun qualifierRank(token: String): Int {
        val t = token.lowercase()
        return when {
            t == "dev" -> 1
            t == "snapshot" -> 2
            t == "alpha" || t == "a" -> 3
            t == "beta" || t == "b" -> 4
            t.startsWith("m") && t.drop(1).all { it.isDigit() } -> 5
            t == "rc" || t == "cr" -> 6
            t == "ga" || t == "final" || t == "release" -> 8
            else -> 7
        }
    }
}
