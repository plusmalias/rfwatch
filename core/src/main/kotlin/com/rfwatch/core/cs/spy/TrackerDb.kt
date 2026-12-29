package com.rfwatch.core.cs.spy

import java.util.zip.CRC32

/**
 * Known tracking code, found by the names of the classes, manifest parts and native libraries in an app.
 *
 * Two lists under two licences, kept as two files with a notice beside each (see resources/spyware/trackers):
 * trackers.tsv from Exodus Privacy (ODbL 1.0) and trackers_extra.tsv from App Manager (GPL-3.0-or-later).
 */
class TrackerDb private constructor(rows: List<Row>, /** Changes whenever either list does, so old cached results are dropped. */ val version: String) {

    private class Row(val hit: TrackerHit, val classes: List<String>, val components: List<String>, val libs: List<String>)

    /** A signature for the start of a class name rather than a whole package, such as "io.radar.sdk.Radar". */
    private class ClassStart(val start: String, val found: Found)

    private class Found(val hit: TrackerHit, val prefix: String)

    private val packages = HashMap<String, Found>()
    private val classStarts = HashMap<String, MutableList<ClassStart>>()
    private val componentPackages = HashMap<String, Found>()
    private val componentStarts = HashMap<String, MutableList<ClassStart>>()
    private val metaData = ArrayList<Found>()
    private val libs = ArrayList<Found>()
    private val byId = rows.associate { it.hit.id to it.hit }

    val trackers: Collection<TrackerHit> get() = byId.values
    val prefixCount: Int = rows.sumOf { it.classes.size }

    init {
        for (row in rows) {
            row.classes.forEach { add(Found(row.hit, it), packages, classStarts) }
            row.components.forEach {
                if (it.startsWith(META)) metaData += Found(row.hit, it.removePrefix(META))
                else add(Found(row.hit, it), componentPackages, componentStarts)
            }
            row.libs.forEach { libs += Found(row.hit, it) }
        }
    }

    private fun add(found: Found, packages: HashMap<String, Found>, starts: HashMap<String, MutableList<ClassStart>>) {
        val text = found.prefix.removeSuffix(".")
        val last = text.substringAfterLast('.')
        // Package names are lower case, so "com.iab.omid.library" is a package even though the list has no dot after it.
        if (found.prefix.endsWith('.') || last[0].isLowerCase()) packages.putIfAbsent(text, found)
        else starts.getOrPut(text.substringBeforeLast('.')) { ArrayList() }.apply { add(ClassStart(last, found)); sortByDescending { it.start.length } }
    }

    fun byId(id: String): TrackerHit? = byId[id]

    /** Collects what one app contains. Pass [appPackage] to leave out a company's own code in its own app. */
    fun matcher(appPackage: String? = null) = Matcher(appPackage)

