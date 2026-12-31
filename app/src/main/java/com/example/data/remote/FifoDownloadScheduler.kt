package com.example.data.remote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

internal class FifoDownloadScheduler<K : Any, V>(
    scope: CoroutineScope,
    initialConcurrency: Int,
    private val worker: suspend (K, V) -> Unit
) {
    private sealed interface Command<K, V> {
        data class Enqueue<K, V>(val key: K, val value: V) : Command<K, V>
        data class CancelPending<K, V>(
            val key: K,
            val result: CompletableDeferred<Boolean>
        ) : Command<K, V>
        data class SetConcurrency<K, V>(val limit: Int) : Command<K, V>
        data class Finished<K, V>(val key: K) : Command<K, V>
        data class Stop<K, V>(
            val scheduled: Set<K>,
            val completed: CompletableDeferred<Set<K>>
        ) : Command<K, V>
        class Resume<K, V> : Command<K, V>
    }

    private data class Pending<K, V>(val key: K, val value: V)

    private val commands = Channel<Command<K, V>>(Channel.UNLIMITED)
    private val scheduledKeys = ConcurrentHashMap.newKeySet<K>()
    @Volatile
    private var stopped = false
    @Volatile
    private var stopCompletion: CompletableDeferred<Set<K>>? = null

    init {
        scope.launch {
            val pending = ArrayDeque<Pending<K, V>>()
            val running = mutableMapOf<K, Job>()
            var concurrency = initialConcurrency.coerceIn(1, 3)
            var isStopped = false

            suspend fun startAvailable() {
                while (!stopped && !isStopped && running.size < concurrency && pending.isNotEmpty()) {
                    val next = pending.removeFirst()
                    val job = scope.launch {
                        try {
                            worker(next.key, next.value)
                        } finally {
                            commands.trySend(Command.Finished(next.key))
                        }
                    }
                    running[next.key] = job
                }
            }

            for (command in commands) {
                when (command) {
                    is Command.Enqueue -> {
                        if (stopped || isStopped) scheduledKeys.remove(command.key)
                        else pending.addLast(Pending(command.key, command.value))
                    }
                    is Command.CancelPending -> {
                        val removed = pending.removeIf { it.key == command.key }
                        if (removed) scheduledKeys.remove(command.key)
                        command.result.complete(removed)
                    }
                    is Command.SetConcurrency -> concurrency = command.limit.coerceIn(1, 3)
                    is Command.Finished -> {
                        running.remove(command.key)
                        scheduledKeys.remove(command.key)
                    }
                    is Command.Stop -> {
                        isStopped = true
                        pending.forEach { scheduledKeys.remove(it.key) }
                        pending.clear()
                        command.completed.complete(command.scheduled)
                    }
                    is Command.Resume -> isStopped = false
                }
                startAvailable()
            }
        }
    }

    suspend fun enqueue(key: K, value: V): Boolean {
        if (stopped) return false
        if (!scheduledKeys.add(key)) return false
        if (commands.trySend(Command.Enqueue(key, value)).isFailure) {
            scheduledKeys.remove(key)
            return false
        }
        return true
    }

    suspend fun cancelPending(key: K): Boolean {
        val result = CompletableDeferred<Boolean>()
        if (commands.trySend(Command.CancelPending(key, result)).isFailure) return false
        return result.await()
    }

    fun setConcurrency(limit: Int) {
        commands.trySend(Command.SetConcurrency(limit.coerceIn(1, 3)))
    }

    fun isScheduled(key: K): Boolean = key in scheduledKeys
    fun scheduledTaskKeys(): Set<K> = scheduledKeys.toSet()

    @Synchronized
    fun resume() {
        if (!stopped) return
        stopped = false
        stopCompletion = null
        commands.trySend(Command.Resume<K, V>())
    }

    @Synchronized
    fun requestStop(): Deferred<Set<K>> {
        stopCompletion?.let { return it }
        stopped = true
        val completed = CompletableDeferred<Set<K>>()
        stopCompletion = completed
        if (commands.trySend(Command.Stop(scheduledKeys.toSet(), completed)).isFailure) {
            completed.complete(emptySet())
        }
        return completed
    }

    suspend fun stop(): Set<K> = requestStop().await()
}
