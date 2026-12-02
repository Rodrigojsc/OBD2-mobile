package br.com.autosense.autosense_mobile

import java.io.File
import java.util.TimeZone

/** Exercita o gerador real, sem executar APIs Android. As prévias são fictícias. */
fun main(args: Array<String>) {
    var passed = 0
    fun scenario(name: String, body: () -> Unit) { body(); passed++; println("OK " + name) }
    val basic = mapOf<String, Any?>("id" to "autosense_report_test", "config" to mapOf("vehicle" to "DEMONSTRAÇÃO · Dados fictícios"))
    val travel = basic + mapOf("status" to "finished", "elapsedMs" to 900000L,
        "distanceKm" to 9.4, "liters" to 0.92, "averageKmL" to 10.22, "fuelCoverage" to .94,
        "distanceCoveredKm" to 9.12, "litersCovered" to .893, "validRows" to 4500, "invalidRows" to 6,
        "estimated" to true, "fuelSources" to listOf("Estimativa por MAF"), "referenceSessions" to 3,
        "comparisonMs" to 450000L, "protocolName" to "ISO 9141-2",
        "startedUtc" to "2026-11-06T21:00:00.000Z", "finishedUtc" to "2026-11-06T21:15:00.000Z")
    val event = mapOf("name" to "Temperatura", "startMs" to 180000L, "detectedAtMs" to 240000L,
        "endMs" to 270000L, "windows" to 3,
        "peak" to mapOf("score" to 8.0, "value" to 112.0, "center" to 92.0, "unit" to "°C"))
    scenario("DTC não consultado e sem dados não são ausência de códigos") {
        check(TripReport.build(basic).contains("Não consultados"))
        val h=TripReport.build(basic+mapOf("diagnostics" to mapOf("stored" to mapOf("status" to "sem_dados","codes" to emptyList<String>()))))
        check(h.contains("Sem resposta válida nesta consulta"));check(!h.contains("Nenhum código informado pela ECU"))
    }
    scenario("Código e origem aparecem nos detalhes do relatório") {
        val h=TripReport.build(basic+mapOf("diagnostics" to mapOf("stored" to mapOf("status" to "ok","codes" to listOf("P0300"))),
            "sensors" to listOf(mapOf("pid" to "ATRV","name" to "Tensão OBD","unit" to "V","value" to 13.8,"status" to "ok","supported" to true,"source" to "ELM327"))))
        check(h.contains("P0300") && h.contains("ATRV") && h.contains("ELM327"))
    }
    scenario("Dados do veículo e dos eventos são escapados") {
        val hostile = "<script>alert(1)</script> & \"teste\""
        val html = TripReport.build(travel + mapOf("config" to mapOf("vehicle" to hostile), "alerts" to listOf(event + mapOf("name" to hostile))))
        check(!html.contains("<script", ignoreCase = true))
        check(html.contains("&lt;script&gt;")); check(html.contains("&quot;teste&quot;"))
    }
    scenario("Sem combustível, não inventa média ou litros") {
        val html = TripReport.build(basic)
        check(html.contains("Consumo indisponível")); check(!html.contains("Consumo informado pela central"))
        check(!html.contains("<strong>0,00"))
    }
    scenario("Zero medido permanece diferente de leitura ausente") {
        val html = TripReport.build(travel + mapOf("distanceKm" to 0.0, "averageKmL" to 0.0, "liters" to 0.0))
        check(html.contains("<strong>0,00<small>km</small>")); check(html.contains("<strong>0,000<small>L</small>"))
    }
    scenario("A origem distingue estimativa de taxa direta") {
        val direct = TripReport.build(travel + mapOf("estimated" to false, "fuelSources" to listOf("Taxa informada pela central")))
        check(direct.contains("Consumo informado pela central")); check(!direct.contains("Consumo estimado"))
        val estimate = TripReport.build(travel)
        check(estimate.contains("Consumo estimado")); check(estimate.contains("Estimativa por MAF"))
    }
    scenario("MAP não aparece como medição direta com marcador ausente") {
        val html = TripReport.build(travel + mapOf("estimated" to false, "fuelSources" to listOf("Estimativa por MAP")))
        check(html.contains("Consumo estimado")); check(!html.contains("Consumo informado pela central"))
    }
    scenario("Referência insuficiente não recebe conclusão de ausência de desvio") {
        val html = TripReport.build(travel + mapOf("referenceSessions" to 1, "comparisonMs" to 0L))
        check(html.contains("Referência em formação")); check(html.contains("1 de 3 viagens"))
        check(!html.contains("Sem desvios nos trechos avaliados"))
    }
    scenario("Falta de contexto equivalente fica visível") {
        val html = TripReport.build(travel + mapOf("referenceSessions" to 3, "comparisonMs" to 0L))
        check(html.contains("Sem comparação suficiente")); check(!html.contains("Sem desvios nos trechos avaliados"))
    }
    scenario("Comparação parcial declara a cobertura") {
        val html = TripReport.build(travel)
        check(html.contains("Sem desvios nos trechos avaliados")); check(html.contains("50,0% do tempo"))
        check(html.contains("Cobertura parcial: 94,0%"))
    }
    scenario("Início e confirmação de persistência continuam distintos") {
        val html = TripReport.build(travel + mapOf("alerts" to listOf(event)))
        check(html.contains("1 desvio persistente"))
        check(html.contains("Observado aos <b>03:00</b>")); check(html.contains("Confirmado aos <b>04:00</b>"))
        check(html.contains("112,00 °C")); check(html.contains("92,00 °C"))
    }
    scenario("Interrupção fica visível no cabeçalho") {
        val html = TripReport.build(travel + mapOf("status" to "interrupted"))
        check(html.contains("trip-state interrupted")); check(html.contains("Viagem interrompida"))
    }
    scenario("Valores não finitos e cobertura inválida não viram resultados") {
        val html = TripReport.build(travel + mapOf("averageKmL" to Double.NaN, "liters" to Double.POSITIVE_INFINITY, "fuelCoverage" to 4.0))
        check(!html.contains("NaN")); check(!html.contains("Infinity")); check(!html.contains("400,0%"))
    }
    scenario("Datas UTC usam o fuso do aparelho") {
        val before = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))
            val html = TripReport.build(travel)
            check(html.contains("06/11/2026 18:00")); check(html.contains("06/11/2026 18:15"))
        } finally { TimeZone.setDefault(before) }
    }
    scenario("Detalhes e leituras ficam disponíveis sem scripts") {
        val window = mapOf("startMs" to 0L, "endMs" to 30000L, "state" to "parado", "status" to "sem_desvio",
            "reason" to "Texto <b> não executável", "features" to mapOf("temp" to 91.0, "rpm" to 850.0))
        val html = TripReport.build(travel + mapOf("windows" to listOf(window)))
        check(html.contains("<details class=\"technical\">")); check(!html.contains("<details class=\"technical\" open"))
        check(html.contains("00:00–00:30")); check(html.contains("Texto &lt;b&gt;"))
        check(html.contains("duas janelas consecutivas"))
        check(!html.contains("<script", ignoreCase = true))
    }
    scenario("Sem leituras, a análise não parece concluída") {
        val html = TripReport.build(basic + mapOf("validRows" to 0, "invalidRows" to 10))
        check(html.contains("Sem dados para avaliar")); check(!html.contains("Sem desvios nos trechos avaliados"))
    }
    scenario("Referência ausente não é inventada como zero viagens") {
        val html = TripReport.build((travel - "referenceSessions") + mapOf("comparisonMs" to 0L))
        check(html.contains("Sem comparação suficiente")); check(!html.contains("0 de 3 viagens"))
    }
    scenario("Aquecimento não é tratado como análise concluída") {
        val html = TripReport.build(travel + mapOf("comparisonMs" to 0L, "thermalReady" to false))
        check(html.contains("Coleta em aquecimento")); check(!html.contains("Sem desvios nos trechos avaliados"))
    }
    if (args.isNotEmpty()) {
        val out = File(args[0]).apply { mkdirs() }
        File(out, "previa_relatorio.html").writeText(TripReport.build(travel + mapOf("alerts" to listOf(event))), Charsets.UTF_8)
        File(out, "previa_sem_referencia.html").writeText(TripReport.build(travel + mapOf("referenceSessions" to 1, "comparisonMs" to 0L)), Charsets.UTF_8)
        File(out, "previa_sem_combustivel.html").writeText(TripReport.build(basic + mapOf("status" to "finished")), Charsets.UTF_8)
        File(out, "previa_sem_desvios.html").writeText(TripReport.build(travel), Charsets.UTF_8)
    }
    println("PASSED " + passed + " report tests")
}
