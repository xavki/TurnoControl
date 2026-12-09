package com.turnocontrol.data

import androidx.room.withTransaction
import com.turnocontrol.data.accounts.OperationGate
import com.turnocontrol.domain.DataFormat
import com.turnocontrol.domain.sync.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * Review after restoring a backup into a linked database (0.4.0, decision D4-10; docs/ARQUITECTURA_0.4.0.md §9).
 * A restore sets SyncState.restoreReviewRequired and synchronization stops. To resume it:
 *  1. the whole account is pulled from the server into memory (nothing local changes);
 *  2. LinkMergePlanner compares the restored data (as "guest") with the account (as "account"): the same preview,
 *     decisions and reinforced confirmation as the first linking;
 *  3. on confirmation, ONE transaction under the operation gate writes the chosen local data, rebuilds the server
 *     knowledge and the outgoing queue from the server's versions, and clears the flag.
 * Restored sick-leave days stay local (LOCAL_ONLY, D4-1): counted apart, never uploaded.
 */

/** The account as pulled for one review. Kept in memory between the preview and the confirmation. */
class ReviewSnapshot internal constructor(val plan: LinkPlan, internal val remote: Map<RecordKey, RemoteRecord>, internal val cursor: Long) {
    val sickLeaveKept get() = plan.count(LinkKind.LOCAL_ONLY)
}

sealed interface ReviewOutcome {
    data class Applied(val uploaded: Int, val takenFromAccount: Int, val localOnly: Int) : ReviewOutcome
    data object NotRequired : ReviewOutcome
    data object Cancelled : ReviewOutcome
    data class NeedsDecisions(val keys: List<RecordKey>) : ReviewOutcome
    data class NeedsAcknowledgement(val keys: List<RecordKey>) : ReviewOutcome
    data class Invalid(val reason: String) : ReviewOutcome
    /** The local data changed since the preview: show a new one. */
    data object PlanChanged : ReviewOutcome
}

class RestoreReview(private val db: TurnoDatabase, private val gate: OperationGate) {
    private val order = listOf(SyncEntity.PROFILE, SyncEntity.CONTRACT, SyncEntity.PAY_RULE, SyncEntity.SCHEDULED_DAY, SyncEntity.PAYSLIP)

    suspend fun required(): Boolean = db.sync().state()?.let { it.accountId != null && it.restoreReviewRequired } == true

    /** Pulls the whole account (network, no transaction) and builds the preview. Null when no review is pending. */
    suspend fun preview(transport: SyncTransport, pageSize: Int = SyncEngine.PAGE_SIZE): ReviewSnapshot? = withContext(Dispatchers.IO) {
        val state = db.sync().state() ?: return@withContext null
        if (state.accountId == null || !state.restoreReviewRequired) return@withContext null
        if (transport.accountId != state.accountId) throw SyncUnauthorizedException()
        val remote = linkedMapOf<RecordKey, RemoteRecord>()
        var cursor = 0L
        while (true) {
            val page = transport.pull(cursor, pageSize)
            if (page.hasMore && page.nextCursor <= cursor) throw SyncTransportException("El servidor no avanzó el cursor.")
            page.changes.forEach { remote[it.key] = it }
            cursor = maxOf(cursor, page.nextCursor)
            if (!page.hasMore) break
        }
        ReviewSnapshot(plan(SyncRecords.all(db), remote), remote, cursor)
    }

    private fun unusable(r: RemoteRecord) = r.dataFormat > SYNC_DATA_FORMAT || r.key.entity !in SyncRecords.storedEntities ||
        (!r.deleted && (r.payload == null || SyncCodecs.validationError(r.key, r.payload, r.dataFormat) != null))
    private fun accountRecords(remote: Map<RecordKey, RemoteRecord>): Map<RecordKey, LocalRecord> =
        remote.values.filter { !it.deleted && !unusable(it) }.associate { it.key to LocalRecord.Shared(it.payload!!) }
    private fun known(remote: Map<RecordKey, RemoteRecord>) = remote.mapValues { (_, r) -> KnownVersion(r.version, r.deleted, r.payload) }
    private fun plan(local: Map<RecordKey, LocalRecord>, remote: Map<RecordKey, RemoteRecord>) =
        LinkMergePlanner.plan(local, accountRecords(remote), known(remote), remote.values.filter(::unusable).map { it.key }.toSet())

