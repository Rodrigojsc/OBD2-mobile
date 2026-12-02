package br.com.autosense.autosense_mobile

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AbastecimentoDb(private val app: Context) :
    SQLiteOpenHelper(app, "autosense_posto.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        val schema = app.assets.open("abastecimentos_v1.sql").bufferedReader().use { it.readText() }
        db.execSQL(schema)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Migração de abastecimentos indisponível: $oldVersion para $newVersion.")
    }

    fun listar(): List<Map<String, Any>> {
        val colunas = arrayOf("id", "veiculo", "data", "km", "mililitros", "centavos")
        return readableDatabase.query("abastecimentos", colunas, null, null, null, null, "data DESC, id DESC").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(mapOf(
                        "id" to cursor.getLong(0), "veiculo" to vehicleDisplayName(cursor.getString(1)),
                        "data" to cursor.getString(2), "km" to cursor.getLong(3),
                        "mililitros" to cursor.getLong(4), "centavos" to cursor.getLong(5)
                    ))
                }
            }
        }
    }

    fun criar(dados: Map<*, *>): Long =
        writableDatabase.insertOrThrow("abastecimentos", null, valores(dados))

    fun atualizar(dados: Map<*, *>) {
        val alterados = writableDatabase.update("abastecimentos", valores(dados), "id = ?", chave(dados))
        check(alterados == 1) { "Esse abastecimento já foi excluído." }
    }

    fun excluir(dados: Map<*, *>) {
        val alterados = writableDatabase.delete("abastecimentos", "id = ?", chave(dados))
        check(alterados == 1) { "Esse abastecimento já foi excluído." }
    }

    private fun chave(dados: Map<*, *>) = arrayOf(inteiro(dados["id"], 1L..Long.MAX_VALUE, "Registro inválido.").toString())

    private fun inteiro(valor: Any?, faixa: LongRange, mensagem: String): Long {
        val numero = when (valor) {
            is Int -> valor.toLong()
            is Long -> valor
            else -> throw IllegalArgumentException(mensagem)
        }
        require(numero in faixa) { mensagem }
        return numero
    }

    private fun valores(dados: Map<*, *>): ContentValues {
        val veiculo = (dados["veiculo"] as? String)?.trim().orEmpty()
        require(veiculo.length in 1..80) { "Informe um veículo de até 80 caracteres." }
        val data = dados["data"] as? String ?: ""
        val formato = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
        val dia = if (data.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))) {
            try { formato.parse(data) } catch (_: java.text.ParseException) { null }
        } else null
        require(dia != null && formato.format(dia) == data && data >= "1900-01-01" && data <= formato.format(Date())) {
            "Escolha uma data válida até hoje."
        }
        return ContentValues().apply {
            put("veiculo", veiculo)
            put("data", data)
            put("km", inteiro(dados["km"], 0L..9999999L, "Odômetro inválido."))
            put("mililitros", inteiro(dados["mililitros"], 1L..1000000L, "Volume inválido."))
            put("centavos", inteiro(dados["centavos"], 1L..99999999L, "Valor pago inválido."))
        }
    }
}
