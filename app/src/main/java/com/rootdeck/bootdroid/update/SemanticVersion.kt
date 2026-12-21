package com.rootdeck.bootdroid.update

data class SemanticVersion(val parts: List<Int>) : Comparable<SemanticVersion> {

    override fun compareTo(other: SemanticVersion): Int {
        val maxLen = maxOf(parts.size, other.parts.size)
        for (i in 0 until maxLen) {
            val a = parts.getOrElse(i) { 0 }
            val b = other.parts.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    override fun toString(): String = parts.joinToString(".")

    companion object {
        fun parse(raw: String): SemanticVersion? {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V")
                .substringBefore('-')
                .substringBefore('+')
            if (cleaned.isBlank()) return null
            val segments = cleaned.split('.')
            val parsed = segments.map { it.toIntOrNull() ?: return null }
            return SemanticVersion(parsed)
        }
    }
}
