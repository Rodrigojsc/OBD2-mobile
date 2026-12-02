package br.com.autosense.autosense_mobile

/** Catálogo genérico SAE J1979. Estar no catálogo não comprova suporte no veículo. */
object ObdProtocol {
    const val ADAPTER_VOLTAGE = 0x1000
    data class Sensor(
        val pid: Int, val name: String, val unit: String, val bytes: Int,
        val group: String = "Motor", val periodMs: Long = 10000,
        val maxAgeMs: Long = 30000, val kind: String = "number"
    ) {
        val command: String get() = if (pid == ADAPTER_VOLTAGE) "ATRV" else "01%02X".format(pid)
        val source: String get() = if (pid == ADAPTER_VOLTAGE) "ELM327" else "ECU"
        fun asMap(): Map<String, Any?> = mapOf("pid" to command, "name" to name, "unit" to unit,
            "group" to group, "source" to source, "kind" to kind, "maxAgeMs" to maxAgeMs)
    }
    data class Reading(val value: Double?, val status: String, val text: String? = null,
        val details: Map<String, Any?> = emptyMap())
    val sensors = listOf(
        Sensor(0x0C, "Rotação", "rpm", 2), Sensor(0x0D, "Velocidade", "km/h", 1),
        Sensor(0x05, "Temperatura do líquido", "°C", 1), Sensor(0x04, "Carga calculada", "%", 1),
        Sensor(0x11, "Borboleta", "%", 1),
        Sensor(0x0F, "Temperatura do ar", "°C", 1, "Admissão"),
        Sensor(0x0B, "Pressão de admissão MAP", "kPa", 1, "Admissão"),
        Sensor(0x10, "Fluxo de ar MAF", "g/s", 2, "Admissão"),
        Sensor(0x0E, "Avanço de ignição", "°", 1),
        Sensor(0x06, "Correção curta B1 (STFT)", "%", 1, "Mistura"),
        Sensor(0x07, "Correção longa B1 (LTFT)", "%", 1, "Mistura"),
        Sensor(0x14, "Sonda O2 1 · tensão", "V", 2, "Mistura"),
        Sensor(0x15, "Sonda O2 2 · tensão", "V", 2, "Mistura"),
        Sensor(0x24, "Lambda O2 1 · sensor de tensão", "λ", 4, "Mistura"),
        Sensor(0x34, "Lambda O2 1 · sensor de corrente", "λ", 4, "Mistura"),
        Sensor(0x44, "Lambda comandado", "λ", 2, "Mistura"),
        Sensor(0x03, "Estado da malha de combustível", "", 2, "Mistura", kind = "state"),
        Sensor(0x0A, "Pressão de combustível", "kPa", 1, "Combustível"),
        Sensor(0x5E, "Taxa de combustível da ECU", "L/h", 2, "Combustível"),
        Sensor(0x2F, "Nível do tanque", "%", 1, "Combustível", 30000, 120000),
        Sensor(0x52, "Etanol informado pela ECU", "%", 1, "Combustível", 30000, 120000),
        Sensor(0x42, "Tensão da central", "V", 2, "Elétrica"),
        Sensor(ADAPTER_VOLTAGE, "Tensão na tomada OBD", "V", 0, "Elétrica", 15000, 45000),
        Sensor(0x01, "Luz de injeção e contagem DTC", "DTC", 4, "Diagnóstico", 15000, 60000, "state"),
        Sensor(0x1F, "Tempo desde a partida", "s", 2, "Diagnóstico", 15000, 60000),
        Sensor(0x21, "Distância com MIL acesa", "km", 2, "Diagnóstico", 30000, 120000),
        Sensor(0x30, "Aquecimentos após apagar DTC", "ciclos", 1, "Diagnóstico", 30000, 120000),
        Sensor(0x31, "Distância após apagar DTC", "km", 2, "Diagnóstico", 30000, 120000),
        Sensor(0x4D, "Tempo com MIL acesa", "min", 2, "Diagnóstico", 30000, 120000),
        Sensor(0x4E, "Tempo após apagar DTC", "min", 2, "Diagnóstico", 30000, 120000),
        Sensor(0x2C, "EGR comandada", "%", 1, "Emissões"),
        Sensor(0x2D, "Erro de EGR", "%", 1, "Emissões"),
        Sensor(0x2E, "Purga do cânister comandada", "%", 1, "Emissões"),
        Sensor(0x32, "Pressão do sistema EVAP", "Pa", 2, "Emissões"),
        Sensor(0x33, "Pressão barométrica", "kPa", 1, "Admissão", 30000, 120000),
        Sensor(0x3C, "Catalisador B1 S1", "°C", 2, "Emissões"),
        Sensor(0x3E, "Catalisador B1 S2", "°C", 2, "Emissões"),
        Sensor(0x43, "Carga absoluta", "%", 2),
        Sensor(0x45, "Borboleta relativa", "%", 1),
        Sensor(0x46, "Temperatura ambiente da ECU", "°C", 1, "Ambiente", 30000, 120000),
        Sensor(0x4C, "Atuador da borboleta comandado", "%", 1),
        Sensor(0x5C, "Temperatura do óleo", "°C", 1, "Motor", 15000, 60000)
    )
    val basePids = listOf(0x0C, 0x0D, 0x05, 0x04, 0x11)
    val allowed = sensors.map { it.command }.toSet() + setOf(
        "0100", "0120", "0140", "03", "07", "ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATI", "ATDP"
    ) + (0..9).map { "ATSP$it" }

