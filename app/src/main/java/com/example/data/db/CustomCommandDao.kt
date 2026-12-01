package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for user-created custom voice commands and multi-step routines.
 */
@Dao
interface CustomCommandDao {

    @Query("SELECT * FROM custom_commands ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<CustomCommandEntity>>

    @Query("SELECT * FROM custom_commands WHERE enabled = 1 ORDER BY createdAt DESC")
    suspend fun getEnabledOnce(): List<CustomCommandEntity>

    @Query("SELECT COUNT(*) FROM custom_commands")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(command: CustomCommandEntity): Long

    @Update
    suspend fun update(command: CustomCommandEntity)

    @Query("DELETE FROM custom_commands WHERE id = :id")
    suspend fun deleteById(id: Long)
}
