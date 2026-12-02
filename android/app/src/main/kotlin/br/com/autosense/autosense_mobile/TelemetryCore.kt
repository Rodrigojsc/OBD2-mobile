package br.com.autosense.autosense_mobile

import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

internal const val DEFAULT_VEHICLE_NAME = "Meu veículo"

// A versão anterior gravava este nome automaticamente nas preferências e viagens.
internal fun vehicleDisplayName(name: String): String =
    if (name == "Audi A3 2003 1.6 EA111") DEFAULT_VEHICLE_NAME else name

/** Núcleo puro JVM: protocolo, consumo, janelas e comparação robusta. Sem Android. */
data class VehicleConfig(
    val vehicle: String = DEFAULT_VEHICLE_NAME, val address: String = "", val protocol: String = "3",
    val fuelConfigured: Boolean = false, val ethanolPercent: Double = 30.0,
    val engineLiters: Double = 1.6, val volumetricEfficiency: Double = 0.85,
    val fuelCorrection: Double = 1.0, val ac: String = "unknown", val collectionProfile: String = "balanced"
) {
    fun validate() {
        require(vehicle.isNotBlank() && vehicle.length <= 80) { "Identifique o veículo (até 80 caracteres)." }
        require(protocol in (0..9).map { it.toString() }) { "Protocolo inválido." }
        require(ethanolPercent.isFinite() && ethanolPercent in 0.0..35.0) { "Informe de 0 a 35% de etanol na gasolina." }
        require(engineLiters.isFinite() && engineLiters in 0.5..8.0) { "Cilindrada deve estar entre 0,5 e 8,0 L." }
        require(volumetricEfficiency.isFinite() && volumetricEfficiency in 0.5..1.1) { "Eficiência volumétrica deve estar entre 0,50 e 1,10." }
        require(fuelCorrection.isFinite() && fuelCorrection in 0.5..2.0) { "Correção de consumo deve estar entre 0,50 e 2,00." }
        require(ac in listOf("unknown", "on", "off")) { "Configuração do ar-condicionado inválida." }
        require(collectionProfile in listOf("essential", "balanced", "complete")) { "Perfil de coleta inválido." }
    }
    val fuelDensity: Double get() = (1 - ethanolPercent / 100) * 740 + ethanolPercent / 100 * 789
    val afr: Double get() = ((1 - ethanolPercent / 100) * 740 * 14.7 + ethanolPercent / 100 * 789 * 9.0) / fuelDensity
    fun asMap(): Map<String, Any> = mapOf("vehicle" to vehicle, "address" to address, "protocol" to protocol,
        "fuelConfigured" to fuelConfigured, "ethanolPercent" to ethanolPercent, "engineLiters" to engineLiters,
        "volumetricEfficiency" to volumetricEfficiency, "fuelCorrection" to fuelCorrection, "ac" to ac, "collectionProfile" to collectionProfile)
    companion object {
        fun fromMap(m: Map<String, Any?>): VehicleConfig = VehicleConfig(
            vehicle = vehicleDisplayName(m["vehicle"] as? String ?: DEFAULT_VEHICLE_NAME), address = m["address"] as? String ?: "",
            protocol = m["protocol"] as? String ?: "3", fuelConfigured = m["fuelConfigured"] as? Boolean ?: false,
            ethanolPercent = (m["ethanolPercent"] as? Number)?.toDouble() ?: 30.0,
            engineLiters = (m["engineLiters"] as? Number)?.toDouble() ?: 1.6,
            volumetricEfficiency = (m["volumetricEfficiency"] as? Number)?.toDouble() ?: 0.85,
            fuelCorrection = (m["fuelCorrection"] as? Number)?.toDouble() ?: 1.0,
            ac = m["ac"] as? String ?: "unknown", collectionProfile = m["collectionProfile"] as? String ?: "balanced"
        ).also { it.validate() }
    }
}

enum class FuelMethod(val label: String, val estimated: Boolean) {
    DIRECT("Taxa informada pela central", false), MAF("Estimativa por MAF", true), MAP("Estimativa por MAP", true)
}
data class Sample(val time: Long, val value: Double)
data class FuelPoint(val time: Long, val litersPerHour: Double, val method: FuelMethod)

