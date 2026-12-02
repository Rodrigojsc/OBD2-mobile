package br.com.autosense.autosense_mobile

import java.io.File
import java.time.Instant
import kotlin.math.abs

private var checks = 0
private fun test(name: String, body: () -> Unit) { body(); checks++; println("OK $name") }
private fun near(actual: Double?, expected: Double, tolerance: Double = 1e-8) { check(actual != null && abs(actual - expected) < tolerance) { "$actual != $expected" } }
private fun rejected(body: () -> Unit) { var rejected = false; try { body() } catch (_: IllegalArgumentException) { rejected = true }; check(rejected) }
private val config = VehicleConfig(fuelConfigured = true)
private fun baseline(): List<ReferenceWindow> = (1..3).flatMap { session -> (1..8).map {
    ReferenceWindow("ref_$session", "parado", "unknown", mapOf("temp" to 92.0, "tempSlope" to 0.0, "rpm" to 840.0,
        "rpmIqr" to 0.0, "speed" to 0.0, "load" to 5.0, "throttle" to 3.0, "throttleIqr" to 0.0))
} }
private fun feed(core: TelemetryCore, until: Long = 300000, temp: (Long) -> Double = { 92.0 }, skip: (Long, Int) -> Boolean = { _, _ -> false }) {
    for (t in 0L..until step 3000L) {
        for ((pid, value) in listOf(0x0C to 840.0, 0x0D to 0.0, 0x05 to temp(t), 0x04 to 5.0, 0x11 to 3.0))
            if (!skip(t,pid)) core.reading(pid, ObdProtocol.Reading(value, "ok"), t)
    }
}

