package com.shilapi.xcertplay.network

import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * Link and CPU evidence for wireless stutter: a short group of exported lines every 5 s while a
 * wireless CarPlay session is active, on the same cadence as the Receive and audio stats lines.
 *
 * Read-only and cheap: plain /proc and /sys counters, no root, no channel or radio change, no new
 * permission, never a media thread. A source the ROM hides is reported once as unavailable and
 * then left out of later lines. Wired sessions never create this sampler.
 */
internal class WirelessLinkStats(
    interfaceName: String?,
    private val log: (String) -> Unit,
    private val intervalMillis: Long = 5_000,
    private val read: (String, Int) -> String = ::readBoundedDiagnosticFile,
    private val listThreads: () -> List<String> = ::listOwnThreadIds,
    private val nowNs: () -> Long = System::nanoTime,
) : Closeable {
    private val iface = interfaceName?.takeIf { INTERFACE_NAME.matches(it) }
    /** Shared by every run of this sampler so a hidden source is reported once per wireless stack. */
    private val unavailable = HashSet<String>()
    @Volatile private var closed = false
    private var worker: Thread? = null

    init { require(intervalMillis > 0) }

    /** Starts sampling with fresh baselines; a second call while running does nothing. */
    @Synchronized fun start() {
        if (closed || worker?.isAlive == true) return
        val sampler = Sampler(iface, read, listThreads, nowNs, unavailable)
        val thread = Thread({ observe(sampler) }, "diplay-wireless-link").apply { isDaemon = true }
        worker = thread
        thread.start()
    }

    /** Stops the current run; [start] may begin a new one for the next session. */
    @Synchronized fun stop() {
        worker?.interrupt()
        worker = null
    }

    @Synchronized override fun close() {
        closed = true
        stop()
    }

    private fun observe(sampler: Sampler) {
        val self = Thread.currentThread()
        try {
            while (!closed && isCurrent(self)) {
                val lines = try { sampler.sample() } catch (error: Exception) {
                    listOf("WirelessLink sampling=unavailable failureClass=${error.javaClass.simpleName}")
                }
                if (closed || !isCurrent(self)) return
                lines.forEach(::emit)
                Thread.sleep(intervalMillis)
            }
        } catch (_: InterruptedException) {
            // stop() or close() interrupted the sleep.
        }
    }

    @Synchronized private fun isCurrent(thread: Thread) = worker === thread

    private fun emit(message: String) {
        try { log(message) } catch (_: RuntimeException) {
            // A diagnostic observer can never fail the session.
        }
    }

    /** One run's baselines. Not thread-safe: only its own worker thread calls [sample]. */
    internal class Sampler(
        private val iface: String?,
        private val read: (String, Int) -> String,
        private val listThreads: () -> List<String>,
        private val nowNs: () -> Long,
        private val unavailable: MutableSet<String>,
    ) {
        private var previousNs: Long? = null
        private var prevDev: Map<String, Long>? = null
        private var prevProto: Map<String, Long>? = null
        private var prevCpu: CpuSample? = null
        private var prevApp: Long? = null
        private var prevThreads: Map<String, TaskTicks> = emptyMap()
        private var prevIrq: Map<String, Long>? = null
        private var prevSoftirq: Map<String, Long>? = null
        private var prevWext: Map<String, Long>? = null
        private var prevTgt: Map<String, Long>? = null

        fun sample(): List<String> {
            val now = nowNs()
            val windowMs = previousNs?.let { ((now - it).coerceAtLeast(0)) / 1_000_000 }
            previousNs = now
            val window = windowMs?.toString() ?: "baseline"
            val notes = ArrayList<String>()
            val lines = ArrayList<String>(4)
            lines += "WirelessLink net windowMs=$window iface=${iface ?: "unknown"} ${netFields(windowMs, notes)}".trimEnd()
            cpuFields(notes)?.let { lines += "WirelessLink cpu windowMs=$window $it" }
            irqFields(notes)?.let { lines += "WirelessLink irq windowMs=$window $it" }
            radioFields(notes)?.let { lines += "WirelessLink radio windowMs=$window $it" }
            return notes.map { "WirelessLink unavailable $it" } + lines
        }

        private inline fun <T> attempt(source: String, notes: MutableList<String>, block: () -> T): T? {
            if (source in unavailable) return null
            return try { block() } catch (error: Exception) {
                unavailable += source
                notes += "source=$source failureClass=${error.javaClass.simpleName}"
                null
            }
        }

        private fun netFields(windowMs: Long?, notes: MutableList<String>): String {
            val parts = ArrayList<String>()
            if (iface != null) {
                attempt("netdev", notes) { read("/proc/net/dev", MAX_SMALL_BYTES) }?.let { text ->
                    val current = try { parseNetDev(text, iface) } catch (error: IOException) {
                        unavailable += "netdev"
                        notes += "source=netdev failureClass=${error.javaClass.simpleName}"
                        null
                    }
                    if (current == null) {
                        if ("netdev" !in unavailable) parts += "dev=missing"
                        prevDev = null
                    } else {
                        val before = prevDev
                        prevDev = current
                        parts += when {
                            before == null -> "dev=baseline"
                            isReset(before, current) -> "dev=reset"
                            else -> formatDev(current.mapValues { (key, value) -> value - before.getValue(key) }, windowMs)
                        }
                    }
                }
            }
            attempt("snmp", notes) {
                val values = LinkedHashMap<String, Long>()
                val snmp = read("/proc/net/snmp", MAX_SMALL_BYTES)
                selectInto(values, parsePairedTable(snmp, "Udp"), UDP_KEYS)
                selectInto(values, parsePairedTable(snmp, "Tcp"), TCP_KEYS)
                if (values.isEmpty()) throw NoMatch()
                values
            }?.let { proto ->
                // TcpExt is a separate, optional file; it never makes the snmp counters unavailable.
                attempt("netstat", notes) {
                    val ext = selectInto(LinkedHashMap(), parsePairedTable(read("/proc/net/netstat", MAX_SMALL_BYTES), "TcpExt"), TCP_EXT_KEYS)
                    if (ext.isEmpty()) throw NoMatch()
                    ext
                }?.let { proto.putAll(it) }
                val before = prevProto
                prevProto = proto
                parts += deltas(before, proto, "proto")
            }
            return parts.joinToString(" ")
        }

        private fun cpuFields(notes: MutableList<String>): String? {
            val cpu = attempt("stat", notes) { parseProcStat(read("/proc/stat", MAX_SMALL_BYTES)) } ?: return null
            val app = attempt("selfStat", notes) { parseTaskStat(read("/proc/self/stat", MAX_TASK_STAT_BYTES)).ticks }
            val threads = attempt("threads", notes) { readThreads() }
            val parts = ArrayList<String>()
            parts += "cores=${cpu.cores.size}"
            attempt("cpufreq", notes) {
                read("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq", 32).trim().toLong() / 1000
            }?.let { parts += "freqMHz=$it" }
            attempt("thermal", notes) {
                val raw = read("/sys/class/thermal/thermal_zone0/temp", 32).trim().toLong()
                if (raw > 1000 || raw < -1000) raw / 1000 else raw
            }?.let { parts += "tempC=$it" }
            attempt("loadavg", notes) {
                read("/proc/loadavg", 128).trim().split(WHITESPACE).first().takeIf { LOAD.matches(it) } ?: throw NoMatch()
            }?.let { parts += "load1=$it" }

            val before = prevCpu
            val beforeApp = prevApp
            val beforeThreads = prevThreads
            prevCpu = cpu
            prevApp = app
            prevThreads = threads ?: emptyMap()
            if (before == null) return (parts + "cpu=baseline").joinToString(" ")
            val d = cpu.all.minus(before.all) ?: return (parts + "cpu=reset").joinToString(" ")
            val total = d.total.coerceAtLeast(1)
            fun pct(value: Long) = value * 100 / total
            parts += "busy=${pct(total - d.idle - d.iowait)}% user=${pct(d.user + d.nice)}% sys=${pct(d.system)}% " +
                "iowait=${pct(d.iowait)}% irq=${pct(d.irq)}% softirq=${pct(d.softirq)}%"
            val coreBusy = cpu.cores.mapNotNull { (name, times) ->
                before.cores[name]?.let { old -> times.minus(old) }?.takeIf { it.total > 0 }?.let {
                    (it.total - it.idle - it.iowait) * 100 / it.total
                }
            }
            coreBusy.maxOrNull()?.let { parts += "maxCoreBusy=$it%" }
            // Shares of one core use the online-core count, so no USER_HZ assumption is needed.
            val cores = cpu.cores.size.coerceAtLeast(1)
            if (app != null && beforeApp != null && app >= beforeApp) {
                val appTicks = app - beforeApp
                parts += "app=${pct(appTicks)}% appCore=${appTicks * 100 * cores / total}%"
            }
            if (threads != null) {
                val top = threads.mapNotNull { (tid, now) ->
                    val old = beforeThreads[tid]
                    if (old == null || old.name != now.name || now.ticks < old.ticks) null
                    else now.name to (now.ticks - old.ticks)
                }.filter { it.second > 0 }.sortedByDescending { it.second }.take(TOP_THREADS)
                parts += "top=" + if (top.isEmpty()) "none" else
                    top.joinToString(",") { (name, ticks) -> "$name:${ticks * 100 * cores / total}%" }
            }
            return parts.joinToString(" ")
        }

        private fun readThreads(): Map<String, TaskTicks> {
            val result = LinkedHashMap<String, TaskTicks>()
            listThreads().filter { TID.matches(it) }.take(MAX_THREADS).forEach { tid ->
                // A thread may exit between the listing and the read; that is not a hidden source.
                try { result[tid] = parseTaskStat(read("/proc/self/task/$tid/stat", MAX_TASK_STAT_BYTES)) } catch (_: Exception) {}
            }
            if (result.isEmpty()) throw NoMatch()
            return result
        }

        private fun irqFields(notes: MutableList<String>): String? {
            val parts = ArrayList<String>()
            attempt("interrupts", notes) { parseWirelessInterrupts(read("/proc/interrupts", MAX_LARGE_BYTES)) }?.let { irq ->
                val before = prevIrq
                prevIrq = irq
                parts += deltas(before, irq, "wifiIrq")
            }
            attempt("softirqs", notes) { parseSoftirqs(read("/proc/softirqs", MAX_SMALL_BYTES)) }?.let { soft ->
                val before = prevSoftirq
                prevSoftirq = soft
                parts += deltas(before, soft, "softirq")
            }
            return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
        }

        private fun radioFields(notes: MutableList<String>): String? {
            val parts = ArrayList<String>()
            if (iface != null) {
                attempt("wext", notes) { parseWirelessExtensions(read("/proc/net/wireless", MAX_SMALL_BYTES), iface) }?.let { wext ->
                    val before = prevWext
                    prevWext = wext
                    parts += "level=${wext.getValue("level")} noise=${wext.getValue("noise")} " +
                        deltas(before?.filterKeys { it in WEXT_COUNTERS }, wext.filterKeys { it in WEXT_COUNTERS }, "wextDiscard")
                }
            }
            attempt("tgtStats", notes) {
                val all = parseNamedValues(read(ATH6KL_TGT_STATS, MAX_SMALL_BYTES))
                if (all.isEmpty()) throw NoMatch()
                val picked = TGT_KEYS.mapNotNull { (key, label) -> all[key]?.let { label to it } }.toMap(LinkedHashMap<String, Long>())
                if (picked.isEmpty()) {
                    // Unknown layout: name the rows once so the next build can map them.
                    notes += "source=tgtStats layout=unknown rows=" +
                        all.keys.take(40).joinToString(",") { it.replace(NOT_LABEL, "_").take(24) }
                    throw NoMatch()
                }
                picked
            }?.let { tgt ->
                val gauges = tgt.filterKeys { it in TGT_GAUGES }
                val counters = tgt.filterKeys { it !in TGT_GAUGES }
                val before = prevTgt
                prevTgt = counters
                parts += (gauges.entries.map { (key, value) -> "$key=$value" } + deltas(before, counters, "tgt")).joinToString(" ")
            }
            return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
        }

        private fun formatDev(d: Map<String, Long>, windowMs: Long?): String {
            val ms = (windowMs ?: 0).coerceAtLeast(1)
            // bits per millisecond equals kilobits per second.
            return "rxKbps=${d.getValue("rxBytes") * 8 / ms} rxPkts=${d.getValue("rxPackets")} " +
                "rxErr=${d.getValue("rxErrs")} rxDrop=${d.getValue("rxDrop")} rxFifo=${d.getValue("rxFifo")} " +
                "txKbps=${d.getValue("txBytes") * 8 / ms} txPkts=${d.getValue("txPackets")} " +
                "txErr=${d.getValue("txErrs")} txDrop=${d.getValue("txDrop")} txFifo=${d.getValue("txFifo")}"
        }
    }

    internal class CpuTimes(
        val user: Long, val nice: Long, val system: Long, val idle: Long,
        val iowait: Long, val irq: Long, val softirq: Long, val steal: Long,
    ) {
        val total: Long get() = user + nice + system + idle + iowait + irq + softirq + steal

        /** Null when a counter went backwards (counter reset); never a negative share. */
        fun minus(o: CpuTimes): CpuTimes? {
            val d = CpuTimes(user - o.user, nice - o.nice, system - o.system, idle - o.idle,
                iowait - o.iowait, irq - o.irq, softirq - o.softirq, steal - o.steal)
            return if (listOf(d.user, d.nice, d.system, d.idle, d.iowait, d.irq, d.softirq, d.steal).any { it < 0 }) null else d
        }
    }

    internal class CpuSample(val all: CpuTimes, val cores: Map<String, CpuTimes>)

    internal class TaskTicks(val name: String, val ticks: Long)

    private class NoMatch : IOException()

    companion object {
        private const val MAX_SMALL_BYTES = 16 * 1024
        private const val MAX_LARGE_BYTES = 32 * 1024
        private const val MAX_TASK_STAT_BYTES = 1024
        private const val MAX_THREADS = 256
        private const val TOP_THREADS = 3
        private const val ATH6KL_TGT_STATS = "/sys/kernel/debug/ieee80211/phy0/ath6kl/tgt_stats"
        private val INTERFACE_NAME = Regex("[A-Za-z0-9_.-]{1,15}")
        private val WHITESPACE = Regex("\\s+")
        private val TID = Regex("[0-9]{1,10}")
        private val LOAD = Regex("[0-9]{1,4}(\\.[0-9]{1,3})?")
        private val NOT_LABEL = Regex("[^A-Za-z0-9_.-]")
        private val UDP_KEYS = linkedMapOf(
            "InDatagrams" to "udpIn", "InErrors" to "udpInErr", "RcvbufErrors" to "udpRcvbufErr",
        )
        private val TCP_KEYS = linkedMapOf("InSegs" to "tcpIn", "RetransSegs" to "tcpRetrans", "InErrs" to "tcpInErr")
        private val TCP_EXT_KEYS = linkedMapOf("TCPOFOQueue" to "tcpOfo", "TCPTimeouts" to "tcpTimeouts")
        private val WIRELESS_IRQ_WORDS = listOf("mmc", "sdhc", "sdio", "wlan", "ath6kl", "wifi", "p2p")
        private val SOFTIRQ_KEYS = linkedMapOf("NET_RX" to "netRx", "NET_TX" to "netTx", "TASKLET" to "tasklet")
        private val WEXT_COUNTERS = setOf("retry", "misc")
        private val TGT_KEYS = linkedMapOf(
            "cs rssi" to "rssi", "noise floor" to "noise", "ucast rate" to "txRate", "ucast rate#2" to "rxRate",
            "retry cnt" to "retry", "fail cnt" to "fail", "mult retry cnt" to "multRetry",
            "rts fail cnt" to "rtsFail", "crc err" to "crcErr", "beacon miss count" to "beaconMiss",
        )
        private val TGT_GAUGES = setOf("rssi", "noise", "txRate", "rxRate")

        /** Counters of [iface] from /proc/net/dev; null when the interface is not listed. */
        internal fun parseNetDev(text: String, iface: String): Map<String, Long>? {
            val row = text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("$iface:") } ?: return null
            val values = row.substring(iface.length + 1).trim().split(WHITESPACE)
            if (values.size < 16) throw IOException()
            val n = values.map { it.toLongOrNull()?.takeIf { v -> v >= 0 } ?: throw IOException() }
            return linkedMapOf(
                "rxBytes" to n[0], "rxPackets" to n[1], "rxErrs" to n[2], "rxDrop" to n[3], "rxFifo" to n[4],
                "txBytes" to n[8], "txPackets" to n[9], "txErrs" to n[10], "txDrop" to n[11], "txFifo" to n[12],
            )
        }

        /** A header/value row pair as in /proc/net/snmp and /proc/net/netstat ("Udp: …"). */
        internal fun parsePairedTable(text: String, prefix: String): Map<String, String> {
            val rows = text.lineSequence().filter { it.startsWith("$prefix:") }.take(3).toList()
            if (rows.size != 2) return emptyMap()
            val names = rows[0].trim().split(WHITESPACE).drop(1)
            val values = rows[1].trim().split(WHITESPACE).drop(1)
            if (names.size != values.size) throw IOException()
            return names.zip(values).toMap()
        }

        private fun selectInto(out: MutableMap<String, Long>, values: Map<String, String>, keys: Map<String, String>) =
            out.apply {
                // Older kernels omit some counters; leave those out rather than fail the source.
                keys.forEach { (key, label) -> values[key]?.toLongOrNull()?.takeIf { it >= 0 }?.let { put(label, it) } }
            }

        internal fun parseProcStat(text: String): CpuSample {
            var all: CpuTimes? = null
            val cores = LinkedHashMap<String, CpuTimes>()
            text.lineSequence().forEach { line ->
                if (!line.startsWith("cpu")) return@forEach
                val parts = line.trim().split(WHITESPACE)
                val name = parts[0]
                val v = parts.drop(1).map { it.toLongOrNull() ?: throw IOException() }
                if (v.size < 4) throw IOException()
                val times = CpuTimes(v[0], v[1], v[2], v[3], v.getOrElse(4) { 0L }, v.getOrElse(5) { 0L },
                    v.getOrElse(6) { 0L }, v.getOrElse(7) { 0L })
                if (name == "cpu") all = times else if (name.length <= 6) cores[name] = times
            }
            return CpuSample(all ?: throw IOException(), cores)
        }

        /** utime+stime and the name of a /proc/…/stat line; the name may contain spaces or parentheses. */
        internal fun parseTaskStat(text: String): TaskTicks {
            val open = text.indexOf('(')
            val close = text.lastIndexOf(')')
            if (open < 0 || close <= open) throw IOException()
            val rest = text.substring(close + 1).trim().split(WHITESPACE)
            if (rest.size < 13) throw IOException()
            val utime = rest[11].toLongOrNull() ?: throw IOException()
            val stime = rest[12].toLongOrNull() ?: throw IOException()
            val name = text.substring(open + 1, close).replace(NOT_LABEL, "_").take(16).ifEmpty { "_" }
            return TaskTicks(name, utime + stime)
        }

        /** Per-line totals of the interrupt lines that look like the SDIO Wi-Fi host or the radio. */
        internal fun parseWirelessInterrupts(text: String): Map<String, Long> {
            val lines = text.lines()
            val cpuCount = lines.firstOrNull()?.trim()?.split(WHITESPACE)?.count { it.startsWith("CPU") } ?: 0
            if (cpuCount == 0) throw IOException()
            val result = LinkedHashMap<String, Long>()
            for (line in lines.drop(1)) {
                val parts = line.trim().split(WHITESPACE)
                if (parts.size < cpuCount + 2 || !parts[0].endsWith(":")) continue
                val counts = parts.subList(1, 1 + cpuCount).map { it.toLongOrNull() }
                if (counts.any { it == null }) continue
                val description = parts.drop(1 + cpuCount).joinToString(" ").lowercase()
                if (WIRELESS_IRQ_WORDS.none { description.contains(it) }) continue
                val irq = parts[0].dropLast(1).replace(NOT_LABEL, "_").take(6)
                val name = parts.last().replace(NOT_LABEL, "_").take(16)
                result["irq$irq:$name"] = counts.sumOf { it!! }
                if (result.size >= 4) break
            }
            if (result.isEmpty()) throw NoMatch()
            return result
        }

        internal fun parseSoftirqs(text: String): Map<String, Long> {
            val result = LinkedHashMap<String, Long>()
            text.lineSequence().forEach { line ->
                val parts = line.trim().split(WHITESPACE)
                val label = parts.firstOrNull()?.removeSuffix(":")?.let { SOFTIRQ_KEYS[it] } ?: return@forEach
                if (!parts[0].endsWith(":")) return@forEach
                result[label] = parts.drop(1).sumOf { it.toLongOrNull() ?: throw IOException() }
            }
            if (result.isEmpty()) throw NoMatch()
            return SOFTIRQ_KEYS.values.mapNotNull { key -> result[key]?.let { key to it } }.toMap(LinkedHashMap<String, Long>())
        }

        /** Wireless-extensions row of [iface]; a group-owner interface usually has none. */
        internal fun parseWirelessExtensions(text: String, iface: String): Map<String, Long> {
            val row = text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("$iface:") } ?: throw NoMatch()
            val v = row.substring(iface.length + 1).trim().split(WHITESPACE).map { it.trimEnd('.').toLongOrNull() }
            if (v.size < 9 || v.any { it == null }) throw IOException()
            return linkedMapOf("level" to v[2]!!, "noise" to v[3]!!, "retry" to v[7]!!, "misc" to v[8]!!)
        }

        /** "Name   123" rows, names lower-cased; a repeated name gets "#2", "#3". */
        internal fun parseNamedValues(text: String): Map<String, Long> {
            val result = LinkedHashMap<String, Long>()
            val row = Regex("^\\s*([A-Za-z][A-Za-z0-9 _/().-]*?)\\s+(-?[0-9]{1,19})\\s*$")
            text.lineSequence().forEach { line ->
                val match = row.find(line) ?: return@forEach
                val base = match.groupValues[1].trim().lowercase().replace(WHITESPACE, " ")
                val value = match.groupValues[2].toLongOrNull() ?: return@forEach
                var key = base
                var n = 2
                while (key in result) key = "$base#${n++}"
                result[key] = value
            }
            return result
        }

        private fun isReset(before: Map<String, Long>, current: Map<String, Long>) =
            current.keys != before.keys || current.any { (key, value) -> value < before.getValue(key) }

        private fun deltas(before: Map<String, Long>?, current: Map<String, Long>, label: String): String = when {
            before == null -> "$label=baseline"
            isReset(before, current) -> "$label=reset"
            else -> current.entries.joinToString(" ") { (key, value) -> "$key=${value - before.getValue(key)}" }
        }
    }
}

internal fun listOwnThreadIds(): List<String> =
    File("/proc/self/task").list()?.toList() ?: throw IOException()