/** Atualiza a idade também enquanto o transporte aguarda a próxima resposta. */
object LiveDashboard {
    fun age(frame: Map<String, Any?>, now: Long): Map<String, Any?> {
        if (frame["phase"] != "recording") return frame
        val sampled = (frame["sampledMonoMs"] as? Number)?.toLong() ?: return frame
        val delta = max(0L, now - sampled)
        val oldElapsed = (frame["elapsedMs"] as? Number)?.toLong() ?: 0L
        val fuelAge = (frame["fuelAgeMs"] as? Number)?.toLong()?.plus(delta)
        val staleFuel = fuelAge == null || fuelAge > FuelMath.MAX_AGE_MS
        val sensors = (frame["sensors"] as? List<*>)?.map { entry ->
            @Suppress("UNCHECKED_CAST") val sensor = entry as? Map<String, Any?> ?: return@map entry
            val age = (sensor["ageMs"] as? Number)?.toLong()?.plus(delta)
            val ttl = (sensor["maxAgeMs"] as? Number)?.toLong() ?: FuelMath.MAX_AGE_MS
            if (age != null && age > ttl && sensor["value"] != null)
                sensor + mapOf("value" to null, "text" to null, "status" to "desatualizado", "ageMs" to age)
            else sensor + mapOf("ageMs" to age)
        }
        val speedMissing = sensors?.filterIsInstance<Map<*, *>>()?.firstOrNull { it["pid"] == "010D" }?.get("value") == null
        return frame + mapOf("sensors" to sensors, "elapsedMs" to oldElapsed + delta,
            "fuelRate" to if (staleFuel) null else frame["fuelRate"],
            "instantKmL" to if (staleFuel || speedMissing) null else frame["instantKmL"],
            "fuelCoverage" to if (oldElapsed + delta > 0) ((frame["fuelCoverage"] as? Number)?.toDouble() ?: 0.0) * oldElapsed / (oldElapsed + delta) else 0.0)
    }
}

object FuelMath {
    const val MAX_AGE_MS = 8000L
    fun method(supported: Set<Int>): FuelMethod? = when {
        0x5E in supported -> FuelMethod.DIRECT
        0x10 in supported -> FuelMethod.MAF
        supported.containsAll(setOf(0x0B, 0x0C, 0x0F)) -> FuelMethod.MAP
        else -> null
    }
    fun fromMaf(gramsPerSecond: Double, config: VehicleConfig): Double =
        gramsPerSecond * 3600 / (config.afr * config.fuelDensity) * config.fuelCorrection
    fun airFromMap(mapKpa: Double, rpm: Double, intakeC: Double, config: VehicleConfig): Double? {
        val kelvin = intakeC + 273.15
        if (kelvin <= 0 || mapKpa < 0 || rpm < 0) return null
        return mapKpa * config.engineLiters * rpm * config.volumetricEfficiency * 1000 / (120 * 287.05 * kelvin)
    }
}

