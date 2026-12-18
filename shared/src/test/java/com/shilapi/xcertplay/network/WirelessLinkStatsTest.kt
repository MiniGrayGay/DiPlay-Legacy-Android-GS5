package com.shilapi.xcertplay.network

import java.io.FileNotFoundException
import org.junit.Assert.*
import org.junit.Test

class WirelessLinkStatsTest {
    private val files = HashMap<String, String>()
    private var clock = 0L
    private val threads = mutableListOf("100", "101")

    private fun sampler(unavailable: MutableSet<String> = HashSet()) = WirelessLinkStats.Sampler(
        "p2p0",
        { path, _ -> files[path] ?: throw FileNotFoundException() },
        { threads.toList() },
        { clock },
        unavailable,
    )

    private fun netDev(rxBytes: Long, rxDrop: Long) = """
        Inter-|   Receive                                                |  Transmit
         face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets errs drop fifo colls carrier compressed
            lo:     100       1    0    0    0     0          0         0      100       1    0    0    0     0       0          0
          p2p0:$rxBytes    20    0 $rxDrop    0     0          0         0    5000      10    0    0    0     0       0          0
    """.trimIndent()

    private fun stat(user: Long, idle: Long) = """
        cpu  $user 0 100 $idle 10 0 5 0 0 0
        cpu0 ${user / 2} 0 50 ${idle / 2} 5 0 3 0 0 0
        cpu1 ${user / 2} 0 50 ${idle / 2} 5 0 2 0 0 0
        intr 1 2 3
        softirq 1 2 3
    """.trimIndent()

    private fun taskStat(name: String, ticks: Long) =
        "123 ($name) S 1 1 0 0 -1 4194624 10 0 0 0 $ticks 0 0 0 20 0 1 0 100 0 0"

    private fun fill(step: Long) {
        files["/proc/net/dev"] = netDev(1000 + step * 625_000, step * 3)
        files["/proc/net/snmp"] = "Udp: InDatagrams NoPorts InErrors OutDatagrams RcvbufErrors SndbufErrors\n" +
            "Udp: ${10 + step} 0 ${step} 0 ${step * 2} 0\n" +
            "Tcp: RtoAlgorithm MaxConn InSegs RetransSegs InErrs\nTcp: 1 -1 ${50 + step} ${step} 0\n"
        files["/proc/net/netstat"] = "TcpExt: TCPOFOQueue TCPTimeouts\nTcpExt: ${step * 4} 0\n"
        files["/proc/stat"] = stat(1000 + step * 300, 5000 + step * 100)
        files["/proc/self/stat"] = taskStat("com.shihab.dipl", 200 + step * 100)
        files["/proc/self/task/100/stat"] = taskStat("MediaCodec_loop", 10 + step * 80)
        files["/proc/self/task/101/stat"] = taskStat("diplay (video)", 10 + step * 20)
        files["/proc/interrupts"] = "           CPU0       CPU1\n" +
            " 29:   ${100 + step * 10}   0       GIC  twd\n" +
            " 54:   ${step * 500}   ${step * 100}  GIC  mmc1\n" +
            "Err:          0\n"
        files["/proc/softirqs"] = "                    CPU0       CPU1\n" +
            "          HI:          0          0\n      NET_TX:  ${step}  0\n" +
            "      NET_RX:  ${step * 40}  ${step * 10}\n     TASKLET:  ${step * 7}  0\n"
        files["/proc/loadavg"] = "2.10 1.50 1.00 3/400 999\n"
        files["/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq"] = "792000\n"
        files["/sys/class/thermal/thermal_zone0/temp"] = "61000\n"
    }

