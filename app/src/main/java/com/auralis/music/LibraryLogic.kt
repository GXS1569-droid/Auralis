package com.auralis.music

internal object LibraryLogic {
    fun updatedRecentIds(currentId: String, previousIds: List<String>, limit: Int = 30): List<String> {
        if (currentId.isBlank() || limit <= 0) return previousIds.take(limit.coerceAtLeast(0))
        return (listOf(currentId) + previousIds.filterNot { it == currentId }).take(limit)
    }

    fun playlistQueue(libraryIds: List<String>, playlistIds: Set<String>): List<String> =
        libraryIds.filter { it in playlistIds }
}
