package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * DAO for user-taught voice phrase aliases.
 */
@Dao
interface LearnedPhraseDao {

    @Query("SELECT * FROM learned_phrases ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<LearnedPhraseEntity>>

    @Query("SELECT * FROM learned_phrases ORDER BY createdAt DESC")
    suspend fun getAllOnce(): List<LearnedPhraseEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(phrase: LearnedPhraseEntity): Long

    @Query("DELETE FROM learned_phrases WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM learned_phrases WHERE id NOT IN (SELECT id FROM learned_phrases ORDER BY createdAt DESC LIMIT :maxCount)")
    suspend fun trimToMaxCount(maxCount: Int = 300)

    @Query("DELETE FROM learned_phrases")
    suspend fun clearAll()
}