    /** Sensores necessários para consumo e referência têm prioridade em todos os ciclos. */
    fun pollPlan(available: Set<Int>, method: FuelMethod?): List<Int> {
        val priority = when (method) {
            FuelMethod.DIRECT -> listOf(0x0D, 0x5E, 0x0C, 0x05)
            FuelMethod.MAF -> listOf(0x0D, 0x10, 0x0C, 0x05)
            FuelMethod.MAP -> listOf(0x0D, 0x0C, 0x0F, 0x0B, 0x05)
            null -> listOf(0x0D, 0x0C, 0x05)
        }
        return (priority + basePids).filter { it in available }.distinct()
    }
    private fun hexLines(raw: String): List<List<Int>> = raw.replace('>', '\r').split(Regex("[\\r\\n]+"))
        .map { it.uppercase().replace(Regex("SEARCHING\\.*"), "")
            .replace(Regex("BUS INIT:\\s*\\.*\\s*OK"), "").replace(Regex("\\s+"), "") }
        .filter { it.length % 2 == 0 && it.matches(Regex("[0-9A-F]+")) }
        .map { s -> s.chunked(2).map { it.toInt(16) } }
    fun payload(raw: String, pid: Int, size: Int): List<Int>? {
        val options = hexLines(raw).filter { it.size >= size + 2 && it[0] == 0x41 && it[1] == pid }
            .map { it.subList(2, size + 2) }.distinct()
        require(options.size <= 1) { "Respostas diferentes de mais de uma central; seleção não é automática." }
        return options.firstOrNull()
    }
    fun supported(raw: String, base: Int = 0): Set<Int> {
        require(base in listOf(0, 0x20, 0x40))
        val p = payload(raw, base, 4) ?: throw IllegalArgumentException("Resposta inválida a 01%02X: %s".format(base, raw.trim()))
        val mask = p.fold(0L) { a, b -> (a shl 8) or b.toLong() }
        return (1..32).filter { (mask and (1L shl (32 - it))) != 0L }.map { base + it }.toSet()
    }
    fun decode(pid: Int, raw: String): Reading {
        val sensor = sensors.firstOrNull { it.pid == pid } ?: return Reading(null, "pid_nao_implementado")
        if (pid == ADAPTER_VOLTAGE) {
            val values = raw.split(Regex("[\\r\\n>]+"))
                .mapNotNull { Regex("^\\s*(\\d{1,2}(?:\\.\\d+)?)\\s*V\\s*$", RegexOption.IGNORE_CASE).matchEntire(it)?.groupValues?.get(1)?.toDoubleOrNull() }
                .filter { it.isFinite() && it in 0.0..60.0 }.distinct()
            return if (values.size == 1) Reading(values.single(), "ok") else Reading(null, if (values.size > 1) "respostas_multiplas" else "resposta_invalida")
        }
        val p = try { payload(raw, pid, sensor.bytes) } catch (_: IllegalArgumentException) { return Reading(null, "respostas_multiplas") }
        if (p == null) return Reading(null, if (raw.uppercase().contains("NO DATA")) "sem_dados" else "resposta_invalida")
        fun word() = p[0] * 256 + p[1]
        val value = when (pid) {
            0x01 -> (p[0] and 0x7F).toDouble()
            0x0C -> word() / 4.0
            0x05, 0x0F, 0x46, 0x5C -> p[0] - 40.0
            0x04, 0x11, 0x2C, 0x2E, 0x2F, 0x45, 0x4C, 0x52 -> p[0] * 100.0 / 255
            0x06, 0x07, 0x2D -> (p[0] - 128) * 100.0 / 128
            0x0A -> p[0] * 3.0
            0x0E -> p[0] / 2.0 - 64
            0x10 -> word() / 100.0
            0x14, 0x15 -> p[0] / 200.0
            0x1F, 0x21, 0x31, 0x4D, 0x4E -> word().toDouble()
            0x24, 0x34, 0x44 -> word() / 32768.0
            0x32 -> (if (word() >= 32768) word() - 65536 else word()) / 4.0
            0x3C, 0x3E -> word() / 10.0 - 40
            0x42 -> word() / 1000.0
            0x43 -> word() * 100.0 / 255
            0x5E -> word() / 20.0
            else -> p[0].toDouble()
        }
        val text = when (pid) {
            0x01 -> "MIL ${if (p[0] and 0x80 != 0) "acesa" else "apagada"} · ${p[0] and 0x7F} DTC"
            0x03 -> when (p[0]) {
                0 -> "Não informado"; 1 -> "Malha aberta · aquecimento"; 2 -> "Malha fechada"
                4 -> "Malha aberta · carga/desaceleração"; 8 -> "Malha aberta · falha"
                16 -> "Malha fechada · falha na realimentação"; else -> "Estado 0x%02X".format(p[0])
            }
            else -> null
        }
        val details = when (pid) {
            0x01 -> mapOf("mil" to (p[0] and 0x80 != 0), "dtcCount" to (p[0] and 0x7F))
            0x14, 0x15 -> mapOf("trimPercent" to if (p[1] == 0xFF) null else (p[1] - 128) * 100.0 / 128)
            else -> emptyMap()
        }
        return Reading(value, "ok", text, details)
    }
    data class DtcResult(val status: String, val codes: List<String>) {
        fun asMap(): Map<String, Any> = mapOf("status" to status, "codes" to codes)
    }
    fun decodeDtcs(raw: String, mode: Int): DtcResult {
        require(mode in listOf(3, 7))
        val lines = hexLines(raw).filter { it.firstOrNull() == 0x40 + mode }
        if (lines.isEmpty()) return DtcResult(if (raw.uppercase().contains("NO DATA")) "sem_dados" else "resposta_invalida", emptyList())
        // Neste transporte ATH0/ISO, cada linha deve conter pares completos de DTC.
        if (lines.any { (it.size - 1) % 2 != 0 || it.size < 3 }) return DtcResult("resposta_invalida", emptyList())
        val codes = lines.flatMap { it.drop(1).chunked(2) }.filter { it[0] != 0 || it[1] != 0 }.map {
            "%c%01X%01X%02X".format("PCBU"[(it[0] shr 6) and 3], (it[0] shr 4) and 3, it[0] and 15, it[1])
        }.distinct().sorted()
        return DtcResult("ok", codes)
    }
    fun csvCell(value: Any?): String = "\"" + (value?.toString() ?: "").replace("\r", "\\r").replace("\n", "\\n").replace("\"", "\"\"") + "\""
    const val csvHeader = "sessao;pedido_utc;resposta_utc;decorrido_ms;pid;sensor;valor;unidade;estado;duracao_ms;resposta_bruta;origem\r\n"
}

/** Distribui consultas complementares sem colocar o catálogo inteiro em cada ciclo. */
class SupplementalScheduler {
    private var cursor = 0
    private val lastRead = mutableMapOf<Int, Long>()
    fun select(available: Set<Int>, primary: List<Int>, now: Long, profile: String): List<Int> {
        val budget = when (profile) { "essential" -> 0; "complete" -> 2; else -> 1 }
        val extras = ObdProtocol.sensors.filter { it.pid in available && it.pid !in primary }
        if (extras.isEmpty() || budget == 0) return emptyList()
        val result = mutableListOf<Int>()
        var scanned = 0
        while (scanned < extras.size && result.size < budget) {
            val sensor = extras[cursor % extras.size]; cursor = (cursor + 1) % extras.size; scanned++
            val previous = lastRead[sensor.pid]
            if (previous == null || now - previous >= sensor.periodMs) result.add(sensor.pid)
        }
        return result
    }
    fun observed(pid: Int, now: Long) { lastRead[pid] = now }
}