fun main(args: Array<String>) {
    test("PID00 bitmap completo") { check(ObdProtocol.supported("4100FFFFFFFF\r").size == 32) }
    test("Página 0140 descobre 015E") { check(ObdProtocol.supported("414000000004", 0x40) == setOf(0x5E)) }
    test("PIDs conflitantes não escolhem central") { rejected { ObdProtocol.supported("4100FFFFFFFF\r410000000000") } }
    test("Sem dados não vira suporte") { rejected { ObdProtocol.supported("NO DATA") } }
    test("Cabeçalho inesperado não vira valor") { check(ObdProtocol.decode(0x0C, "7E804410C0D08").value == null) }
    test("RPM") { near(ObdProtocol.decode(0x0C, "410C0D08").value, 834.0) }
    test("Zero real de velocidade") { near(ObdProtocol.decode(0x0D, "410D00").value, 0.0) }
    test("Temperatura") { near(ObdProtocol.decode(0x05, "410580").value, 88.0) }
    test("MAF") { near(ObdProtocol.decode(0x10, "411000FA").value, 2.5) }
    test("MAP") { near(ObdProtocol.decode(0x0B, "410B1E").value, 30.0) }
    test("Temperatura de admissão") { near(ObdProtocol.decode(0x0F, "410F3C").value, 20.0) }
    test("Taxa de combustível") { near(ObdProtocol.decode(0x5E, "415E0078").value, 6.0) }
    test("Valores divergentes não viram sensor") { check(ObdProtocol.decode(0x0D, "410D00\r410D01").value == null) }
    test("CSV mantém aspas e quebras escapadas") { check(ObdProtocol.csvCell("a\"\r\nb") == "\"a\"\"\\r\\nb\"") }
    test("Protocolo padrão ISO 9141-2") { check(VehicleConfig().protocol == "3") }
    test("Nome padrão novo e compatibilidade com a configuração anterior") {
        check(VehicleConfig().vehicle == "Meu veículo")
        val antiga = mapOf("vehicle" to "Audi A3 2003 1.6 EA111", "protocol" to "6")
        val atual = VehicleConfig.fromMap(antiga)
        check(atual.vehicle == "Meu veículo" && atual.protocol == "6")
        check(VehicleConfig.fromMap(mapOf("vehicle" to "Carro da família")).vehicle == "Carro da família")
    }
    test("Sem configuração não presume combustível") { check(!VehicleConfig().fuelConfigured) }
    test("Configuração inválida é rejeitada") { rejected { config.copy(engineLiters = 0.0).validate() }; rejected { config.copy(fuelCorrection = Double.NaN).validate() } }
    test("Densidade da mistura por fração volumétrica") { near(config.fuelDensity, 754.7) }
    test("AFR ponderado por massa") { near(config.afr, (518 * 14.7 + 236.7 * 9) / 754.7) }
    test("MAF e correção são proporcionais") { near(FuelMath.fromMaf(5.0, config.copy(fuelCorrection = 1.2)), FuelMath.fromMaf(5.0, config) * 1.2) }
    test("MAP respeita cilindrada") { val a = FuelMath.airFromMap(30.0, 800.0, 26.85, config)!!; near(FuelMath.airFromMap(30.0, 800.0, 26.85, config.copy(engineLiters = 3.2)), a * 2) }
    test("MAP não divide por Kelvin inválido") { check(FuelMath.airFromMap(30.0, 800.0, -273.15, config) == null) }
    test("Escolha prioriza taxa direta") { check(FuelMath.method(setOf(0x5E,0x10,0x0B,0x0C,0x0F)) == FuelMethod.DIRECT) }
    test("Escolha MAF ou MAP segundo suporte") { check(FuelMath.method(setOf(0x10)) == FuelMethod.MAF); check(FuelMath.method(setOf(0x0B,0x0C,0x0F)) == FuelMethod.MAP); check(FuelMath.method(setOf(0x0B)) == null) }
    test("Razão dos totais, um minuto") {
        val t = TripIntegrator(); for (i in 0L..60000L step 3000L) { t.speed(Sample(i,60.0)); t.fuel(FuelPoint(i,6.0,FuelMethod.DIRECT)) }
        near(t.distanceKm,1.0); near(t.totalLiters,.1); near(t.average,10.0); check(t.commonMs == 60000L)
    }
    test("Sensores assíncronos cruzam apenas intervalo comum") {
        val t = TripIntegrator(); for (i in 0L..60000L step 3000L) { t.speed(Sample(i,60.0)); t.fuel(FuelPoint(i + 1000,6.0,FuelMethod.DIRECT)) }
        near(t.average,10.0); check(t.commonMs == 59000L); near(t.commonDistanceKm,59.0/60)
    }
    test("Falha na vazão não infla média") {
        val t=TripIntegrator(); for(i in 0L..60000L step 3000L) { t.speed(Sample(i,60.0)); if(i==30000L)t.breakFuel() else t.fuel(FuelPoint(i,6.0,FuelMethod.DIRECT)) }
        near(t.average,10.0); check(t.commonMs == 54000L)
    }
    test("Lacuna longa não é extrapolada") { val t=TripIntegrator();t.speed(Sample(0,60.0));t.speed(Sample(12000,60.0));near(t.distanceKm,0.0) }
    test("Troca de método quebra continuidade da vazão") { val t=TripIntegrator();t.fuel(FuelPoint(0,6.0,FuelMethod.DIRECT));t.fuel(FuelPoint(3000,12.0,FuelMethod.MAF));near(t.totalLiters,0.0) }
    test("Parado gasta combustível, média zero") {
        val t=TripIntegrator();for(i in 0L..60000L step 3000L){t.speed(Sample(i,0.0));t.fuel(FuelPoint(i,6.0,FuelMethod.DIRECT))};near(t.average,0.0);near(t.totalLiters,.1)
    }
    test("Zero litro não produz infinito") { val t=TripIntegrator();t.speed(Sample(0,60.0));t.fuel(FuelPoint(0,0.0,FuelMethod.DIRECT));t.speed(Sample(3000,60.0));t.fuel(FuelPoint(3000,0.0,FuelMethod.DIRECT));check(t.average==null) }
    test("Sem referência não certifica normalidade") { val c=TelemetryCore("test",config,ObdProtocol.basePids.toSet(),0);feed(c);check(c.windows.any{it.status=="referencia"});check(c.alerts.isEmpty()) }
    test("Janela admite a cadência mais lenta do protocolo") { val c=TelemetryCore("slow",config,ObdProtocol.basePids.toSet(),0);for(t in 0L..24000L step 6000L)for(p in ObdProtocol.basePids)c.reading(p,ObdProtocol.Reading(if(p==0x05)92.0 else 5.0,"ok"),t);c.advance(30000);check(c.windows.first().valid) }
    test("Polling MAP sequencial mantém cobertura dos cinco sensores básicos") {
        val available=(ObdProtocol.basePids+listOf(0x0B,0x0F)).toSet();val plan=ObdProtocol.pollPlan(available,FuelMethod.MAP)
        val c=TelemetryCore("slow_map",config,available,0);var t=0L
        while(t<90000){for(pid in plan){c.reading(pid,ObdProtocol.Reading(if(pid==0x05)92.0 else if(pid==0x0C)840.0 else 5.0,"ok"),t,FuelMethod.MAP);t+=550};t+=80}
        c.advance(90000);check(c.windows.take(3).all{it.valid});check(plan.size==plan.toSet().size)
    }
    test("Aquecimento não dispara alerta mecânico") { val c=TelemetryCore("test",config,ObdProtocol.basePids.toSet(),0,baseline());feed(c,210000,{62.0+it/10000.0});check(!c.thermalReady);check(c.alerts.isEmpty()) }
    test("Viagem estável com referência não gera desvio") { val c=TelemetryCore("test",config,ObdProtocol.basePids.toSet(),0,baseline());feed(c);check(c.windows.any{it.status=="sem_desvio"});check(c.alerts.isEmpty()) }
    test("Desvio depois de aquecido mantém fase e gera persistência") {
        val c=TelemetryCore("test",config,ObdProtocol.basePids.toSet(),0,baseline());feed(c,300000,{if(it>=180000)112.0 else 92.0})
        check(c.thermalReady);val e=c.alerts.first{it.key=="temp"};check(e.detectedAt==240000L);check(e.windows>=2)
    }
    test("Um desvio isolado não vira alerta") { val c=TelemetryCore("test",config,ObdProtocol.basePids.toSet(),0,baseline());feed(c,300000,{if(it in 180000L until 210000L)112.0 else 92.0});check(c.alerts.isEmpty());check(c.windows.any{it.status=="observacao"}) }
    test("Qualidade insuficiente interrompe persistência") { val c=TelemetryCore("test",config,ObdProtocol.basePids.toSet(),0,baseline());feed(c,300000,{if(it in 180000L until 270000L)112.0 else 92.0},{t,p->t in 210000L until 240000L&&p==0x05});check(c.alerts.isEmpty()) }
    test("Condição sem referência não vira normal") { val c=TelemetryCore("test",config.copy(ac="on"),ObdProtocol.basePids.toSet(),0,baseline());feed(c);check(c.windows.none{it.status=="sem_desvio"}) }
    test("Leitura velha não continua como valor atual") { val c=TelemetryCore("test",config,setOf(0x0D),0);c.reading(0x0D,ObdProtocol.Reading(0.0,"ok"),0);val s=(c.snapshot(9000)["sensors"] as List<*>).map{it as Map<*,*>}.first{it["pid"]=="010D"};check(s["value"]==null);check(s["status"]=="desatualizado") }
    test("Janela sem cobertura substitui resultado antigo na dashboard") { val c=TelemetryCore("test",config,ObdProtocol.basePids.toSet(),0,baseline());feed(c,210000);c.advance(270000);check(c.snapshot(270000)["analysisStatus"]=="qualidade") }
    test("Sem vazão não apresenta litros cobertos como zero medido") { val c=TelemetryCore("test",VehicleConfig(),ObdProtocol.basePids.toSet(),0);feed(c,30000);val s=c.snapshot(30000);check(s["liters"]==null);check(s["litersCovered"]==null);check(s["averageKmL"]==null) }
    test("Interface expira leituras enquanto espera o Bluetooth") { val c=TelemetryCore("test",config,setOf(0x0D,0x5E),0);c.reading(0x0D,ObdProtocol.Reading(60.0,"ok"),0);c.reading(0x5E,ObdProtocol.Reading(6.0,"ok"),0);val s=LiveDashboard.age(c.snapshot(0)+mapOf("phase" to "recording"),9000);check(s["fuelRate"]==null);check(s["instantKmL"]==null);val v=(s["sensors"] as List<*>).filterIsInstance<Map<*,*>>().first{it["pid"]=="010D"};check(v["value"]==null);check(v["status"]=="desatualizado") }
    test("Resumo encerrado não avança o tempo no painel") { val s=mapOf("phase" to "finished","elapsedMs" to 30000,"sampledMonoMs" to 30000);check(LiveDashboard.age(s,60000)["elapsedMs"]==30000) }
    test("MAF sem configuração permanece indisponível") { val c=TelemetryCore("test",VehicleConfig(),setOf(0x10),0);c.reading(0x10,ObdProtocol.Reading(3.0,"ok"),0);check(c.snapshot(0)["fuelRate"]==null) }
    test("Taxa direta dispensa perfil de mistura") { val c=TelemetryCore("test",VehicleConfig(),setOf(0x5E),0);c.reading(0x5E,ObdProtocol.Reading(6.0,"ok"),0);near(c.snapshot(0)["fuelRate"] as Double?,6.0) }
    if (args.isNotEmpty()) {
        test("Todas as 400 leituras reais decodificam sem alteração") {
            val lines = File(args[0]).readLines().drop(1)
            check(lines.size == 400)

            val firstResponse = Instant.parse(csvFields(lines.first())[2]).toEpochMilli()
            val core = TelemetryCore("real", VehicleConfig(), ObdProtocol.basePids.toSet(), 0)
            for (line in lines) {
                val fields = csvFields(line)
                val pid = fields[4].removePrefix("01").toInt(16)
                val raw = fields[10].replace("\\r", "\r").replace("\\n", "\n")
                val reading = ObdProtocol.decode(pid, raw)
                val elapsedMs = Instant.parse(fields[2]).toEpochMilli() - firstResponse
                near(reading.value, fields[6].toDouble())
                core.reading(pid, reading, elapsedMs)
            }

            check(core.goodRows == 400)
            check(!core.thermalReady)
            check(core.alerts.isEmpty())
        }
    }
    println("PASSED $checks tests")
}

private fun csvFields(line: String): List<String> {
    val fields = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false
    var index = 0

    while (index < line.length) {
        val char = line[index]
        if (char == '"') {
            if (quoted && index + 1 < line.length && line[index + 1] == '"') {
                field.append('"')
                index++
            } else {
                quoted = !quoted
            }
        } else if (char == ';' && !quoted) {
            fields.add(field.toString())
            field.clear()
        } else {
            field.append(char)
        }
        index++
    }
    fields.add(field.toString())
    return fields
}
