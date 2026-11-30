package com.lectorlibros.es

data class BookMeta(
    val id: String,
    val title: String,
    val format: String,
    val totalSentences: Int,
    var currentIndex: Int = 0,
    var lastOpened: Long = System.currentTimeMillis()
)

data class PlaybackState(
    val bookId: String? = null,
    val bookTitle: String = "Lector Libros ES",
    val currentIndex: Int = 0,
    val totalSentences: Int = 0,
    val isPlaying: Boolean = false,
    val speed: Float = 1.0f,
    val voiceName: String = "Español (España)",
    val sleepTimerRemainingSec: Int = 0
)
