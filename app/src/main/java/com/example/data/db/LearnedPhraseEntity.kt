package com.example.data.db

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Stores user-taught voice phrase aliases learned locally in Room.
 *
 * When Thia asks "Aap kya karna chahte hain?" and the user responds with a clear known
 * command, Thia executes it and records `(spokenPhrase -> canonicalCommand)` here so
 * future invocations run 100% offline with zero delay.
 */
@Immutable
@Entity(
    tableName = "learned_phrases",
    indices = [Index(value = ["spokenPhrase"], unique = true)]
)
data class LearnedPhraseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val spokenPhrase: String,
    val canonicalCommand: String,
    val actionLabel: String = "",
    val createdAt: Long = System.currentTimeMillis()
)
