package com.rfwatch.app.scan.spy

import com.rfwatch.app.data.crypto.KeyMissingException
import com.rfwatch.core.cs.spy.Reading
import java.io.File
import java.io.IOException
import java.security.ProviderException

/** Real files with a stand-in for the Keystore, for the tests of what the spyware check remembers. */
internal class KeptParts(val path: File) {
    val seal = object : Seal {
        private var key = true
        private fun flip(b: ByteArray) = ByteArray(b.size) { (b[it].toInt() xor 0x5A).toByte() }
        override fun seal(plain: ByteArray): ByteArray {
            if (full) throw IOException("No space left on device")
            if (down) throw ProviderException("down")
            key = true
            return flip(plain)
        }
        override fun open(sealed: ByteArray): ByteArray { if (down) throw ProviderException("down"); if (!key) throw KeyMissingException(); return flip(sealed) }
        override fun forget() { key = false }
        override fun isTransient(e: Throwable) = false
    }
    var full = false
    var down = false
    var remember = true
    var unlocked = true

    /** A new one each time stands for the app having been closed in between. */
    fun <T : Any> kept(empty: () -> T, encode: (T) -> String, decode: (String) -> Reading<T>, join: (T, T) -> T) =
        KeptFile(SealedFile({ path }, seal, sleep = {}), { remember }, { unlocked }, empty, encode, decode, join)
}
