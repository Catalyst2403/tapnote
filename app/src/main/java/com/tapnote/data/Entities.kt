package com.tapnote.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class MicSource { WATCH, PHONE }
enum class TriggerSource { WATCH_VOICE, WATCH_MEDIA, PHONE, SLIDER, VOLUME }
/** SAVED = audio kept, not transcribed (no API key set). */
enum class RecordingStatus { RECORDING, QUEUED, TRANSCRIBING, DONE, FAILED, SAVED }
enum class ChunkStatus { RECORDING, PENDING, DONE }

@Entity(tableName = "recordings")
data class Recording(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val durationMs: Long = 0,
    val source: MicSource,
    val trigger: TriggerSource,
    val status: RecordingStatus,
    val transcript: String? = null,
    val error: String? = null,
    /** Human-readable remark, e.g. "Watch mic unavailable, recorded on phone mic". */
    val note: String? = null,
    /** AI notes, written after the transcript: a short title, key points and to-dos (one per line). */
    val title: String? = null,
    val summary: String? = null,
    val todos: String? = null,
)

@Entity(
    tableName = "chunks",
    primaryKeys = ["recordingId", "chunk_index"],
    foreignKeys = [ForeignKey(
        entity = Recording::class,
        parentColumns = ["id"],
        childColumns = ["recordingId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("recordingId")],
)
data class Chunk(
    val recordingId: Long,
    @ColumnInfo(name = "chunk_index") val index: Int,
    val filePath: String,
    val sampleRate: Int,
    val durationMs: Long = 0,
    val status: ChunkStatus,
    val text: String? = null,
)