    @Test fun reportsDeltasAndSharesAfterBaseline() {
        val s = sampler()
        fill(0)
        val first = s.sample()
        assertTrue(first.any { it.startsWith("WirelessLink net windowMs=baseline iface=p2p0 dev=baseline") })
        assertTrue(first.any { it.contains("cpu=baseline") })
        clock = 5_000_000_000L
        fill(1)
        val lines = s.sample()
        val net = lines.single { it.startsWith("WirelessLink net") }
        assertTrue(net, net.contains("windowMs=5000"))
        assertTrue(net, net.contains("rxKbps=1000 rxPkts=0"))
        assertTrue(net, net.contains("rxDrop=3"))
        assertTrue(net, net.contains("udpInErr=1 udpRcvbufErr=2"))
        assertTrue(net, net.contains("tcpRetrans=1"))
        assertTrue(net, net.contains("tcpOfo=4"))
        val cpu = lines.single { it.startsWith("WirelessLink cpu") }
        assertTrue(cpu, cpu.contains("cores=2 freqMHz=792 tempC=61 load1=2.10"))
        // 400 jiffies total: 300 user + 100 idle.
        assertTrue(cpu, cpu.contains("busy=75% user=75%"))
        assertTrue(cpu, cpu.contains("app=25% appCore=50%"))
        assertTrue(cpu, cpu.contains("top=MediaCodec_loop:40%,diplay__video_:10%"))
        val irq = lines.single { it.startsWith("WirelessLink irq") }
        assertTrue(irq, irq.contains("irq54:mmc1=600"))
        assertFalse(irq, irq.contains("twd"))
        assertTrue(irq, irq.contains("netRx=50 netTx=1 tasklet=7"))
        assertTrue(lines.all { it.length < 700 })
    }

    @Test fun hiddenSourceIsReportedOnceThenLeftOut() {
        val unavailable = HashSet<String>()
        val s = sampler(unavailable)
        fill(0)
        val first = s.sample()
        // The group-owner interface has no wireless-extensions row and debugfs is root-only here.
        assertEquals(1, first.count { it.contains("unavailable source=wext") })
        assertEquals(1, first.count { it.contains("unavailable source=tgtStats") })
        clock = 5_000_000_000L
        fill(1)
        val second = s.sample()
        assertTrue(second.none { it.contains("unavailable") })
        assertTrue(second.none { it.startsWith("WirelessLink radio") })
        // A new run (next session) keeps the once-only memory.
        val next = sampler(unavailable).sample()
        assertTrue(next.none { it.contains("unavailable source=wext") })
    }

    @Test fun counterResetIsNeverANegativeDelta() {
        val s = sampler()
        fill(5)
        s.sample()
        clock = 5_000_000_000L
        fill(1)
        val lines = s.sample()
        assertTrue(lines.single { it.startsWith("WirelessLink net") }.contains("dev=reset"))
        assertTrue(lines.single { it.startsWith("WirelessLink cpu") }.contains("cpu=reset"))
        assertTrue(lines.none { Regex("=-[0-9]").containsMatchIn(it) })
    }

    @Test fun parsesTaskStatNamesWithSpacesAndParentheses() {
        val ticks = WirelessLinkStats.parseTaskStat("77 (a (b) c) R 1 1 0 0 -1 0 0 0 0 0 7 8 0 0")
        assertEquals(15L, ticks.ticks)
        assertEquals("a__b__c", ticks.name)
    }

    @Test fun parsesWirelessExtensionsAndAth6klStats() {
        val wext = WirelessLinkStats.parseWirelessExtensions(
            "Inter-| sta-|   Quality\n face | tus | link level noise\n" +
                "  p2p0: 0000   70.  -40.  -95.       0      0      0      12      3        0\n",
            "p2p0",
        )
        assertEquals(-40L, wext["level"])
        assertEquals(-95L, wext["noise"])
        assertEquals(12L, wext["retry"])
        val named = WirelessLinkStats.parseNamedValues(
            "                Ucast Rate       65000\n           Retry Cnt         10\n" +
                "      Mult retry Cnt          2\n                Ucast Rate       54000\n             CS RSSI        -42\n",
        )
        assertEquals(65000L, named["ucast rate"])
        assertEquals(54000L, named["ucast rate#2"])
        assertEquals(10L, named["retry cnt"])
        assertEquals(-42L, named["cs rssi"])
    }

    @Test fun missingInterfaceIsNotAHiddenSource() {
        assertNull(WirelessLinkStats.parseNetDev("Inter-|\n face |\n lo: 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16\n", "p2p0"))
    }
}
