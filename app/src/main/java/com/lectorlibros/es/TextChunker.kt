package com.lectorlibros.es

object TextChunker {

    private const val MAX_CHUNK_LENGTH = 360

    fun splitIntoSentences(rawText: String): List<String> {
        val cleaned = rawText
            .replace("
", "
")
            .replace("", "
")
            .replace(Regex("-
(?=[a-záéíóúüñ])"), "")
            .replace(Regex("[ 	]+"), " ")
            .replace(Regex("
{3,}"), "

")
            .trim()

        if (cleaned.isEmpty()) return emptyList()

        val result = mutableListOf<String>()
        val paragraphs = cleaned.split(Regex("
{2,}"))

        for (paragraph in paragraphs) {
            val normalizedParagraph = paragraph
                .replace("
", " ")
                .replace(Regex("\s+"), " ")
                .trim()

            if (normalizedParagraph.isEmpty()) continue

            val sentenceRegex = Regex("(?<=[.!?…])\s+(?=[A-ZÁÉÍÓÚÜÑ¿¡«"—-])|(?=\s+—)")
            val rawSentences = normalizedParagraph.split(sentenceRegex)

            for (sentence in rawSentences) {
                val s = sentence.trim()
                if (s.isEmpty()) continue
                if (s.length <= MAX_CHUNK_LENGTH) {
                    result.add(s)
                } else {
                    result.addAll(splitLongSentence(s))
                }
            }
        }
        return result
    }

    private fun splitLongSentence(sentence: String): List<String> {
        val parts = mutableListOf<String>()
        var remaining = sentence

        while (remaining.length > MAX_CHUNK_LENGTH) {
            val window = remaining.substring(0, MAX_CHUNK_LENGTH)
            var splitIdx = maxOf(
                window.lastIndexOf("; "),
                window.lastIndexOf(": "),
                window.lastIndexOf(", ")
            )
            if (splitIdx < MAX_CHUNK_LENGTH / 3) {
                splitIdx = window.lastIndexOf(' ')
            }
            if (splitIdx <= 0) {
                splitIdx = MAX_CHUNK_LENGTH
            } else {
                splitIdx += 1
            }

            val chunk = remaining.substring(0, splitIdx).trim()
            if (chunk.isNotEmpty()) parts.add(chunk)
            remaining = remaining.substring(splitIdx).trim()
        }

        if (remaining.isNotEmpty()) {
            parts.add(remaining)
        }
        return parts
    }
}
