package com.kotobalens

/**
 * Like runCatching, for code that waits (suspends): being cancelled isn't a failure to handle, it ends the job, so it
 * is passed on. (runCatching would swallow it, and the job would carry on after it was told to stop.)
 */
internal inline fun <T> trying(block: () -> T): Result<T> =
    try { Result.success(block()) }
    catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Throwable) { Result.failure(e) }
