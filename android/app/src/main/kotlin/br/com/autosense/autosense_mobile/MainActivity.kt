package br.com.autosense.autosense_mobile

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.util.concurrent.Executors

/** Interface com Flutter. Bluetooth e cálculos continuam no ObdService. */
class MainActivity : FlutterActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val posto by lazy { AbastecimentoDb(applicationContext) }
    private val runtime get() = ObdRuntime.get(applicationContext)
    private var permissionResult: MethodChannel.Result? = null
    private var permissionAction: (() -> Unit)? = null
    private var exportResult: MethodChannel.Result? = null
    private var exportSource: File? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val postoChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "autosense/posto")
        postoChannel.setMethodCallHandler { call, result ->
            val dados = call.arguments as? Map<*, *> ?: emptyMap<Any?, Any?>()
            when (call.method) {
                "listar" -> work(result) { posto.listar() }
                "criar" -> work(result) { posto.criar(dados) }
                "atualizar" -> work(result) { posto.atualizar(dados); null }
                "excluir" -> work(result) { posto.excluir(dados); null }
                else -> result.notImplemented()
            }
        }
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "autosense/obd").setMethodCallHandler { call, result ->
            try {
                when (call.method) {
                    "state" -> result.success(runtime.state())
                    "settings" -> result.success(runtime.store.config().asMap())
                    "catalog" -> result.success(ObdProtocol.sensors.map { it.asMap() + mapOf("supported" to null, "status" to "conecte para verificar") })
                    "readDiagnostics" -> { runtime.requestDiagnostics(); result.success(null) }
                    "saveSettings" -> {
                        require(!runtime.running.get() && !runtime.starting.get()) { "Encerre a viagem antes de alterar o veículo ou o método de consumo." }
                        @Suppress("UNCHECKED_CAST") val data = call.arguments as? Map<String, Any?> ?: emptyMap()
                        val config = VehicleConfig.fromMap(data)
                        work(result) { runtime.store.saveConfig(config); config.asMap() }
                    }
                    "listDevices" -> permissions(result, false) {
                        work(result) {
                            val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
                                ?: throw IllegalStateException("Bluetooth não disponível.")
                            require(adapter.isEnabled) { "Ative o Bluetooth do celular." }
                            adapter.bondedDevices.sortedBy { it.name ?: "" }.map { mapOf("name" to (it.name ?: "Sem nome"), "address" to it.address) }
                        }
                    }
                    "startTrip" -> permissions(result, true) {
                        require(!runtime.running.get() && !runtime.starting.get()) { "Já existe uma viagem em andamento." }
                        @Suppress("UNCHECKED_CAST") val data = call.arguments as? Map<String, Any?> ?: emptyMap()
                        val config = VehicleConfig.fromMap(data)
                        require(BluetoothAdapter.checkBluetoothAddress(config.address)) { "Selecione o adaptador OBDII pareado." }
                        runtime.store.saveConfig(config)
                        val intent = Intent(this, ObdService::class.java).setAction("START")
                        runtime.reserveStart()
                        try { if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent) }
                        catch (e: Exception) { runtime.starting.set(false); throw e }
                        result.success(null)
                    }
                    "stopTrip" -> { runtime.requestStop(); result.success(null) }
                    "history" -> work(result) { runtime.store.history(runtime.activeId) }
                    "trip" -> work(result) { runtime.store.get(call.argument<String>("id") ?: "") }
                    "reference" -> work(result) {
                        require(!runtime.running.get() && !runtime.starting.get()) { "Encerre a viagem antes de modificar a referência." }
                        runtime.store.approve(call.argument<String>("id") ?: "", call.argument<Boolean>("approved") == true, runtime.store.config().vehicle)
                        null
                    }
                    "export" -> beginExport(call.argument<String>("id") ?: "", call.argument<String>("kind") ?: "csv", result)
                    "openBluetoothSettings" -> { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); result.success(null) }
                    "openAppSettings" -> { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))); result.success(null) }
                    else -> result.notImplemented()
                }
            } catch (e: Exception) { result.error("AUTOSENSE", e.message ?: "Falha na operação.", null) }
        }
    }
    private fun work(result: MethodChannel.Result, block: () -> Any?) {
        io.execute {
            try { val value = block(); main.post { result.success(value) } }
            catch (e: Exception) { main.post { result.error("AUTOSENSE", e.message ?: "Falha na operação.", null) } }
        }
    }
    private fun permissions(result: MethodChannel.Result, notifications: Boolean, action: () -> Unit) {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            for (p in listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) needed.add(p)
        }
        if (notifications && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        if (needed.isEmpty()) { action(); return }
        require(permissionResult == null) { "Aguarde a solicitação de permissão atual." }
        permissionResult = result; permissionAction = action
        requestPermissions(needed.toTypedArray(), 4301)
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 4301) return
        val result = permissionResult; val action = permissionAction; permissionResult = null; permissionAction = null
        val granted = Build.VERSION.SDK_INT < 31 || listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            .all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        if (!granted) { result?.error("PERMISSION", "Permita Dispositivos próximos nas configurações do AutoSense.", null); return }
        // Negar notificações não impede a aquisição pelo serviço.
        try { action?.invoke() } catch (e: Exception) { result?.error("AUTOSENSE", e.message, null) }
    }
    private fun beginExport(id: String, kind: String, result: MethodChannel.Result) {
        require(exportResult == null) { "Já existe uma exportação em andamento." }
        exportResult = result
        io.execute {
            try {
                val file = runtime.store.export(id, kind, runtime.activeId)
                main.post {
                    try {
                        exportSource = file
                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE); type = if (kind == "html") "text/html" else "text/csv"
                            putExtra(Intent.EXTRA_TITLE, file.name)
                        }
                        @Suppress("DEPRECATION") startActivityForResult(intent, 4302)
                    } catch (e: Exception) { exportSource = null; exportResult = null; result.error("EXPORT", e.message, null) }
                }
            } catch (e: Exception) { main.post { exportResult = null; result.error("EXPORT", e.message, null) } }
        }
    }
    @Deprecated("Activity callback usado para salvar arquivo pelo Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 4302) return
        val result = exportResult ?: return; val file = exportSource; val uri = data?.data
        exportResult = null; exportSource = null
        if (resultCode != Activity.RESULT_OK || file == null || uri == null) { result.success(false); return }
        work(result) {
            val destination = contentResolver.openOutputStream(uri) ?: error("Não foi possível abrir o destino.")
            destination.use { output -> file.inputStream().use { input -> input.copyTo(output) } }; true
        }
    }
    override fun onDestroy() {
        io.execute { posto.close() }
        io.shutdown()
        super.onDestroy()
    }
    // A aquisição pertence ao serviço e não é encerrada ao destruir a Activity.
}
