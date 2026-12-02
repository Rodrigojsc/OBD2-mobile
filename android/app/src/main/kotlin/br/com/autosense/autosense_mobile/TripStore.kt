package br.com.autosense.autosense_mobile

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal fun utcAt(millis: Long = System.currentTimeMillis()): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
    timeZone = TimeZone.getTimeZone("UTC")
}.format(Date(millis))

internal fun jsonValue(value: Any?): Any? = when (value) {
    null, JSONObject.NULL -> null
    is JSONObject -> value.keys().asSequence().associateWith { jsonValue(value.opt(it)) }
    is JSONArray -> (0 until value.length()).map { jsonValue(value.opt(it)) }
    else -> value
}
@Suppress("UNCHECKED_CAST")
internal fun readObject(file: File): Map<String, Any?> = jsonValue(JSONObject(file.readText(Charsets.UTF_8))) as Map<String, Any?>

private fun storedVehicleName(trip: Map<String, Any?>): String? =
    ((trip["config"] as? Map<*, *>)?.get("vehicle") as? String)?.let(::vehicleDisplayName)

class TripStore(private val context: Context) {
    private val prefs get() = context.getSharedPreferences("autosense_v3", Context.MODE_PRIVATE)
    fun recordsDir(): File = File(context.filesDir, "coletas").apply { mkdirs() }
    private fun summariesDir(): File = File(context.filesDir, "resumos").apply { mkdirs() }
    fun config(): VehicleConfig = try {
        val raw = prefs.getString("vehicle", null)
        if (raw == null) VehicleConfig() else {
            @Suppress("UNCHECKED_CAST") val m = jsonValue(JSONObject(raw)) as Map<String, Any?>
            VehicleConfig.fromMap(m)
        }
    } catch (_: Exception) { VehicleConfig() }
    fun saveConfig(config: VehicleConfig) {
        config.validate()
        if (!prefs.edit().putString("vehicle", JSONObject(config.asMap()).toString()).commit()) throw IOException("Não foi possível salvar a configuração.")
    }
    private fun safeId(id: String): String {
        require(id.matches(Regex("autosense_[A-Za-z0-9_]+"))) { "Identificador de viagem inválido." }; return id
    }
    fun csv(id: String): File = File(recordsDir(), safeId(id) + ".csv")
    fun summary(id: String): File = File(summariesDir(), safeId(id) + ".json")
    @Synchronized fun save(id: String, data: Map<String, Any?>) {
        val target = summary(id); val temporary = File(target.parentFile, target.name + ".tmp")
        temporary.writeText(JSONObject(data).toString(), Charsets.UTF_8)
        if (!temporary.renameTo(target)) throw IOException("Falha ao preservar o resumo da viagem.")
    }
    fun get(id: String): Map<String, Any?> = readObject(summary(id))
    fun history(activeId: String?): List<Map<String, Any?>> = recordsDir().listFiles().orEmpty()
        .filter { it.isFile && it.extension == "csv" && it.nameWithoutExtension.matches(Regex("autosense_[A-Za-z0-9_]+")) }
        .sortedByDescending { it.lastModified() }.map { file ->
            val id = file.nameWithoutExtension
            val m = try { get(id) } catch (_: Exception) { emptyMap() }
            val status = if (m["status"] == "running" && activeId != id) "interrupted" else m["status"] ?: "legacy"
            mapOf("id" to id, "name" to file.name, "bytes" to file.length(), "startedUtc" to m["startedUtc"],
                "status" to status, "elapsedMs" to m["elapsedMs"], "distanceKm" to m["distanceKm"], "liters" to m["liters"],
                "averageKmL" to m["averageKmL"], "estimated" to m["estimated"], "alerts" to (m["alerts"] as? List<*>)?.size,
                "approvedReference" to (m["approvedReference"] == true), "eligibleWindows" to m["eligibleWindows"],
                "vehicle" to storedVehicleName(m))
        }
    @Synchronized fun approve(id: String, approved: Boolean, vehicle: String) {
        val data = get(id).toMutableMap()
        require(data["status"] == "finished") { "Use uma viagem encerrada normalmente para compor a referência." }
        require(storedVehicleName(data) == vehicle) { "Esta viagem pertence a outro veículo." }
        require((data["eligibleWindows"] as? Number)?.toInt()?.let { it > 0 } == true) { "A viagem não tem janelas aquecidas e estáveis suficientes." }
        data["approvedReference"] = approved; save(id, data)
    }
    fun reference(vehicle: String): List<ReferenceWindow> {
        val out = mutableListOf<ReferenceWindow>()
        for (file in summariesDir().listFiles().orEmpty().filter { it.extension == "json" }) {
            val m = try { readObject(file) } catch (_: Exception) { continue }
            if (m["approvedReference"] != true || m["status"] != "finished" || storedVehicleName(m) != vehicle) continue
            val id = m["id"] as? String ?: continue
            val rows = (m["windows"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
                .filter { it["valid"] == true && it["hot"] == true }.takeLast(240)
            for (w in rows) {
                val raw = w["features"] as? Map<*, *> ?: continue
                val features = raw.entries.mapNotNull { (k,v) -> if (k is String && v is Number && v.toDouble().isFinite()) k to v.toDouble() else null }.toMap()
                if (features.keys.containsAll(listOf("temp", "tempSlope", "rpm", "rpmIqr", "speed", "load", "throttle", "throttleIqr")))
                    out.add(ReferenceWindow(id, w["state"] as? String ?: "", w["ac"] as? String ?: "unknown", features))
            }
        }
        return out
    }
    fun export(id: String, kind: String, activeId: String?): File {
        require(id != activeId) { "Encerre a viagem para exportar seu resumo completo." }
        if (kind == "csv") return csv(id).also { require(it.isFile) { "Coleta não encontrada." } }
        require(kind == "html") { "Formato de exportação inválido." }
        val data = get(id).toMutableMap()
        if (data["status"] == "running") data["status"] = "interrupted"
        val report = File(context.cacheDir, safeId(id) + ".html")
        report.writeText(TripReport.build(data), Charsets.UTF_8)
        return report
    }
}

object TripReport {
    private val locale = Locale("pt", "BR")
    private fun esc(value: Any?): String = (value?.toString() ?: "—")
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")
    private fun finite(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }
    private fun positive(value: Any?): Double? = finite(value)?.takeIf { it >= 0 }
    private fun number(value: Any?, decimals: Int = 2): String = finite(value)?.let {
        String.format(locale, "%.${decimals}f", it)
    } ?: "—"
    private fun percent(value: Any?): String = finite(value)?.takeIf { it in 0.0..1.0 }?.let {
        number(it * 100, 1) + "%"
    } ?: "—"
    private fun count(value: Any?): String = positive(value)?.let { number(it, 0) } ?: "—"
    private fun duration(value: Any?): String {
        val seconds = positive(value)?.div(1000)?.toLong() ?: return "—"
        val hours = seconds / 3600
        return if (hours > 0) "${hours} h ${seconds / 60 % 60} min"
            else "${seconds / 60} min ${seconds % 60} s"
    }
    private fun clock(value: Any?): String {
        val seconds = positive(value)?.div(1000)?.toLong() ?: return "—"
        return if (seconds >= 3600) String.format(locale, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
            else String.format(locale, "%02d:%02d", seconds / 60, seconds % 60)
    }
    private fun date(value: Any?): String {
        val raw = value as? String ?: return "—"
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
            val parser = SimpleDateFormat(pattern, Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val position = java.text.ParsePosition(0)
            val parsed = parser.parse(raw, position)
            if (parsed != null && position.index == raw.length) {
                return SimpleDateFormat("dd/MM/yyyy HH:mm", locale).format(parsed)
            }
        }
        return esc(raw)
    }
    private fun row(label: String, value: String): String = "<tr><th scope=\"row\">${esc(label)}</th><td>$value</td></tr>"
    private fun metric(label: String, value: String, unit: String = ""): String =
        "<div class=\"metric\"><span>${esc(label)}</span><strong>$value${if (unit.isEmpty()) "" else "<small>${esc(unit)}</small>"}</strong></div>"
    private fun mapped(value: Any?, labels: Map<String, String>): String = labels[value?.toString()] ?: (value?.toString() ?: "—")

    fun build(m: Map<String, Any?>): String {
        val config = m["config"] as? Map<*, *> ?: emptyMap<Any, Any>()
        val alerts = (m["alerts"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
        val windows = (m["windows"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
        val sources = (m["fuelSources"] as? List<*>)?.mapNotNull { it as? String }?.filter { it.isNotBlank() }.orEmpty().distinct()
        val estimated = m["estimated"] == true || sources.any { it.contains("Estimativa", ignoreCase = true) }
        val hasFuel = sources.isNotEmpty() || positive(m["liters"]) != null || positive(m["averageKmL"]) != null
        val fuelLabel = when {
            !hasFuel -> "Consumo indisponível"
            estimated -> "Consumo estimado"
            sources.isEmpty() -> "Origem do consumo não registrada"
            else -> "Consumo informado pela central"
        }
        val fuelDescription = when {
            !hasFuel -> "Sem leitura de combustível nesta viagem."
            estimated -> "${esc(sources.joinToString(" · "))}. Requer calibração por abastecimentos."
            sources.isNotEmpty() -> esc(sources.joinToString(" · "))
            else -> "Confira a origem da medição nos dados da coleta."
        }
        val elapsed = positive(m["elapsedMs"])
        val compared = positive(m["comparisonMs"])
        val analysisCoverage = if (elapsed != null && elapsed > 0 && compared != null && compared <= elapsed) compared / elapsed else null
        val references = positive(m["referenceSessions"])
        val valid = positive(m["validRows"])
        val invalid = positive(m["invalidRows"])
        val validShare = if (valid != null && invalid != null && valid + invalid > 0) valid / (valid + invalid) else null
        val interrupted = m["status"] in listOf("interrupted", "error", "failed")
        val tripState = mapped(m["status"], mapOf("finished" to "Viagem encerrada", "running" to "Viagem em andamento",
            "interrupted" to "Viagem interrompida", "legacy" to "Coleta anterior", "error" to "Coleta interrompida", "failed" to "Coleta interrompida"))
        val analysisTitle: String
        val analysisNote: String
        val tone: String
        when {
            alerts.isNotEmpty() -> {
                analysisTitle = "${alerts.size} ${if (alerts.size == 1) "desvio persistente" else "desvios persistentes"}"
                analysisNote = "Eventos registrados nos trechos comparados com a referência."
                tone = "attention"
            }
            compared != null && compared > 0 -> {
                analysisTitle = "Sem desvios nos trechos avaliados"
                analysisNote = "A comparação cobre ${percent(analysisCoverage)} do tempo da viagem."
                tone = "evaluated"
            }
            valid == 0.0 || (windows.isEmpty() && valid == null) -> {
                analysisTitle = "Sem dados para avaliar"
                analysisNote = "A coleta não contém uma análise concluída."
                tone = "pending"
            }
            m["thermalReady"] == false -> {
                analysisTitle = "Coleta em aquecimento"
                analysisNote = "A estabilidade térmica necessária para a comparação ainda não foi atingida."
                tone = "pending"
            }
            references != null && references < 3 -> {
                analysisTitle = "Referência em formação"
                analysisNote = "${count(references)} de 3 viagens verificadas para iniciar a comparação."
                tone = "pending"
            }
            else -> {
                analysisTitle = "Sem comparação suficiente"
                analysisNote = "Os trechos disponíveis não tiveram referência equivalente para avaliação."
                tone = "pending"
            }
        }
        val summary = metric("Distância", number(positive(m["distanceKm"])), "km") +
            metric("Duração", duration(m["elapsedMs"])) +
            metric("Consumo médio", number(if (hasFuel) positive(m["averageKmL"]) else null), "km/L") +
            metric("Combustível", number(if (hasFuel) positive(m["liters"]) else null, 3), "L")
        val alertHtml = alerts.mapIndexed { index, event ->
            val peak = event["peak"] as? Map<*, *> ?: emptyMap<Any, Any>()
            val unit = esc(peak["unit"] ?: "")
            val times = "Observado aos <b>${clock(event["startMs"])}</b> · Confirmado aos <b>${clock(event["detectedAtMs"])}</b>"
            """<article class="event"><div class="event-head"><h3>${esc(event["name"] ?: "Desvio ${index + 1}")}</h3><span>Evento ${index + 1}</span></div>
                <div class="event-values"><p>Valor observado<strong>${number(peak["value"])} $unit</strong></p><p>Referência comparável<strong>${number(peak["center"])} $unit</strong></p></div><p class="event-time">$times</p></article>"""
        }.joinToString("")
        val quality = """<div class="quality-grid"><p><span>Leituras válidas</span><b>${count(valid)} <small>(${percent(validShare)})</small></b></p>
            <p><span>Falhas de leitura</span><b>${count(invalid)}</b></p><p><span>Cobertura do consumo</span><b>${percent(m["fuelCoverage"])}</b></p>
            <p><span>Tempo analisado</span><b>${duration(m["comparisonMs"])}</b></p></div>"""
        val measurementRows = row("Origem do consumo", esc(sources.joinToString(" · ").ifEmpty { "Não registrada" })) +
            row("Distância usada na média", number(positive(m["distanceCoveredKm"])) + " km") +
            row("Combustível usado na média", number(positive(m["litersCovered"]), 3) + " L") +
            row("Viagens na referência", count(m["referenceSessions"])) +
            row("Protocolo", esc(m["protocolName"])) +
            row("Ar-condicionado", esc(mapped(config["ac"], mapOf("on" to "Ligado", "off" to "Desligado", "unknown" to "Não informado")))) +
            row("Cilindrada", number(positive(config["engineLiters"]), 1) + " L") +
            row("Etanol informado na gasolina", number(positive(config["ethanolPercent"]), 1) + "%") +
            row("Correção do consumo", number(positive(config["fuelCorrection"]))) +
            row("Eficiência volumétrica MAP", number(positive(config["volumetricEfficiency"]))) +
            row("Sessão", esc(m["id"]))
        val statusLabels = mapOf("qualidade" to "Dados insuficientes", "aquecendo" to "Aquecimento", "referencia" to "Sem referência comparável",
            "sem_desvio" to "Sem desvio", "observacao" to "Observação isolada", "alerta" to "Desvio persistente")
        val movementLabels = mapOf("parado" to "Parado", "movimento" to "Em movimento", "transicao" to "Transição")
        val windowRows = windows.joinToString("") { w ->
            val features = w["features"] as? Map<*, *> ?: emptyMap<Any, Any>()
            "<tr><td>${clock(w["startMs"])}–${clock(w["endMs"])}</td><td>${esc(mapped(w["state"], movementLabels))}</td>" +
                "<td>${number(features["temp"], 1)}</td><td>${number(features["rpm"], 0)}</td><td>${esc(mapped(w["status"], statusLabels))}</td><td>${esc(w["reason"] ?: "")}</td></tr>"
        }
        val scoreRows = alerts.joinToString("") { event ->
            val peak = event["peak"] as? Map<*, *> ?: emptyMap<Any, Any>()
            row(event["name"]?.toString() ?: "Desvio", "Escore ${number(peak["score"])} · fim ${clock(event["endMs"])} · ${count(event["windows"])} janelas")
        }
        val lowFuelCoverage = hasFuel && finite(m["fuelCoverage"])?.let { it in 0.0..0.949999 } == true
        val fuelDetail = if (lowFuelCoverage) "<span class=\"partial\">Cobertura parcial: ${percent(m["fuelCoverage"])}</span>" else ""
        val diagnostic = m["diagnostics"] as? Map<*, *> ?: emptyMap<Any, Any>()
        fun dtcText(key: String): String {
            val result = diagnostic[key] as? Map<*, *> ?: return "Não consultados"
            if (result["status"] != "ok") return "Sem resposta válida nesta consulta"
            val codes = (result["codes"] as? List<*>)?.filterIsInstance<String>().orEmpty()
            return if (codes.isEmpty()) "Nenhum código informado pela ECU" else esc(codes.joinToString(", "))
        }
        val sensorRows = (m["sensors"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
            .filter { it["supported"] == true }.joinToString("") { s ->
                val displayed = s["text"]?.let { esc(it) } ?: (number(s["value"]) + " " + esc(s["unit"] ?: ""))
                "<tr><td>${esc(s["name"])}</td><td>${esc(s["pid"])}</td><td>$displayed</td><td>${esc(s["source"] ?: "ECU")}</td><td>${esc(s["status"])}</td></tr>"
            }
        val additionalData = "<h3>Códigos genéricos da ECU</h3><table>" + row("Armazenados", dtcText("stored")) +
            row("Pendentes", dtcText("pending")) + row("Consulta", date(diagnostic["checkedUtc"])) + "</table>" +
            "<p>Códigos de emissões orientam investigação; a consulta não lê módulos ABS, airbag ou Climatronic.</p>" +
            if (sensorRows.isEmpty()) "" else "<h3>Últimas leituras disponíveis</h3><div class=\"scroll\"><table><thead><tr><th>Leitura</th><th>Comando</th><th>Último valor atual</th><th>Origem</th><th>Estado</th></tr></thead><tbody>$sensorRows</tbody></table></div>"
        return """<!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
            <title>AutoSense · Relatório da viagem</title><style>
            :root{color-scheme:light;--ink:#29171C;--muted:#6F5B60;--rubi:#A21E37;--line:#EADADF;--paper:#fff}
            *{box-sizing:border-box}body{margin:0;background:#F8F3F4;color:var(--ink);font:15px/1.5 Arial,sans-serif}
            .report{max-width:960px;margin:32px auto;padding:36px 42px;background:var(--paper);border:1px solid var(--line);border-radius:14px}
            .brand{font-size:22px;font-weight:700;letter-spacing:-.7px;color:var(--rubi)}.header-top,.event-head{display:flex;align-items:center;justify-content:space-between;gap:12px}
            .trip-state{font-size:12px;color:var(--muted);border:1px solid var(--line);padding:5px 10px;border-radius:20px}.trip-state.interrupted{color:#95531b;border-color:#dfbd93;background:#fff8ee}
            h1{font-size:30px;line-height:1.2;margin:17px 0 8px;letter-spacing:-.6px}h2{font-size:18px;margin:27px 0 13px}h3{font-size:16px;margin:0}.vehicle{margin:0;font-size:16px}.dates{font-size:12px;color:var(--muted);margin:5px 0 24px}
            .metrics{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));border-top:1px solid var(--line);border-bottom:1px solid var(--line);padding:20px 0;gap:14px}
            .metric span,.quality-grid span{display:block;color:var(--muted);font-size:12px;margin-bottom:7px}.metric strong{font-size:25px;font-weight:600;line-height:1.2;font-variant-numeric:tabular-nums}.metric small{font-size:12px;font-weight:400;margin-left:5px}.metric:nth-child(2) strong{font-size:21px}
            .fuel{display:flex;align-items:flex-start;justify-content:space-between;gap:12px;margin:15px 0 25px}.fuel p{margin:0}.fuel b{font-size:13px}.fuel small{display:block;font-size:12px;color:var(--muted);margin-top:3px}.partial{font-size:11px;white-space:nowrap;color:#8a551f;margin-top:2px}
            .analysis{padding-top:20px;border-top:1px solid var(--line)}.analysis-label{color:var(--muted);text-transform:uppercase;letter-spacing:.8px;font-size:10px;margin:0 0 7px}.analysis h2{font-size:21px;margin:0 0 5px}.analysis p{margin:0;font-size:13px;color:var(--muted)}.analysis.attention h2{color:#995518}.analysis.evaluated h2{color:var(--rubi)}
            .events{margin-top:17px}.event{padding:16px 18px;margin-bottom:12px;border:1px solid #e9d4b8;border-radius:9px;background:#fffcf7}.event-head>span{font-size:10px;color:var(--muted)}.event-values{display:flex;gap:38px;margin:14px 0 9px}.event-values p{margin:0;color:var(--muted);font-size:11px}.event-values strong{display:block;color:var(--ink);font-size:20px;font-weight:600;margin-top:4px}.event-time{font-size:11px!important;margin:0!important}
            .quality-grid{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:14px;padding-bottom:18px}.quality-grid p{margin:0}.quality-grid b{font-size:16px;font-weight:600}.quality-grid small{font-weight:400;font-size:11px;color:var(--muted)}
            .technical{border-top:1px solid var(--line);padding-top:16px;margin-top:6px}.technical summary{cursor:pointer;color:var(--rubi);font-weight:600;font-size:13px}.technical-body{padding-top:14px;font-size:12px;color:var(--muted)}.technical-body h3{margin:20px 0 9px;color:var(--ink);font-size:14px}.technical-body p{margin:10px 0}.technical:not([open])>.technical-body{display:none}
            table{border-collapse:collapse;width:100%;font-size:11px}th,td{text-align:left;padding:8px 9px;border-bottom:1px solid var(--line);vertical-align:top}th{font-weight:600;color:var(--ink)}thead th{background:#FBF4F6}.scroll{overflow:auto}.window-table{min-width:650px}.parameters th{width:40%}a{color:var(--rubi)}
            footer{margin-top:23px;padding-top:13px;border-top:1px solid var(--line);font-size:10px;color:var(--muted)}
            @media(max-width:650px){body{background:#fff}.report{margin:0;padding:24px 20px;border:0;border-radius:0}.metrics,.quality-grid{grid-template-columns:repeat(2,minmax(0,1fr));row-gap:22px}.metric strong{font-size:24px}.fuel{display:block}.partial{display:block;margin-top:8px}h1{font-size:27px}.event-values{gap:25px}.event-values strong{font-size:18px}}
            @media print{@page{size:A4;margin:15mm}body{background:#fff;font-size:12px}.report{max-width:none;margin:0;padding:0;border:0;border-radius:0}.metrics{grid-template-columns:repeat(4,minmax(0,1fr));padding:17px 0}.quality-grid{grid-template-columns:repeat(4,minmax(0,1fr))}.technical:not([open]){display:none}.technical[open]{break-before:page}.event,.quality-grid,tr{break-inside:avoid}.analysis,.events{break-inside:auto}h2,h3{break-after:avoid}.scroll{overflow:visible}.window-table{min-width:0}a{color:inherit;text-decoration:none}footer{font-size:9px}}
            </style></head><body><main class="report"><header><div class="header-top"><span class="brand">AutoSense</span><span class="trip-state${if (interrupted) " interrupted" else ""}">${esc(tripState)}</span></div>
            <h1>Relatório da viagem</h1><p class="vehicle">${esc(storedVehicleName(m))}</p><p class="dates">Início: ${date(m["startedUtc"])} · Fim: ${date(m["finishedUtc"])} · Horário do celular</p></header>
            <section aria-label="Resumo da viagem" class="metrics">$summary</section>
            <div class="fuel"><p><b>${esc(fuelLabel)}</b><small>$fuelDescription</small></p>$fuelDetail</div>
            <section class="analysis $tone"><p class="analysis-label">Análise de desvios</p><h2>${esc(analysisTitle)}</h2><p>${esc(analysisNote)}</p></section>
            ${if (alerts.isNotEmpty()) "<section class=\"events\" aria-label=\"Eventos de desvio\">$alertHtml</section>" else ""}
            <section><h2>Qualidade dos dados</h2>$quality</section>
            <details class="technical"><summary>Detalhes técnicos</summary><div class="technical-body"><h3>Medição e configuração</h3><table class="parameters">$measurementRows</table>
            <p>A média usa distância e combustível dos mesmos intervalos. Cobertura é a fração do tempo com ambas as leituras; lacunas acima de 8 s não são extrapoladas. A distância vem da velocidade da central.</p>
            ${if (estimated) "<p>MAF/MAP usam hipóteses de mistura e propriedades aproximadas do combustível. Não identificam corte de injeção em desaceleração. A eficiência volumétrica usada no MAP não foi medida no veículo.</p>" else ""}
            <h3>Método de análise</h3><p>O app compara cada indicador com a mediana dos trechos de referência. O desvio absoluto mediano (MAD) entra no cálculo do escore. O alerta aparece quando o mesmo indicador supera o escore 4 em duas janelas consecutivas.</p>
            <p>A referência exige três viagens verificadas. Para cada indicador, o app procura pelo menos 12 janelas comparáveis de duas ou mais viagens. Cada janela dura 30 s e precisa de cinco leituras por sensor, cobrindo pelo menos 20 s, com até 8 s entre leituras.</p>
            <p>A comparação começa após 120 s de estabilidade térmica, com mediana de pelo menos 80 °C, variação de até 5 °C e tendência de até 1 °C/min em módulo. Esses limites definem quando o app começa a comparar as leituras.</p>
            ${if (alerts.isNotEmpty()) "<table>$scoreRows</table>" else ""}
            <h3>Leituras por período</h3>${if (windows.isEmpty()) "<p>Sem períodos registrados.</p>" else "<div class=\"scroll\"><table class=\"window-table\"><thead><tr><th>Período</th><th>Movimento</th><th>Temperatura °C</th><th>Rotação rpm</th><th>Resultado</th><th>Detalhe</th></tr></thead><tbody>$windowRows</tbody></table></div>"}
            $additionalData
            <p>Fontes: <a href="https://support.obdlink.com/support/solutions/articles/43000682239-edit-your-vehicle-settings">OBDLink: consumo</a> · <a href="https://www.csselectronics.com/pages/obd2-pid-table-on-board-diagnostics-j1979">PIDs OBD2</a> · <a href="https://www.itl.nist.gov/div898/handbook/eda/section3/eda35h.htm">NIST: desvios robustos</a>.</p>
            </div></details><footer>Desvios indicam mudanças de comportamento e exigem verificação. Ausência de alerta não comprova a condição mecânica.</footer></main></body></html>"""
    }
}