/** Segmentos são cruzados no tempo: média nunca usa distância de um trecho sem vazão. */
class TripIntegrator {
    private data class Segment(val a: Sample, val b: Sample) {
        fun at(t: Long): Double = a.value + (b.value - a.value) * (t - a.time).toDouble() / (b.time - a.time)
        fun integrate(start: Long = a.time, end: Long = b.time): Double = (at(start) + at(end)) / 2 * (end - start) / 3600000
    }
    private var lastSpeed: Sample? = null
    private var lastFuel: FuelPoint? = null
    private val speedSegments = ArrayDeque<Segment>()
    private val fuelSegments = ArrayDeque<Segment>()
    var distanceKm = 0.0; private set
    var totalLiters = 0.0; private set
    var commonDistanceKm = 0.0; private set
    var commonLiters = 0.0; private set
    var commonMs = 0L; private set
    var speedMs = 0L; private set
    var fuelMs = 0L; private set
    val methods = linkedSetOf<FuelMethod>()
    val average: Double? get() = if (commonLiters > 0) commonDistanceKm / commonLiters else null
    fun breakSpeed() { lastSpeed = null }
    fun breakFuel() { lastFuel = null }
    fun speed(point: Sample) {
        lastSpeed?.let { old -> if (point.time > old.time && point.time - old.time <= FuelMath.MAX_AGE_MS) {
            val segment = Segment(old, point); distanceKm += segment.integrate(); speedMs += point.time - old.time; speedSegments.add(segment)
        } }
        lastSpeed = point; cross()
    }
    fun fuel(point: FuelPoint) {
        methods.add(point.method)
        lastFuel?.let { old -> if (point.method == old.method && point.time > old.time && point.time - old.time <= FuelMath.MAX_AGE_MS) {
            val segment = Segment(Sample(old.time, old.litersPerHour), Sample(point.time, point.litersPerHour))
            totalLiters += segment.integrate(); fuelMs += point.time - old.time; fuelSegments.add(segment)
        } }
        lastFuel = point; cross()
    }
    private fun cross() {
        while (speedSegments.isNotEmpty() && fuelSegments.isNotEmpty()) {
            val v = speedSegments.first; val f = fuelSegments.first
            val start = max(v.a.time, f.a.time); val end = min(v.b.time, f.b.time)
            if (end > start) { commonDistanceKm += v.integrate(start, end); commonLiters += f.integrate(start, end); commonMs += end - start }
            if (v.b.time <= f.b.time) speedSegments.removeFirst() else fuelSegments.removeFirst()
        }
        // Em ausência prolongada do outro sensor, não acumula memória indefinidamente.
        while (speedSegments.size > 64) speedSegments.removeFirst()
        while (fuelSegments.size > 64) fuelSegments.removeFirst()
    }
}

object Robust {
    fun quantile(values: List<Double>, p: Double): Double? {
        if (values.isEmpty()) return null
        val s = values.sorted(); val x = (s.size - 1) * p; val i = x.toInt()
        return s[i] + (s[min(i + 1, s.lastIndex)] - s[i]) * (x - i)
    }
    fun median(values: List<Double>): Double? = quantile(values, .5)
    fun scale(values: List<Double>, floor: Double): Double {
        val center = median(values) ?: return floor
        return max(floor, 1.4826 * (median(values.map { abs(it - center) }) ?: 0.0))
    }
    fun slope(samples: List<Sample>): Double? {
        if (samples.size < 2) return null
        val x = samples.map { (it.time - samples.first().time) / 60000.0 }; val y = samples.map { it.value }
        val mx = x.average(); val my = y.average(); val den = x.sumOf { (it - mx).pow(2) }
        return if (den == 0.0) null else x.indices.sumOf { (x[it] - mx) * (y[it] - my) } / den
    }
}

data class ReferenceWindow(val session: String, val state: String, val ac: String, val features: Map<String, Double>)
data class Score(val key: String, val name: String, val unit: String, val value: Double, val center: Double, val spread: Double) {
    val score get() = abs(value - center) / spread
    fun asMap(): Map<String, Any> = mapOf("key" to key, "name" to name, "unit" to unit, "value" to value,
        "center" to center, "score" to score, "lower" to center - 4 * spread, "upper" to center + 4 * spread)
}
data class WindowResult(val index: Int, val start: Long, val end: Long, val state: String, val ac: String,
    val valid: Boolean, val hot: Boolean, val features: Map<String, Double>, var status: String, var reason: String,
    val scores: MutableList<Score> = mutableListOf()) {
    fun asMap(): Map<String, Any> = mapOf("index" to index, "startMs" to start, "endMs" to end, "state" to state,
        "ac" to ac, "valid" to valid, "hot" to hot, "features" to features, "status" to status, "reason" to reason,
        "scores" to scores.map { it.asMap() })
}
data class AlertEvent(val key: String, val name: String, val start: Long, var end: Long, val detectedAt: Long,
    var windows: Int, var peak: Score) {
    fun asMap(): Map<String, Any> = mapOf("key" to key, "name" to name, "startMs" to start, "endMs" to end,
        "detectedAtMs" to detectedAt, "windows" to windows, "peak" to peak.asMap())
}

