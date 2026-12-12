package com.tapnote.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface RecordingDao {
    @Insert
    suspend fun insert(r: Recording): Long

    @Update
    suspend fun update(r: Recording)

    @Query("SELECT * FROM recordings ORDER BY startedAt DESC")
    fun observeAll(): Flow<List<Recording>>

    @Query("SELECT * FROM recordings WHERE id = :id")
    fun observe(id: Long): Flow<Recording?>

    @Query("SELECT * FROM recordings WHERE id = :id")
    suspend fun get(id: Long): Recording?

    @Query("SELECT * FROM recordings WHERE status = :status")
    suspend fun withStatus(status: RecordingStatus): List<Recording>

    @Query("UPDATE recordings SET status = :status, error = :error WHERE id = :id")
    suspend fun setStatus(id: Long, status: RecordingStatus, error: String?)

    @Query("UPDATE recordings SET status = 'DONE', transcript = :transcript, error = NULL WHERE id = :id")
    suspend fun setTranscript(id: Long, transcript: String)

    @Query("UPDATE recordings SET title = :title, summary = :summary, todos = :todos WHERE id = :id")
    suspend fun setNotes(id: Long, title: String?, summary: String?, todos: String?)

    @Query("DELETE FROM recordings WHERE id = :id")
    suspend fun delete(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChunk(c: Chunk)

    @Query("SELECT * FROM chunks WHERE recordingId = :id ORDER BY chunk_index")
    suspend fun chunks(id: Long): List<Chunk>

    @Query("UPDATE chunks SET status = 'DONE', text = :text WHERE recordingId = :id AND chunk_index = :index")
    suspend fun setChunkText(id: Long, index: Int, text: String)

    @Query("UPDATE chunks SET status = 'PENDING', text = NULL WHERE recordingId = :id")
    suspend fun resetChunks(id: Long)
}
