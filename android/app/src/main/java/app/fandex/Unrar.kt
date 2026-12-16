package app.fandex

import java.io.File

// RARLAB's UnRAR (libfandexunrar.so, built from UnRAR's own source in the app
// build): unpacks any .rar, RAR4 or RAR5, for the archives the general
// unpacker (libarchive) can't read, like Pokemon Decay's.
object Unrar {
    interface Listener {
        fun onFile(name: String, size: Long)
        /** Bytes unpacked since the last call. Return true to stop. */
        fun onBytes(n: Long): Boolean
    }

    private val loaded: Boolean by lazy { runCatching { System.loadLibrary("fandexunrar") }.isSuccess }

    @JvmStatic private external fun extract(archive: String, dest: String, listener: Listener): Int

    val available: Boolean get() = loaded

    /** Unpacks [archive] into [dest]; throws with a plain reason if it can't. */
    fun unpack(archive: File, dest: File, progress: (Long, String) -> Unit) {
        if (!loaded) error("the .rar unpacker isn't available on this device")
        dest.mkdirs()
        var done = 0L
        var last = 0L
        var name = ""
        val r = extract(archive.absolutePath, dest.absolutePath + File.separator, object : Listener {
            override fun onFile(name: String, size: Long) { setName(name) }
            private fun setName(n: String) { name = n.replace('\\', '/') }
            override fun onBytes(n: Long): Boolean {
                done += n
                if (done - last > (1 shl 20)) { last = done; progress(done, name) }
                return false
            }
        })
        if (r != 0) error(reason(r))
        progress(done, name)
    }

    private fun reason(code: Int) = when (code) {
        11 -> "not enough memory"
        12, 13 -> "the archive is damaged"
        14 -> "unknown archive format"
        15 -> "couldn't open the archive"
        16, 19 -> "couldn't write the files (is the device full?)"
        22, 24 -> "the archive needs a password"
        -1 -> "stopped"
        else -> "unpacking failed (UnRAR error $code)"
    }
}