    /** Not for sharing between threads. */
    inner class Matcher internal constructor(private val appPackage: String?) {
        private val found = LinkedHashSet<TrackerHit>()
        // A dex lists its classes sorted, so most share a package with the one before.
        private var lastPackage = ""
        private var lastDecided = false
        /** Parts the manifest names that no code file has shown yet. */
        private val missing = HashSet<String>()
        private var parts = 0

        /**
         * Most parts the manifest names aren't in the code that was read, so the real code is somewhere this can't see, as with
         * apps that unpack themselves when they start. A few missing ones are normal: old entries, or features not downloaded yet.
         */
        val codeIsElsewhere: Boolean get() = (parts - missing.size) * 4 < parts

        /** A class name such as "com.foo.Bar", from a dex file. */
        fun className(name: String) {
            val dot = name.lastIndexOf('.')
            if (dot <= 0) return
            if (missing.isNotEmpty()) missing.remove(name)
            if (lastDecided && dot == lastPackage.length && name.startsWith(lastPackage)) return
            lastPackage = name.substring(0, dot)
            // Only when no signature looks at the class name itself does the package settle it.
            lastDecided = lastPackage !in classStarts
            longest(name, packages, classStarts)?.let(::keep)
        }

        /** A service, receiver, provider or activity in the manifest. Give these before the classes, for [codeIsElsewhere]. */
        fun component(name: String) {
            if (missing.add(name)) parts++
            (longest(name, packages, classStarts) ?: longest(name, componentPackages, componentStarts))?.let(::keep)
        }

        /** The name of a `<meta-data>` entry. */
        fun metaData(name: String) {
            metaData.forEach { if (if (it.prefix.endsWith('.')) name.startsWith(it.prefix) else name == it.prefix) keep(it) }
        }

        /** The file name of a native library, such as "libsentry.so". */
        fun nativeLib(file: String) {
            libs.forEach { if (if (it.prefix.endsWith('*')) file.startsWith(it.prefix.dropLast(1)) else file == it.prefix) keep(it) }
        }

        /** Most invasive first. */
        fun hits(): List<TrackerHit> = found.sortedWith(WORST_FIRST)

        private fun keep(f: Found) {
            // Google's own apps are full of Google code. That isn't another company, but a location seller is worth naming anywhere.
            if (f.hit.invasiveness >= 4 || appPackage == null || !sameMaker(appPackage, f.prefix)) found += f.hit
        }
    }

    /** The longest signature that ends where a name part ends: "com.tune." is found in com.tune.Ad but not in com.tunein.Radio. */
    private fun longest(name: String, packages: Map<String, Found>, starts: Map<String, List<ClassStart>>): Found? {
        var dot = name.lastIndexOf('.')
        while (dot > 0) {
            val parent = name.substring(0, dot)
            starts[parent]?.firstOrNull { name.startsWith(it.start, dot + 1) }?.let { return it.found }
            packages[parent]?.let { return it }
            dot = name.lastIndexOf('.', dot - 1)
        }
        return null
    }

    companion object {
        private const val META = "meta:"
        private const val DIR = "/spyware/trackers/"
        private val FILES = listOf("trackers.tsv", "trackers_extra.tsv")

        val WORST_FIRST: Comparator<TrackerHit> = compareByDescending<TrackerHit> { it.invasiveness }.thenBy { it.name.lowercase() }

        /** Starts that many unrelated makers share, so the maker is named by one more part. */
        private val SHARED = setOf("com.github", "io.github", "com.gitlab", "io.gitlab", "jp.co")

        /** The lists shipped in the app. Throws when they are missing or cut short, so that a broken list never reads as "none found". */
        val bundled: TrackerDb by lazy {
            of(FILES.map { file ->
                checkNotNull(TrackerDb::class.java.getResourceAsStream(DIR + file)) { "$file is missing" }.use { it.readBytes() }
            }).also { check(it.byId.size > 500) { "Tracker lists are incomplete" } }
        }

        internal fun of(files: List<ByteArray>): TrackerDb {
            val crc = CRC32()
            files.forEach(crc::update)
            return TrackerDb(files.flatMap { it.decodeToString().lineSequence().mapNotNull(::row).toList() }, "%08x".format(crc.value))
        }

        private fun row(line: String): Row? {
            if (line.isBlank() || line.startsWith("#")) return null
            val c = line.split('\t')
            if (c.size < 9) return null
            val level = c[4].toIntOrNull()?.takeIf { it in 1..5 } ?: return null
            fun list(i: Int) = c[i].split('|').filter { it.isNotBlank() }
            return Row(TrackerHit(c[0], c[1], c[2], c[3], level, c[8]), list(5).filter { '.' in it.dropLast(1) }, list(6), list(7))
        }

        private fun sameMaker(appPackage: String, prefix: String): Boolean {
            val parts = prefix.split('.')
            val two = parts.take(2).joinToString(".")
            val maker = if (two in SHARED) parts.take(3).joinToString(".") else two
            return appPackage == maker || appPackage.startsWith("$maker.")
        }
    }
}