    suspend fun apply(snapshot: ReviewSnapshot, decisions: Map<RecordKey, Resolution>, acknowledgeReplacements: Boolean): ReviewOutcome =
        gate.operation("restore-review") {
            withContext(Dispatchers.IO) {
                db.withTransaction {
                    val dao = db.sync()
                    val state = dao.state()
                    if (state?.accountId == null || !state.restoreReviewRequired) return@withTransaction ReviewOutcome.NotRequired
                    val current = SyncRecords.all(db)
                    val plan = plan(current, snapshot.remote)
                    if (plan.id != snapshot.plan.id) return@withTransaction ReviewOutcome.PlanChanged
                    val account = accountRecords(snapshot.remote)
                    val ready = when (val r = LinkMergePlanner.resolve(plan, account, decisions, acknowledgeReplacements)) {
                        is LinkResolution.Ready -> r
                        is LinkResolution.NeedsDecisions -> return@withTransaction ReviewOutcome.NeedsDecisions(r.keys)
                        is LinkResolution.NeedsAcknowledgement -> return@withTransaction ReviewOutcome.NeedsAcknowledgement(r.replacements)
                        LinkResolution.Cancelled -> return@withTransaction ReviewOutcome.Cancelled
                        is LinkResolution.Invalid -> return@withTransaction ReviewOutcome.Invalid(r.reason)
                    }
                    // Final local state: the account, plus the restored records the user chose (sick leave stays local).
                    val final = account.toMutableMap().apply { ready.changes.forEach { (k, v) -> if (v == null) remove(k) else put(k, v) } }
                    val written = (current.keys + final.keys).filter { current[it] != final[it] }.sortedBy { order.indexOf(it.entity) }
                    written.forEach { key -> check(SyncRecords.apply(db, key, final[key])) { "Este dispositivo no puede guardar $key." } }

                    val known = known(snapshot.remote)
                    var replica = Replica(state.accountId, state.deviceId, known = known, nextOperation = state.nextOperation)
                    ready.changes.forEach { (key, value) -> replica = SyncEngine.stageChange(replica, key, value, OperationIds.Random) }
                    dao.deleteRecordStates(); dao.insertRecordStates(known.map { (k, v) -> SyncRecordState(k.entity.name, k.key, v.version, v.deleted, v.payload?.text) })
                    dao.deleteOutbox(); dao.insertOutbox(replica.outbox.map { it.row() })
                    dao.deleteConflicts()
                    dao.deleteQuarantine(); dao.insertQuarantine(snapshot.remote.values.filter(::unusable).map { r ->
                        val parked = r.key.entity !in SyncRecords.storedEntities && r.dataFormat <= SYNC_DATA_FORMAT
                        SyncQuarantine(r.key.entity.name, r.key.key, r.version, r.seq, r.deleted, r.dataFormat, r.payload?.text, r.operationId,
                            if (parked) SyncStore.PARKED else "Formato no admitido o datos no válidos.", SYNC_DATA_FORMAT, DataFormat.ROOM_SCHEMA_VERSION)
                    })
                    dao.updateState(state.copy(cursor = snapshot.cursor, nextOperation = replica.nextOperation, restoreReviewRequired = false))
                    val uploaded = replica.outbox.size
                    ReviewOutcome.Applied(uploaded, written.count { final[it] is LocalRecord.Shared && it !in ready.changes }, ready.localOnly.size)
                }
            }
        }
}
