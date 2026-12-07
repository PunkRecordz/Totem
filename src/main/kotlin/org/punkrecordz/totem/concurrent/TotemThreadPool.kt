package org.punkrecordz.totem.concurrent

import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

object TotemThreadPool {

    val executor: ExecutorService by lazy {
        val defaultWorkers = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 8)
        val workerCount = System.getProperty("totem.parallelism")
            ?.toIntOrNull()
            ?.coerceIn(1, 64)
            ?: defaultWorkers

        Executors.newFixedThreadPool(workerCount) { runnable ->
            Thread(runnable).apply {
                name = "totem-worker-${threadId()}"
                isDaemon = true
            }
        }
    }

}

internal fun <T> Future<T>.awaitResult(): T {
    return try {
        get()
    } catch (exception: ExecutionException) {
        throw exception.cause ?: exception
    }
}

