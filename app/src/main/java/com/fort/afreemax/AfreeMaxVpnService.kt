package com.fort.afreemax

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

class AfreeMaxVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.fort.afreemax.VPN_START"
        const val ACTION_STOP = "com.fort.afreemax.VPN_STOP"
        private const val VPN_ADDR = "10.112.222.1"
        private const val VPN_DNS = "10.112.222.2"
        private const val CHANNEL_ID = "afreemax_vpn"
        private const val NOTIF_ID = 3001
    }

    private var tunInterface: ParcelFileDescriptor? = null
    private val running = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Any()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            return START_NOT_STICKY
        }
        startVpn()
        return START_STICKY
    }

    private fun startVpn() {
        if (running.getAndSet(true)) return
        val cfg = BotConfig.load(this)

        createNotificationChannel()
        val notif = buildNotification("Blocage médias actif pour ${cfg.targetPackage}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        try {
            val builder = Builder()
                .setSession("AfreeMax Media Blocker")
                .addAddress(VPN_ADDR, 32)
                .addDnsServer(VPN_DNS)
                .addRoute(VPN_DNS, 32)
                .setMtu(1500)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false)
            }

            try {
                builder.addAllowedApplication(cfg.targetPackage)
            } catch (e: Exception) {
                BotTelemetry.log("Package introuvable pour VPN: ${cfg.targetPackage}")
            }

            tunInterface = builder.establish()
            if (tunInterface == null) {
                BotTelemetry.log("Impossible d'ouvrir le tunnel VPN")
                stopVpn()
                return
            }

            BotTelemetry.vpnRunning = true
            BotTelemetry.log("VPN actif (${cfg.targetPackage}) — Domaines : ${cfg.blockedDomainsList().joinToString(", ")}")
            scope.launch { readLoop() }
        } catch (e: Exception) {
            BotTelemetry.log("Erreur VPN : ${e.message}")
            stopVpn()
        }
    }

    private fun stopVpn() {
        running.set(false)
        BotTelemetry.vpnRunning = false
        try {
            tunInterface?.close()
        } catch (_: Exception) {
        }
        tunInterface = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        BotTelemetry.log("Bloqueur VPN arrêté")
    }

    override fun onDestroy() {
        stopVpn()
        scope.cancel()
        super.onDestroy()
    }

    private fun readLoop() {
        val pfd = tunInterface ?: return
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val buffer = ByteArray(32767)

        while (running.get()) {
            val len = try {
                input.read(buffer)
            } catch (_: Exception) {
                break
            }
            if (len <= 0) continue

            val packet = buffer.copyOf(len)
            scope.launch {
                handlePacket(packet, output)
            }
        }
    }

    private fun handlePacket(pkt: ByteArray, output: FileOutputStream) {
        if (pkt.size < 28) return
        val version = (pkt[0].toInt() ushr 4) and 0x0F
        if (version != 4) return

        val ihl = (pkt[0].toInt() and 0x0F) * 4
        if (ihl < 20 || pkt.size < ihl + 8) return

        val proto = pkt[9].toInt() and 0xFF
        if (proto != 17) return

        val dstPort = ((pkt[ihl + 2].toInt() and 0xFF) shl 8) or (pkt[ihl + 3].toInt() and 0xFF)
        if (dstPort != 53) return

        val dnsOffset = ihl + 8
        val dnsLen = pkt.size - dnsOffset
        if (dnsLen < 12) return

        val qname = parseDnsQname(pkt, dnsOffset + 12, pkt.size)?.lowercase() ?: return
        val cfg = BotConfig.load(this)
        val isBlocked = cfg.blockedDomainsList().any { blocked ->
            qname == blocked || qname.endsWith(".$blocked")
        }

        val dnsPayload = if (isBlocked) {
            val hit = BotTelemetry.blockedDnsCount.incrementAndGet()
            if (hit <= 5 || hit % 15 == 0) {
                BotTelemetry.log("Bloqué média DNS : $qname (#$hit)")
            }
            buildNxDomainResponse(pkt, dnsOffset, dnsLen)
        } else {
            val queryBytes = pkt.copyOfRange(dnsOffset, pkt.size)
            forwardDnsUpstream(queryBytes) ?: return
        }

        val responsePacket = buildUdpIpv4Response(pkt, ihl, dnsPayload)
        synchronized(writeLock) {
            try {
                output.write(responsePacket)
            } catch (_: Exception) {
            }
        }
    }

    private fun parseDnsQname(pkt: ByteArray, start: Int, limit: Int): String? {
        var idx = start
        val parts = ArrayList<String>()
        while (idx < limit) {
            val len = pkt[idx].toInt() and 0xFF
            if (len == 0) break
            if ((len and 0xC0) != 0) break
            idx++
            if (idx + len > limit) return null
            parts.add(String(pkt, idx, len, Charsets.US_ASCII))
            idx += len
        }
        return if (parts.isEmpty()) null else parts.joinToString(".")
    }

    private fun buildNxDomainResponse(pkt: ByteArray, dnsOffset: Int, dnsLen: Int): ByteArray {
        val resp = pkt.copyOfRange(dnsOffset, dnsOffset + dnsLen)
        if (resp.size >= 12) {
            val rd = resp[2].toInt() and 0x01
            resp[2] = (0x80 or rd).toByte()
            resp[3] = 0x83.toByte()
            resp[6] = 0; resp[7] = 0
            resp[8] = 0; resp[9] = 0
            resp[10] = 0; resp[11] = 0
        }
        return resp
    }

    private fun forwardDnsUpstream(query: ByteArray): ByteArray? {
        val servers = listOf("1.1.1.1", "8.8.8.8")
        for (srv in servers) {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket()
                protect(socket)
                socket.soTimeout = 2500
                val addr = InetAddress.getByName(srv)
                socket.send(DatagramPacket(query, query.size, addr, 53))
                val recvBuf = ByteArray(4096)
                val recvPkt = DatagramPacket(recvBuf, recvBuf.size)
                socket.receive(recvPkt)
                return recvBuf.copyOf(recvPkt.length)
            } catch (_: Exception) {
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
        }
        return null
    }

    private fun buildUdpIpv4Response(req: ByteArray, reqIhl: Int, dnsResp: ByteArray): ByteArray {
        val ipHeaderLen = 20
        val udpLen = 8 + dnsResp.size
        val totalLen = ipHeaderLen + udpLen
        val out = ByteArray(totalLen)

        out[0] = 0x45.toByte()
        out[2] = ((totalLen ushr 8) and 0xFF).toByte()
        out[3] = (totalLen and 0xFF).toByte()
        out[5] = 1
        out[6] = 0x40.toByte()
        out[8] = 64
        out[9] = 17

        System.arraycopy(req, 16, out, 12, 4)
        System.arraycopy(req, 12, out, 16, 4)

        val checksum = ipv4Checksum(out, ipHeaderLen)
        out[10] = ((checksum ushr 8) and 0xFF).toByte()
        out[11] = (checksum and 0xFF).toByte()

        out[20] = req[reqIhl + 2]
        out[21] = req[reqIhl + 3]
        out[22] = req[reqIhl]
        out[23] = req[reqIhl + 1]
        out[24] = ((udpLen ushr 8) and 0xFF).toByte()
        out[25] = (udpLen and 0xFF).toByte()

        System.arraycopy(dnsResp, 0, out, 28, dnsResp.size)
        return out
    }

    private fun ipv4Checksum(buf: ByteArray, len: Int): Int {
        var sum = 0L
        var i = 0
        while (i < len) {
            val high = buf[i].toInt() and 0xFF
            val low = if (i + 1 < len) buf[i + 1].toInt() and 0xFF else 0
            sum += ((high shl 8) or low)
            i += 2
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFF).toInt()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Bloqueur médias AfreeMax", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("AfreeMax — Bloqueur actif")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}
