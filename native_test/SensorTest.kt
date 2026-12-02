package br.com.autosense.autosense_mobile

import kotlin.math.abs

fun main() {
    var passed = 0
    fun test(name: String, body: () -> Unit) { body(); passed++; println("OK $name") }
    fun near(pid: Int, raw: String, expected: Double) {
        val got = ObdProtocol.decode(pid, raw)
        check(got.status == "ok" && got.value != null && abs(got.value - expected) < 1e-8) { "$pid: $got != $expected" }
    }
    test("Catálogo sem comandos duplicados") { check(ObdProtocol.sensors.map { it.command }.distinct().size == ObdProtocol.sensors.size) }
    test("STFT: zero central, limite negativo e positivo") { near(0x06,"410680",0.0);near(0x06,"410600",-100.0);near(0x06,"4106FF",99.21875) }
    test("LTFT negativo") { near(0x07,"410770",-12.5) }
    test("Ignição aceita avanço negativo") { near(0x0E,"410E60",-16.0) }
    test("Sonda estreita preserva tensão zero") { near(0x14,"411400FF",0.0);near(0x15,"4115B480",.9) }
    test("Trim não suportado da sonda não vira 99%") { check(ObdProtocol.decode(0x14,"4114A0FF").details["trimPercent"] == null) }
    test("Lambda largo com quatro bytes obrigatórios") { near(0x24,"412480002000",1.0);check(ObdProtocol.decode(0x24,"41248000").value==null);near(0x34,"413480008000",1.0) }
    test("Lambda comandado") { near(0x44,"41448000",1.0) }
    test("Pressão de combustível") { near(0x0A,"410A64",300.0) }
    test("EVAP usa inteiro com sinal") { near(0x32,"4132FFFC",-1.0);near(0x32,"41320008",2.0) }
    test("Catalisador e óleo usam escalas distintas") { near(0x3C,"413C1F40",760.0);near(0x5C,"415C82",90.0) }
    test("Tensão ECU em milivolts") { near(0x42,"414236B0",14.0) }
    test("ATRV ignora eco e exige unidade") { near(ObdProtocol.ADAPTER_VOLTAGE,"ATRV\r12.6V\r>",12.6);check(ObdProtocol.decode(ObdProtocol.ADAPTER_VOLTAGE,"12.6").value==null) }
    test("ATRV conflitante e fora de escala são inválidos") { check(ObdProtocol.decode(ObdProtocol.ADAPTER_VOLTAGE,"12.6V\r13.8V").value==null);check(ObdProtocol.decode(ObdProtocol.ADAPTER_VOLTAGE,"99.9V").value==null) }
    test("ATRV não se confunde com 0142") { check(ObdProtocol.sensors.first{it.pid==ObdProtocol.ADAPTER_VOLTAGE}.source=="ELM327");check(ObdProtocol.sensors.first{it.pid==0x42}.source=="ECU") }
    test("Tanque e etanol não são presumidos pelo modelo do carro") { near(0x2F,"412F00",0.0);near(0x52,"4152FF",100.0) }
    test("Tempo de funcionamento usa palavra completa") { near(0x1F,"411F0100",256.0);near(0x4E,"414E0200",512.0) }
    test("MIL e número de códigos são separados") { val r=ObdProtocol.decode(0x01,"410183000000");check(r.value==3.0 && r.details["mil"]==true);check(r.text=="MIL acesa · 3 DTC") }
    test("Malha fechada é texto da ECU") { check(ObdProtocol.decode(0x03,"41030200").text=="Malha fechada") }
    test("DTCs P, C, B e U decodificam") { check(ObdProtocol.decodeDtcs("4301335234A123\r43C45600000000",3).codes==listOf("B2123","C1234","P0133","U0456")) }
    test("DTC pendente, zero e sem dados são diferentes") {
        check(ObdProtocol.decodeDtcs("47030000000000",7).codes==listOf("P0300"))
        check(ObdProtocol.decodeDtcs("43000000000000",3).status=="ok")
        check(ObdProtocol.decodeDtcs("NO DATA",3).status=="sem_dados")
        check(ObdProtocol.decodeDtcs("4301",3).status=="resposta_invalida")
    }
    test("Nenhum comando de apagar falhas, codificação ou atuadores") { check("04" !in ObdProtocol.allowed);check("08" !in ObdProtocol.allowed);check("ATCV0000" !in ObdProtocol.allowed) }
    test("Perfil inválido é rejeitado") { var rejected=false;try{VehicleConfig(collectionProfile="turbo").validate()}catch(_:IllegalArgumentException){rejected=true};check(rejected) }
    test("Perfil completo percorre os complementares sem duplicar prioritários") {
        val s=SupplementalScheduler();val available=ObdProtocol.sensors.map{it.pid}.toSet();val primary=ObdProtocol.pollPlan(available,FuelMethod.DIRECT);val seen=mutableSetOf<Int>()
        repeat(50){val p=s.select(available,primary,it*1000L,"complete");check(p.size<=2 && p.distinct()==p && p.none{it in primary});p.forEach{pid->seen.add(pid);s.observed(pid,it*1000L)}}
        check(seen==available-primary.toSet())
    }
    test("Essencial não consulta complementares") { check(SupplementalScheduler().select(setOf(0x0C,0x0E),listOf(0x0C),0,"essential").isEmpty()) }
    test("Intervalo mínimo complementar é respeitado") { val s=SupplementalScheduler();check(s.select(setOf(0x0E),emptyList(),0,"balanced")==listOf(0x0E));s.observed(0x0E,0);check(s.select(setOf(0x0E),emptyList(),9999,"balanced").isEmpty());check(s.select(setOf(0x0E),emptyList(),10000,"balanced")==listOf(0x0E)) }
    test("Complementar lento conserva idade e expira corretamente") {
        val c=TelemetryCore("slow",VehicleConfig(),setOf(0x1F),0);c.reading(0x1F,ObdProtocol.decode(0x1F,"411F0100"),0)
        val sensors=c.snapshot(40000)["sensors"] as List<*>;val r=sensors.filterIsInstance<Map<*,*>>().first{it["pid"]=="011F"};check(r["value"]==256.0 && r["ageMs"]==40000L)
        val expired=LiveDashboard.age(c.snapshot(40000)+mapOf("phase" to "recording"),61000)
        val e=(expired["sensors"] as List<*>).filterIsInstance<Map<*,*>>().first{it["pid"]=="011F"};check(e["value"]==null && e["lastValue"]==256.0 && e["status"]=="desatualizado")
    }
    test("Essencial identifica complementar pausado") { val c=TelemetryCore("p",VehicleConfig(collectionProfile="essential"),setOf(0x0E),0);val r=(c.snapshot(0)["sensors"] as List<*>).filterIsInstance<Map<*,*>>().first{it["pid"]=="010E"};check(r["status"]=="pausado neste perfil") }
    test("Novos sensores não viram disponíveis sem bitmap") { val c=TelemetryCore("p",VehicleConfig(),ObdProtocol.basePids.toSet(),0);val r=(c.snapshot(0)["sensors"] as List<*>).filterIsInstance<Map<*,*>>().first{it["pid"]=="015C"};check(r["supported"]==false && r["value"]==null) }
    println("PASSED $passed sensor tests")
}