class TelemetryCore(val id: String, val config: VehicleConfig, val supported: Set<Int>,
    val startedMono: Long, val reference: List<ReferenceWindow> = emptyList()) {
    private data class Live(val sample: Sample?, val status: String, val text: String? = null, val details: Map<String, Any?> = emptyMap())
    private val latest = mutableMapOf<Int, Live>()
    private val traces = mutableMapOf<Int, ArrayDeque<Double>>()
    private val temperatureHistory = ArrayDeque<Sample>()
    private val bucket = mutableMapOf<Int, MutableList<Sample>>()
    private var windowIndex = 0
    private var warmAt: Long? = null
    private var lastFuel: FuelPoint? = null
    val trip = TripIntegrator()
    val windows = mutableListOf<WindowResult>()
    val alerts = mutableListOf<AlertEvent>()
    var goodRows = 0; private set
    var badRows = 0; private set
    private val runs = mutableMapOf<String, MutableList<WindowResult>>()
    private val activeEvents = mutableMapOf<String, AlertEvent>()
    val referenceSessions get() = reference.map { it.session }.toSet().size
    val thermalReady get() = warmAt != null
    private var commonEvaluatedMs = 0L

    fun preferredMethod(available: Set<Int> = supported): FuelMethod? = FuelMath.method(available)
    private fun fresh(pid: Int, now: Long, maxAgeMs: Long = FuelMath.MAX_AGE_MS): Sample? = latest[pid]?.sample?.takeIf { now >= it.time && now - it.time <= maxAgeMs }
    fun reading(pid: Int, decoded: ObdProtocol.Reading, now: Long, method: FuelMethod? = preferredMethod()) {
        advance(now)
        val value = decoded.value?.takeIf { it.isFinite() }
        if (value == null) {
            badRows++; latest[pid] = Live(null, decoded.status)
            if (pid == 0x0D) trip.breakSpeed()
            if ((method == FuelMethod.DIRECT && pid == 0x5E) || (method == FuelMethod.MAF && pid == 0x10) ||
                (method == FuelMethod.MAP && pid in listOf(0x0B, 0x0F, 0x0C))) { lastFuel = null; trip.breakFuel() }
            return
        }
        goodRows++; val sample = Sample(now, value); latest[pid] = Live(sample, "ok", decoded.text, decoded.details)
        bucket.getOrPut(pid) { mutableListOf() }.add(sample)
        traces.getOrPut(pid) { ArrayDeque() }.apply { add(value); while (size > 60) removeFirst() }
        if (pid == 0x0D) trip.speed(sample)
        if (pid == 0x05) {
            temperatureHistory.add(sample)
            while (temperatureHistory.isNotEmpty() && now - temperatureHistory.first.time > 150000) temperatureHistory.removeFirst()
            val h = temperatureHistory.toList()
            if (warmAt == null && h.size >= 15 && h.last().time - h.first().time >= 120000 &&
                (Robust.median(h.map { it.value }) ?: 0.0) >= 80 &&
                h.maxOf { it.value } - h.minOf { it.value } <= 5 && abs(Robust.slope(h) ?: 999.0) <= 1.0) warmAt = now
        }
        val trigger = when (method) { FuelMethod.DIRECT -> 0x5E; FuelMethod.MAF -> 0x10; FuelMethod.MAP -> 0x0B; null -> -1 }
        if (pid == trigger) {
            val rate = when (method) {
                FuelMethod.DIRECT -> value
                FuelMethod.MAF -> if (config.fuelConfigured) FuelMath.fromMaf(value, config) else null
                FuelMethod.MAP -> {
                    val rpm = fresh(0x0C, now); val intake = fresh(0x0F, now)
                    if (config.fuelConfigured && rpm != null && intake != null) FuelMath.airFromMap(value, rpm.value, intake.value, config)?.let { FuelMath.fromMaf(it, config) } else null
                }
                null -> null
            }
            if (rate != null && rate.isFinite() && rate >= 0 && method != null) {
                val point = FuelPoint(now, rate, method); trip.fuel(point); lastFuel = point
            } else { lastFuel = null; trip.breakFuel() }
        }
    }
    fun advance(now: Long) {
        while (now >= startedMono + (windowIndex + 1) * 30000L) closeWindow(startedMono + (windowIndex + 1) * 30000L, true)
    }
    fun finish(now: Long) { advance(now); if (bucket.values.any { it.isNotEmpty() }) closeWindow(now, false) }
    private fun closeWindow(end: Long, complete: Boolean) {
        val start = startedMono + windowIndex * 30000L
        fun med(pid: Int) = Robust.median(bucket[pid].orEmpty().map { it.value })
        fun iqr(pid: Int): Double? { val v = bucket[pid].orEmpty().map { it.value }; return if (v.isEmpty()) null else Robust.quantile(v, .75)!! - Robust.quantile(v, .25)!! }
        val f = mutableMapOf<String, Double>()
        listOf("temp" to med(0x05), "rpm" to med(0x0C), "speed" to med(0x0D), "load" to med(0x04),
            "throttle" to med(0x11), "rpmIqr" to iqr(0x0C), "throttleIqr" to iqr(0x11), "tempSlope" to Robust.slope(bucket[0x05].orEmpty()))
            .forEach { (k,v) -> if (v != null) f[k] = v }
        val state = when { (Robust.quantile(bucket[0x0D].orEmpty().map { it.value }, .9) ?: 999.0) <= 1 -> "parado"
            (f["speed"] ?: -1.0) >= 5 -> "movimento"; else -> "transicao" }
        val valid = complete && ObdProtocol.basePids.all { pid -> val a = bucket[pid].orEmpty()
            a.size >= 5 && a.last().time - a.first().time >= 20000 && a.zipWithNext().none { it.second.time - it.first.time > 8000 } }
        val hot = warmAt?.let { start >= it } ?: false
        val w = WindowResult(windowIndex, start - startedMono, end - startedMono, state, config.ac, valid, hot, f,
            if (!valid) "qualidade" else if (!hot) "aquecendo" else "referencia", "")
        w.reason = when { !valid -> "Janela curta ou sem cobertura dos cinco sensores."
            !hot -> "Aguardando estabilidade térmica; não é diagnóstico."
            referenceSessions < 3 -> "Referência em formação: confirme três viagens com funcionamento verificado."
            else -> "Sem referência comparável suficiente." }
        if (valid && hot && referenceSessions >= 3) evaluate(w)
        windows.add(w)
        updatePersistence(w)
        bucket.clear(); windowIndex++
    }
    private data class Indicator(val key: String, val name: String, val unit: String, val floor: Double, val parked: Boolean = false)
    private val indicators = listOf(Indicator("temp", "Temperatura", "°C", 1.5), Indicator("tempSlope", "Tendência térmica", "°C/min", 1.0),
        Indicator("rpm", "Rotação com carro parado", "rpm", 75.0, true), Indicator("rpmIqr", "Oscilação de rotação", "rpm", 40.0, true))
    private fun evaluate(w: WindowResult) {
        val candidates = reference.filter { it.state == w.state && it.ac == w.ac }
        if (candidates.size < 12 || candidates.map { it.session }.toSet().size < 2) return
        for (i in indicators) {
            if (i.parked && (w.state != "parado" || (w.features["throttleIqr"] ?: 999.0) > 3)) continue
            val context = if (i.parked) listOf("load" to 5.0, "throttle" to 3.0) else listOf("rpm" to 250.0, "speed" to 5.0, "load" to 5.0, "throttle" to 3.0)
            if ((context.map { it.first } + i.key).any { it !in w.features || candidates.any { r -> it !in r.features } }) continue
            val scales = context.map { (key,floor) -> Robust.scale(candidates.map { it.features.getValue(key) }, floor) }
            val neighbors = candidates.map { r -> r to sqrt(context.indices.map { k ->
                ((r.features.getValue(context[k].first) - w.features.getValue(context[k].first)) / scales[k]).pow(2) }.average()) }
                .filter { it.second <= 2.5 }.sortedBy { it.second }.take(40).map { it.first }
            if (neighbors.size < 12 || neighbors.map { it.session }.toSet().size < 2) continue
            val values = neighbors.map { it.features.getValue(i.key) }
            w.scores.add(Score(i.key, i.name, i.unit, w.features.getValue(i.key), Robust.median(values)!!, Robust.scale(values, i.floor)))
        }
        if (w.scores.isEmpty()) return
        commonEvaluatedMs += w.end - w.start
        val different = w.scores.any { it.score > 4 }
        w.status = if (different) "observacao" else "sem_desvio"
        w.reason = if (different) "Desvio estatístico nesta janela." else "Nenhum desvio nos indicadores avaliados."
    }
    private fun updatePersistence(w: WindowResult) {
        for (i in indicators) {
            val score = w.scores.firstOrNull { it.key == i.key && it.score > 4 }
            val run = runs.getOrPut(i.key) { mutableListOf() }
            val previous = run.lastOrNull()
            if (score == null || (previous != null && (previous.index + 1 != w.index || previous.state != w.state || previous.ac != w.ac))) {
                run.clear(); activeEvents.remove(i.key)
            }
            if (score == null) continue
            run.add(w)
            if (run.size >= 2) {
                val event = activeEvents[i.key] ?: AlertEvent(i.key, i.name, run.first().start, w.end, w.end, 0, score).also {
                    alerts.add(it); activeEvents[i.key] = it
                }
                event.end = w.end; event.windows = run.size
                if (score.score > event.peak.score) event.peak = score
                for (old in run) old.status = "alerta"
            }
        }
    }
    fun snapshot(now: Long): Map<String, Any?> {
        val elapsed = max(0L, now - startedMono)
        val speed = fresh(0x0D, now)?.value
        val fuel = lastFuel?.takeIf { now >= it.time && now - it.time <= FuelMath.MAX_AGE_MS }
        val instant = if (speed != null && speed > 1 && fuel != null && fuel.litersPerHour > 0) speed / fuel.litersPerHour else null
        val lastWindow = windows.lastOrNull()
        return mapOf("id" to id, "sampledMonoMs" to now, "fuelAgeMs" to fuel?.let { now - it.time }, "elapsedMs" to elapsed, "rows" to goodRows + badRows, "validRows" to goodRows, "invalidRows" to badRows,
            "distanceKm" to trip.distanceKm, "liters" to if (trip.fuelMs > 0) trip.totalLiters else null,
            "averageKmL" to trip.average, "instantKmL" to instant, "fuelRate" to fuel?.litersPerHour,
            "fuelSource" to fuel?.method?.label, "estimated" to trip.methods.any { it.estimated },
            "fuelSources" to trip.methods.map { it.label }, "fuelCoverage" to if (elapsed > 0) min(1.0, trip.commonMs.toDouble() / elapsed) else 0.0,
            "distanceCoveredKm" to if (trip.commonMs > 0) trip.commonDistanceKm else null,
            "litersCovered" to if (trip.commonMs > 0) trip.commonLiters else null,
            "comparisonMs" to commonEvaluatedMs, "referenceSessions" to referenceSessions, "thermalReady" to thermalReady,
            "analysisStatus" to (lastWindow?.status ?: "aguardando"), "analysisReason" to (lastWindow?.reason ?: "Aguardando a primeira janela de 30 segundos."),
            "alerts" to alerts.map { it.asMap() }, "windows" to windows.map { it.asMap() },
            "eligibleWindows" to windows.count { it.valid && it.hot }, "supported" to supported.filter { it in 0..255 }.sorted().map { "%02X".format(it) },
            "adapterVoltageSupported" to (ObdProtocol.ADAPTER_VOLTAGE in supported),
            "sensors" to ObdProtocol.sensors.map { s ->
                val primary = s.pid in ObdProtocol.pollPlan(supported, preferredMethod())
                val enabled = primary || config.collectionProfile != "essential"
                val ttl = if (primary) FuelMath.MAX_AGE_MS else s.maxAgeMs
                val live = if (enabled) fresh(s.pid, now, ttl) else null
                s.asMap() + mapOf("supported" to (s.pid in supported), "enabled" to enabled, "maxAgeMs" to ttl,
                    "value" to live?.value, "lastValue" to latest[s.pid]?.sample?.value, "text" to if (live != null) latest[s.pid]?.text else null,
                    "details" to if (live != null) latest[s.pid]?.details else emptyMap<String, Any?>(),
                    "status" to if (s.pid !in supported) "não disponível" else if (!enabled) "pausado neste perfil" else if (live != null) "ok" else if (latest[s.pid]?.sample != null) "desatualizado" else latest[s.pid]?.status ?: "aguardando",
                    "ageMs" to latest[s.pid]?.sample?.let { now - it.time }, "trace" to traces[s.pid].orEmpty().toList()) })
    }
}
