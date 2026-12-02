package br.com.autosense.autosense_mobile

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A aquisição pertence ao serviço; sair da Activity não encerra a viagem. */
class ObdService : Service() {
    private var wake: PowerManager.WakeLock? = null
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel("autosense_trip", "Viagem em andamento", NotificationManager.IMPORTANCE_LOW))
            manager.createNotificationChannel(NotificationChannel("autosense_alert", "Desvios persistentes", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
    private fun note(text: String, alert: Boolean = false): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, ObdService::class.java).setAction("STOP"), flags)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, if (alert) "autosense_alert" else "autosense_trip") else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        builder.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).setContentTitle(if (alert) "AutoSense · Desvio persistente" else "AutoSense · Viagem")
            .setContentText(text).setContentIntent(open).setOngoing(!alert).setOnlyAlertOnce(!alert)
        if (!alert) builder.addAction(Notification.Action.Builder(null, "Encerrar", stop).build())
        return builder.build()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { ObdRuntime.get(this).requestStop(); return START_NOT_STICKY }
        if (ObdRuntime.get(this).running.get()) return START_NOT_STICKY
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(7301, note("Conectando ao adaptador…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(7301, note("Conectando ao adaptador…"))
            wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoSense:trip").apply {
                setReferenceCounted(false); acquire(12 * 60 * 60 * 1000L)
            }
            ObdRuntime.get(this).start(this)
        } catch (e: Exception) { ObdRuntime.get(this).serviceError(e); stopSelf() }
        return START_NOT_STICKY
    }
    fun update(text: String) { (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(7301, note(text)) }
    fun alert(text: String, index: Int) {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(7400 + index, note(text, true))
    }
    override fun onDestroy() {
        ObdRuntime.get(this).serviceDestroyed()
        wake?.let { if (it.isHeld) it.release() }; wake = null
        @Suppress("DEPRECATION") stopForeground(true)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}

class ObdRuntime private constructor(private val context: Context) {
    val store = TripStore(context)
    val running = AtomicBoolean(false)
    val starting = AtomicBoolean(false)
    private val stop = AtomicBoolean(false)
    private val diagnosticsRequested = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()
    private val deadlines = Executors.newSingleThreadScheduledExecutor()
    private val socketLock = Any()
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var current: Map<String, Any?> = mapOf("phase" to "idle", "running" to false, "message" to "Pronto para iniciar uma viagem.")
    private val logs = ArrayDeque<String>()
    @Volatile private var serviceAlive = false
    @Volatile private var workerDone = true
    @Volatile private var interrupted = false
    @Volatile var activeId: String? = null; private set
    private fun log(text: String) { synchronized(logs) { logs.addLast("${utcAt()} $text"); while (logs.size > 200) logs.removeFirst() } }
    fun state(): Map<String, Any?> = LiveDashboard.age(current, SystemClock.elapsedRealtime()) + mapOf("running" to (running.get() || starting.get()), "diagnosticsPending" to diagnosticsRequested.get(), "logs" to synchronized(logs) { logs.toList() })
    fun requestDiagnostics() {
        require(current["phase"] == "recording" && running.get() && !stop.get()) { "Inicie uma viagem para consultar os códigos da ECU." }
        require(diagnosticsRequested.compareAndSet(false, true)) { "Consulta de códigos já solicitada." }
    }
    fun serviceError(e: Exception) { starting.set(false); log("ERRO ${e.message}"); current = current + mapOf("phase" to "error", "message" to (e.message ?: "Falha no serviço.")) }
    @Synchronized fun reserveStart() {
        require(!running.get() && !starting.get()) { "Uma viagem já está sendo iniciada." }
        stop.set(false); diagnosticsRequested.set(false); starting.set(true)
        current = mapOf("phase" to "connecting", "running" to true, "message" to "Iniciando serviço de aquisição…")
    }
    fun serviceDestroyed() {
        serviceAlive = false
        if (!workerDone) interrupted = true
        requestStop()
        if (workerDone) { running.set(false); starting.set(false) }
    }
    fun requestStop() { stop.set(true); synchronized(socketLock) { socket.also { socket = null } }?.let { try { it.close() } catch (_: IOException) { } } }
    private fun checkStop() { if (stop.get()) throw IOException("Viagem encerrada pelo usuário.") }
    private fun connect(address: String) {
        val bt = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: throw IOException("Bluetooth não disponível.")
        if (!bt.isEnabled) throw IOException("Ative o Bluetooth do celular.")
        val device = bt.bondedDevices.firstOrNull { it.address == address } ?: throw IOException("Pareie o OBDII nas configurações do Android.")
        if (Build.VERSION.SDK_INT < 31 || context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) bt.cancelDiscovery()
        var error: Exception? = null
        for (insecure in listOf(false, true)) {
            checkStop()
            val candidate = if (insecure) device.createInsecureRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"))
                else device.createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"))
            synchronized(socketLock) { socket = candidate }
            val expired = AtomicBoolean(false)
            val timeout = deadlines.schedule({ expired.set(true); try { candidate.close() } catch (_: IOException) { } }, 18, TimeUnit.SECONDS)
            try {
                candidate.connect(); checkStop(); if (expired.get()) throw IOException("Tempo de conexão esgotado.")
                log("Bluetooth conectado ${device.name}; socket alternativo=$insecure"); return
            } catch (e: IOException) { error = e; try { candidate.close() } catch (_: IOException) { } }
            finally { timeout.cancel(false) }
        }
        throw IOException("Falha no Bluetooth. Feche outros apps OBD. ${error?.message.orEmpty()}")
    }
    private data class Response(val raw: String, val request: String, val response: String, val elapsed: Long, val duration: Long)
    private fun command(command: String, timeoutMs: Long = 5000): Response {
        require(command in ObdProtocol.allowed) { "Comando não permitido." }; checkStop()
        val currentSocket = socket ?: throw IOException("Adaptador desconectado.")
        val start = SystemClock.elapsedRealtime(); val request = utcAt(); val raw = StringBuilder(); val expired = AtomicBoolean(false)
        log("> $command")
        val timer = deadlines.schedule({ expired.set(true); try { currentSocket.close() } catch (_: IOException) { } }, timeoutMs, TimeUnit.MILLISECONDS)
        try {
            val input = currentSocket.inputStream
            var discarded = 0
            while (input.available() > 0) { if (++discarded > 16384) throw IOException("Entrada serial fora de sincronismo."); if (input.read() < 0) throw IOException("Adaptador desconectado.") }
            currentSocket.outputStream.write((command + "\r").toByteArray(Charsets.US_ASCII)); currentSocket.outputStream.flush()
            while (raw.length < 16384) {
                val next = input.read(); if (next < 0) throw IOException("Conexão encerrada pelo adaptador.")
                if (expired.get()) throw IOException("Tempo de resposta esgotado.")
                if (next == '>'.code) {
                    val now = SystemClock.elapsedRealtime(); log("< ${raw.toString().replace("\r", " ").replace("\n", " ").take(500)} (${now - start} ms)")
                    return Response(raw.toString(), request, utcAt(), now, now - start)
                }; raw.append(next.toChar())
            }
            throw IOException("Resposta serial excedeu o limite.")
        } catch (e: Exception) {
            try { currentSocket.close() } catch (_: IOException) { }
            log("ERRO $command parcial=${raw.toString().take(500)}")
            throw IOException(if (expired.get()) "$command não terminou em ${timeoutMs / 1000} s. A conexão foi fechada." else e.message, e)
        } finally { timer.cancel(false) }
    }
    private fun initialize(config: VehicleConfig): Pair<Set<Int>, String> {
        require(command("ATZ").raw.uppercase().contains("ELM")) { "O dispositivo não se identificou como ELM327." }
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATSP${config.protocol}"))
            require(command(c).raw.uppercase().split(Regex("[\\r\\n]+")).any { it.trim() == "OK" }) { "O adaptador não aceitou $c." }
        var supported: Set<Int>? = null
        for (attempt in 1..2) {
            current = current + mapOf("message" to "Consultando a central · tentativa $attempt/2 · aguarde até 45 s…")
            val reply = command("0100", 45000)
            val exists = ObdProtocol.payload(reply.raw, 0, 4) != null
            if (exists) { supported = ObdProtocol.supported(reply.raw); break }
            if (attempt == 2) throw IOException("O ELM327 respondeu, mas a central não conectou: ${reply.raw.trim()}. Confira o protocolo e o diagnóstico.")
            Thread.sleep(1000); checkStop()
        }
        val all = supported!!.toMutableSet()
        for (base in listOf(0x20, 0x40)) if (base in all) {
            val response = command("01%02X".format(base))
            try { all.addAll(ObdProtocol.supported(response.raw, base)) }
            catch (e: IllegalArgumentException) { log("Página de PIDs não usada: ${e.message}"); break }
        }
        val voltage = command("ATRV")
        if (ObdProtocol.decode(ObdProtocol.ADAPTER_VOLTAGE, voltage.raw).value != null) all.add(ObdProtocol.ADAPTER_VOLTAGE)
        val description = command("ATDP").raw.replace(Regex("[\\r\\n]+"), " ").trim()
        return all to description
    }
    fun start(service: ObdService) {
        if (stop.get()) {
            starting.set(false); current = mapOf("phase" to "idle", "running" to false, "message" to "Conexão cancelada.")
            service.stopSelf(); return
        }
        if (!running.compareAndSet(false, true)) return
        starting.set(false); serviceAlive = true; workerDone = false; interrupted = false
        activeId = null
        current = mapOf("phase" to "connecting", "running" to true, "message" to "Conectando ao OBDII…")
        executor.execute {
            var core: TelemetryCore? = null; var config = store.config(); var startedUtc = ""; var protocolName = ""
            var failed: String? = null; var writer: java.io.BufferedWriter? = null
            var notifiedAlerts = 0
            var diagnosticData: Map<String, Any?> = emptyMap()
            val scheduler = SupplementalScheduler()
            try {
                config.validate(); connect(config.address)
                val initialized = initialize(config); protocolName = initialized.second
                val id = "autosense_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + "_" + UUID.randomUUID().toString().take(8)
                val start = SystemClock.elapsedRealtime(); startedUtc = utcAt()
                core = TelemetryCore(id, config, initialized.first, start, store.reference(config.vehicle))
                activeId = id; writer = store.csv(id).bufferedWriter(Charsets.UTF_8); writer.write("\uFEFF" + ObdProtocol.csvHeader); writer.flush()
                val disabled = mutableSetOf<Int>(); val failures = mutableMapOf<Int, Int>(); var emptyCycles = 0
                var savedAt = 0L; var notifiedAt = 0L
                while (!stop.get()) {
                    val available = initialized.first - disabled; val method = core.preferredMethod(available)
                    val primary = ObdProtocol.pollPlan(available, method)
                    if (primary.isEmpty()) throw IOException("Nenhum dos sensores principais está disponível na central.")
                    val plan = primary + scheduler.select(available, primary, SystemClock.elapsedRealtime(), config.collectionProfile)
                    var good = 0
                    for (pid in plan) {
                        checkStop(); val sensor = ObdProtocol.sensors.first { it.pid == pid }; val response = command(sensor.command)
                        val decoded = ObdProtocol.decode(pid, response.raw); if (decoded.value != null) good++
                        core.reading(pid, decoded, response.elapsed, method)
                        scheduler.observed(pid, response.elapsed)
                        val fields = listOf(id + ".csv", response.request, response.response, response.elapsed - core.startedMono,
                            sensor.command, sensor.name, decoded.value, sensor.unit, decoded.status, response.duration, response.raw, sensor.source)
                        writer.write(fields.joinToString(";") { ObdProtocol.csvCell(it) } + "\r\n"); writer.flush()
                        if (decoded.value == null) {
                            failures[pid] = (failures[pid] ?: 0) + 1
                            if (pid !in ObdProtocol.basePids && failures.getValue(pid) >= 3) { disabled.add(pid); log("${sensor.command} suspenso nesta viagem após três leituras sem valor.") }
                        } else failures[pid] = 0
                        // Publica cada resposta; um catálogo amplo não congela a interface até o fim do ciclo.
                        current = snapshot(core, config, startedUtc, protocolName, "running", response.elapsed) + mapOf(
                            "phase" to "recording", "message" to "Coleta em andamento.", "diagnostics" to diagnosticData,
                            "fuelNeedsSetup" to (method != null && method != FuelMethod.DIRECT && !config.fuelConfigured),
                            "disabledPids" to disabled.map { p -> ObdProtocol.sensors.first { it.pid == p }.command })
                    }
                    if (diagnosticsRequested.getAndSet(false)) {
                        val stored = command("03"); val pending = command("07")
                        diagnosticData = mapOf("checkedUtc" to utcAt(),
                            "stored" to ObdProtocol.decodeDtcs(stored.raw, 3).asMap(),
                            "pending" to ObdProtocol.decodeDtcs(pending.raw, 7).asMap(),
                            "rawStored" to stored.raw, "rawPending" to pending.raw)
                    }
                    val now = SystemClock.elapsedRealtime(); core.advance(now)
                    val data = snapshot(core, config, startedUtc, protocolName, "running", now) + mapOf(
                        "fuelNeedsSetup" to (method != null && method != FuelMethod.DIRECT && !config.fuelConfigured),
                        "fuelMethod" to method?.label, "diagnostics" to diagnosticData,
                        "disabledPids" to disabled.map { p -> ObdProtocol.sensors.first { it.pid == p }.command })
                    current = data + mapOf("phase" to "recording", "message" to "Viagem em andamento. A coleta continua com a tela apagada.")
                    if (now - savedAt >= 15000) { store.save(id, data); savedAt = now }
                    if (now - notifiedAt >= 5000) { service.update("${String.format(Locale("pt", "BR"), "%.2f", core.trip.distanceKm)} km · coleta em andamento"); notifiedAt = now }
                    if (core.alerts.size > notifiedAlerts) {
                        core.alerts.drop(notifiedAlerts).forEachIndexed { index, alert -> service.alert("${alert.name} fora do padrão comparável. Confira o aplicativo.", notifiedAlerts + index) }
                        notifiedAlerts = core.alerts.size
                    }
                    emptyCycles = if (good == 0) emptyCycles + 1 else 0
                    if (emptyCycles >= 3) throw IOException("Três ciclos sem leituras válidas; viagem encerrada.")
                    Thread.sleep(80)
                }
            } catch (e: Exception) { if (!stop.get()) { failed = e.message ?: "Falha na leitura."; log("ERRO $failed") } }
            finally {
                try { writer?.close() } catch (_: IOException) { }
                val ending = SystemClock.elapsedRealtime()
                core?.let { c ->
                    try {
                        c.finish(ending)
                        val finalStatus = if (interrupted) "interrupted" else if (failed == null) "finished" else "error"
                        val data = snapshot(c, config, startedUtc, protocolName, finalStatus, ending) + mapOf("finishedUtc" to utcAt(), "error" to failed, "diagnostics" to diagnosticData)
                        store.save(c.id, data)
                        current = data + mapOf("phase" to if (failed == null) "finished" else "error", "message" to (failed ?: "Viagem salva no celular."))
                    } catch (e: Exception) { serviceError(e) }
                }
                if (core == null) current = current + mapOf("phase" to if (failed == null) "idle" else "error", "message" to (failed ?: "Conexão cancelada."))
                requestStop(); diagnosticsRequested.set(false); activeId = null; workerDone = true
                if (!serviceAlive) running.set(false)
                service.stopSelf()
            }
        }
    }
    private fun snapshot(core: TelemetryCore, config: VehicleConfig, started: String, protocol: String, status: String, now: Long): Map<String, Any?> =
        core.snapshot(now) + mapOf("version" to "4.1.0", "config" to config.asMap(), "startedUtc" to started,
            "protocolName" to protocol, "status" to status, "approvedReference" to false)
    companion object {
        @Volatile private var singleton: ObdRuntime? = null
        fun get(context: Context): ObdRuntime = singleton ?: synchronized(this) { singleton ?: ObdRuntime(context.applicationContext).also { singleton = it } }
    }
}
