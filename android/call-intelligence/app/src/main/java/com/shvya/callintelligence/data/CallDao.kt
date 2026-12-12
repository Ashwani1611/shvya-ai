package com.shvya.callintelligence.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
abstract class CallDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertCall(call: LocalCall): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertQueue(item: SyncQueueItem): Long

    @Query("SELECT * FROM sync_queue ORDER BY priority DESC, createdAt ASC LIMIT :limit")
    abstract suspend fun pendingQueue(limit: Int = 50): List<SyncQueueItem>

    @Query("SELECT * FROM calls WHERE id = :id LIMIT 1")
    abstract suspend fun callById(id: Long): LocalCall?

    @Query("SELECT * FROM calls WHERE sourceCallId = :sourceId LIMIT 1")
    abstract suspend fun callBySourceId(sourceId: String): LocalCall?

    @Query("UPDATE calls SET status = 'missed', direction = 'incoming', eventUuid = :eventUuid, syncStatus = 'pending' WHERE id = :id AND status = 'unknown'")
    abstract suspend fun resolveMissedCall(id: Long, eventUuid: String): Int

    @Query("SELECT * FROM calls WHERE status = 'answered' AND syncStatus = 'synced' AND remoteCallId != '' ORDER BY endedAt DESC LIMIT 50")
    abstract suspend fun recordedCallChoices(): List<LocalCall>

    @Query("SELECT * FROM calls WHERE remoteCallId = :remoteId AND status = 'answered' LIMIT 1")
    abstract suspend fun answeredCallByRemoteId(remoteId: String): LocalCall?

    @Transaction
    open suspend fun saveNotificationCall(call: LocalCall) {
        val existing = callBySourceId(call.sourceCallId)
        if (existing == null) {
            insertCallAndQueue(call)
        } else if (call.status == "missed" && resolveMissedCall(existing.id, call.eventUuid) > 0) {
            insertQueue(SyncQueueItem(callLocalId = existing.id))
        }
    }

    @Query("SELECT * FROM calls WHERE syncStatus IN ('pending', 'syncing', 'failed') ORDER BY endedAt DESC LIMIT 50")
    abstract suspend fun unsyncedCalls(): List<LocalCall>

    @Query("SELECT * FROM calls WHERE status = 'answered' AND talkDurationSeconds > 0 AND endedAt BETWEEN :earliest AND :latest")
    abstract suspend fun recordingCandidates(earliest: Long, latest: Long): List<LocalCall>

    @Query("SELECT * FROM calls WHERE endedAt BETWEEN :earliest AND :latest")
    abstract suspend fun allRecordingCandidates(earliest: Long, latest: Long): List<LocalCall>

    @Query("SELECT COUNT(*) FROM sync_queue")
    abstract suspend fun pendingCallCount(): Int

    @Query("SELECT COUNT(*) FROM calls WHERE syncStatus = 'failed'")
    abstract suspend fun failedCallCount(): Int

    @Query("DELETE FROM sync_queue WHERE id = :id")
    abstract suspend fun deleteQueue(id: Long)

    @Query(
        "UPDATE calls SET syncStatus = :status, retryCount = :retryCount, " +
            "lastError = :error, remoteCallId = :remoteId WHERE id = :callId"
    )
    abstract suspend fun updateSyncState(
        callId: Long,
        status: String,
        retryCount: Int,
        error: String,
        remoteId: String = "",
    )

    @Transaction
    open suspend fun finishCallSync(queue: SyncQueueItem, status: String, retryCount: Int, error: String, remoteId: String, expectedEvent: String) {
        if (callById(queue.callLocalId)?.eventUuid != expectedEvent) return
        updateSyncState(queue.callLocalId, status, retryCount, error, remoteId)
        deleteQueue(queue.id)
    }

    @Query(
        "UPDATE sync_queue SET retryCount = :retryCount, lastError = :error " +
            "WHERE id = :queueId"
    )
    abstract suspend fun updateQueueRetry(
        queueId: Long,
        retryCount: Int,
        error: String,
    )

    @Insert
    abstract suspend fun insertPendingAction(action: PendingAction): Long

    @Query("SELECT * FROM pending_actions ORDER BY createdAt ASC LIMIT :limit")
    abstract suspend fun pendingActions(limit: Int = 50): List<PendingAction>

    @Query("DELETE FROM pending_actions WHERE id = :id")
    abstract suspend fun deletePendingAction(id: Long)

    @Query("UPDATE pending_actions SET retryCount = :retryCount, lastError = :error WHERE id = :id")
    abstract suspend fun updatePendingAction(id: Long, retryCount: Int, error: String)

    @Query("SELECT (SELECT COUNT(*) FROM sync_queue) + (SELECT COUNT(*) FROM pending_actions)")
    abstract suspend fun pendingCount(): Int

    @Transaction
    open suspend fun insertCallAndQueue(call: LocalCall): Long {
        val callId = insertCall(call)
        if (callId > 0) {
            insertQueue(SyncQueueItem(callLocalId = callId))
        }
        return callId
    }
}
