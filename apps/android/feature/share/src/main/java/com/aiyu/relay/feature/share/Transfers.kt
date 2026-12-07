package com.aiyu.relay.feature.share

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
enum class TransferState {
    Active,

    /** The link dropped: a send waits for the computer, a receive keeps its partial file to resume. */
    Waiting,
    Done,
    Failed,
    Cancelled,
}

/** One file sent or received (doc 11 §2); [id] is the current transfer id (`xfer`, 32 hex digits). */
@Serializable
data class Transfer(
    val id: String,
    val computerId: String,
    val computerName: String,
    val outgoing: Boolean,
    val name: String,
    val size: Long,
    val bytes: Long = 0,
    val state: TransferState = TransferState.Active,
    /** A receive's Downloads entry: pending until [TransferState.Done], kept while [TransferState.Waiting]. */
    val uri: String? = null,
    val at: Long = System.currentTimeMillis(),
) {
    val finished get() = state == TransferState.Done || state == TransferState.Failed || state == TransferState.Cancelled
}

/**
 * Transfer history and resumable receives, in `transfers.json`. Progress lives
 * in memory only; the file is written on state changes, on one IO thread.
 */
@Singleton
class Transfers @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, "transfers.json")
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val loaded = CompletableDeferred<Unit>()
    private val _list = MutableStateFlow<List<Transfer>>(emptyList())

    /** Newest first. */
    val list: StateFlow<List<Transfer>> = _list.asStateFlow()

    init {
        io.launch {
            val saved = runCatching { json.decodeFromString<List<Transfer>>(file.readText()) }.getOrDefault(emptyList())
            _list.update { now -> now + afterRestart(saved).filter { s -> now.none { it.id == s.id } } }
            loaded.complete(Unit)
        }
    }

    /** Blocks until the file is read; feature callbacks run off the main thread. */
    private fun ready() = runBlocking { loaded.await() }

    fun get(id: String): Transfer? = _list.value.firstOrNull { it.id == id }

    fun add(t: Transfer) = change { list -> cap(listOf(t) + list.filterNot { it.id == t.id }) }

    /** Moves [bytes] on without touching the disk. */
    fun progress(id: String, bytes: Long) = _list.update { list -> list.map { if (it.id == id) it.copy(bytes = bytes) else it } }

    /** Changes one entry; one that just finished is stamped with the time it finished. */
    fun update(id: String, f: (Transfer) -> Transfer) = change { list ->
        list.map { old ->
            if (old.id != id) return@map old
            val new = f(old)
            if (new.finished && !old.finished) new.copy(at = System.currentTimeMillis()) else new
        }
    }

    fun state(id: String, state: TransferState) = update(id) { it.copy(state = state) }

    /** A receive of the same file from the same computer that can go on from its partial file. */
    fun resumable(computerId: String, name: String, size: Long): Transfer? {
        ready()
        return _list.value.firstOrNull {
            !it.outgoing && !it.finished && it.uri != null && it.computerId == computerId && it.name == name && it.size == size
        }
    }

    /** Drops finished entries; transfers still going stay. */
    fun clearFinished() = change { list -> list.filterNot { it.finished } }

    private fun change(f: (List<Transfer>) -> List<Transfer>) {
        _list.update(f)
        io.launch {
            loaded.await()
            val tmp = File(file.path + ".tmp")
            runCatching {
                tmp.writeText(json.encodeToString(_list.value))
                tmp.renameTo(file)
            }
        }
    }

    internal companion object {
        const val MAX = 100
        private val json = Json { ignoreUnknownKeys = true }

        /** The process died: a send lost its file grant, a receive keeps its partial for resume. */
        fun afterRestart(saved: List<Transfer>) = saved.map {
            when {
                it.finished -> it
                it.outgoing -> it.copy(state = TransferState.Failed)
                else -> it.copy(state = TransferState.Waiting)
            }
        }

        /** Keeps the newest [MAX]; transfers still going are never dropped. */
        fun cap(list: List<Transfer>): List<Transfer> {
            if (list.size <= MAX) return list
            val oldest = list.asReversed().filter { it.finished }.take(list.size - MAX).map { it.id }.toSet()
            return list.filterNot { it.id in oldest }
        }
    }
}
