package com.rfwatch.core.cs.spy

import java.io.InputStream
import java.nio.ByteBuffer

/** Takes the strings of a dex file as raw modified UTF-8, a piece at a time. The array is reused, so copy what you keep. */
interface DexText {
    /** A new string. One that never ended, because the file did, is dropped here. */
    fun begin()
    fun bytes(buf: ByteArray, from: Int, to: Int)
    fun end()
}

/**
 * Every string in a dex file, from its string table: text in the code as well as names. Same rules as [DexClassNames]: nothing is
 * run, a bad file ends in a [DexProblem], and memory doesn't grow with the strings. A dex without any classes is read too.
 */
object DexStrings {
    fun read(
        input: InputStream, cheapSkip: Boolean = false, limits: DexClassNames.Limits = DexClassNames.Limits(), checkpoint: () -> Unit = {}, into: DexText,
    ): DexRead = DexClassNames.text(input, cheapSkip, limits, checkpoint, into)

    fun read(dex: ByteBuffer, limits: DexClassNames.Limits = DexClassNames.Limits(), checkpoint: () -> Unit = {}, into: DexText): DexRead =
        DexClassNames.text(dex, limits, checkpoint, into)
}
