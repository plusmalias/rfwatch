package com.rfwatch.app.scan.spy

import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WhyNot
import kotlinx.coroutines.CancellationException

/** One refused or broken setting becomes a reason, never the end of the scan. */
internal inline fun <T> read(block: () -> T): Reading<T> = try {
    Reading.Read(block())
} catch (e: CancellationException) {
    throw e
} catch (e: SecurityException) {
    Reading.NotRead(WhyNot.ANDROID_HIDES_IT)
} catch (e: Exception) {
    Reading.NotRead(WhyNot.FAILED, e.javaClass.simpleName)
} catch (e: LinkageError) {
    // Phone makers strip or rename framework classes.
    Reading.NotRead(WhyNot.FAILED, e.javaClass.simpleName)
} catch (e: OutOfMemoryError) {
    // An app can carry a name or a list of parts too big to load. Giving up on that one frees it again.
    Reading.NotRead(WhyNot.FAILED, e.javaClass.simpleName)
}

internal inline fun <T, R> Reading<T>.map(f: (T) -> R): Reading<R> = when (this) {
    is Reading.Read -> Reading.Read(f(value))
    is Reading.NotRead -> this
}

internal fun <T> Reading<List<T>>.orEmptyList(): List<T> = (this as? Reading.Read)?.value.orEmpty()
