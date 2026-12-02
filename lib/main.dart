import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_localizations/flutter_localizations.dart';

import 'abastecimentos.dart';
import 'abertura.dart';
import 'dashboard_models.dart';
import 'grafico_sensor.dart';

void main() => runApp(const AutoSenseApp());

const _background = Color(0xFF191C20);
const _surface = Color(0xFF25292D);
const _vermelho = Color(0xFFCA9699);
const _texto = Color(0xFFE1E4E6);
const _muted = Color(0xFFB5BBC0);

class AutoSenseApp extends StatelessWidget {
  const AutoSenseApp({super.key});
  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'AutoSense',
    locale: const Locale('pt', 'BR'),
    supportedLocales: const [Locale('pt', 'BR')],
    localizationsDelegates: GlobalMaterialLocalizations.delegates,
    debugShowCheckedModeBanner: false,
    theme: ThemeData(
      useMaterial3: true,
      colorScheme: ColorScheme.fromSeed(
        seedColor: _vermelho,
        brightness: Brightness.dark,
        surface: _surface,
      ).copyWith(
        primary: _vermelho,
        onPrimary: _background,
        onSurface: _texto,
        onSurfaceVariant: _muted,
        primaryContainer: const Color(0xFF483437),
        onPrimaryContainer: _texto,
        secondaryContainer: const Color(0xFF463A3D),
        onSecondaryContainer: _texto,
        surfaceContainerLow: const Color(0xFF212529),
        surfaceContainer: _surface,
        surfaceContainerHigh: const Color(0xFF2C3035),
        surfaceContainerHighest: const Color(0xFF34393E),
      ),
      scaffoldBackgroundColor: _background,
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: _surface,
        border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
      ),
    ),
    home: const TelaAbertura(),
    routes: {'/app': (_) => const ObdPage()},
  );
}

class ObdPage extends StatefulWidget {
  const ObdPage({super.key});
  @override
  State<ObdPage> createState() => _ObdPageState();
}

class _ObdPageState extends State<ObdPage> with WidgetsBindingObserver {
  static const _bridge = MethodChannel('autosense/obd');
  Map<String, dynamic> _state = {};
  Map<String, dynamic> _config = Map.of(defaultVehicle);
  List<Map<String, dynamic>> _devices = [];
  List<Map<String, dynamic>> _history = [];
  List<Map<String, dynamic>> _catalog = [];
  bool _showUnavailable = false;
  String _sensorQuery = '';
  int _page = 0;
  bool _busy = false;
  bool _polling = false;
  bool _paused = false;
  bool _demo = false;
  int _demoTick = 0;
  String? _error;
  Timer? _timer;
  final _formVeiculo = GlobalKey<FormState>();
  final _vehicle = TextEditingController();
  final _engine = TextEditingController();
  final _ethanol = TextEditingController();
  final _efficiency = TextEditingController();
  final _correction = TextEditingController();
  final _dashboardScroll = ScrollController();
  bool get _running => _state['running'] == true;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _fillSettings();
    unawaited(_bootstrap());
    _timer = Timer.periodic(const Duration(milliseconds: 700), (_) {
      if (_paused) return;
      if (_demo) {
        if (_page == 0 || _page == 1) {
          setState(() => _state = demoDashboard(++_demoTick));
        }
      } else {
        unawaited(_refresh());
      }
    });
  }

  @override
  void dispose() {
    _timer?.cancel();
    _dashboardScroll.dispose();
    WidgetsBinding.instance.removeObserver(this);
    for (final c in [_vehicle, _engine, _ethanol, _efficiency, _correction]) {
      c.dispose();
    }
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _paused = state != AppLifecycleState.resumed;
    if (!_paused && !_demo) unawaited(_refresh());
    // O serviço Android continua coletando; a interface apenas pausa consultas.
  }

  void _fillSettings() {
    _vehicle.text = _config['vehicle'].toString();
    _engine.text = formatNumber(_config['engineLiters'], 1);
    _ethanol.text = formatNumber(_config['ethanolPercent'], 1);
    _efficiency.text = formatNumber(_config['volumetricEfficiency'], 2);
    _correction.text = formatNumber(_config['fuelCorrection'], 2);
  }

  Future<void> _bootstrap() async {
    try {
      final config = asObject(await _bridge.invokeMethod<Object?>('settings'));
      final state = asObject(await _bridge.invokeMethod<Object?>('state'));
      final history = asObjects(await _bridge.invokeMethod<Object?>('history'));
      final catalog = asObjects(await _bridge.invokeMethod<Object?>('catalog'));
      if (!mounted || _demo) return;
      setState(() {
        _config = {...defaultVehicle, ...config};
        _state = state;
        _history = history;
        _catalog = catalog;
        _fillSettings();
      });
    } on MissingPluginException {
      if (mounted) {
        setState(
          () => _error =
              'Instale a versão Android para conectar ao carro. A demonstração visual está disponível.',
        );
      }
    } on PlatformException catch (e) {
      if (mounted) setState(() => _error = e.message ?? e.code);
    }
  }

  Future<void> _refresh() async {
    if (_polling || _demo) return;
    _polling = true;
    try {
      final next = asObject(await _bridge.invokeMethod<Object?>('state'));
      if (!mounted || _demo) return;
      final ended = _running && next['running'] != true;
      setState(() => _state = next);
      if (ended) await _loadHistory();
    } on PlatformException catch (e) {
      if (mounted) setState(() => _error = e.message ?? e.code);
    } on MissingPluginException {
      // Demonstração e testes de interface podem funcionar sem um Android.
    } finally {
      _polling = false;
    }
  }

  Future<void> _action(Future<void> Function() body) async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await body();
    } on PlatformException catch (e) {
      if (mounted) setState(() => _error = e.message ?? e.code);
    } on MissingPluginException {
      if (mounted) {
        setState(
          () => _error =
              'Esta operação precisa do aplicativo instalado no Android.',
        );
      }
    } on FormatException catch (e) {
      if (mounted) setState(() => _error = e.message);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _loadHistory() async {
    final list = asObjects(await _bridge.invokeMethod<Object?>('history'));
    if (mounted) setState(() => _history = list);
  }

  Future<void> _devicesLoad() => _action(() async {
    final list = asObjects(await _bridge.invokeMethod<Object?>('listDevices'));
    if (!mounted) return;
    setState(() {
      _devices = list;
      if (!list.any((d) => d['address'] == _config['address'])) {
        final candidates = list.where(
          (d) => RegExp(
            'OBD|ELM',
            caseSensitive: false,
          ).hasMatch(d['name'].toString()),
        );
        _config['address'] = candidates.isEmpty
            ? ''
            : candidates.first['address'];
      }
    });
  });

  Future<void> _start() => _action(() async {
    if ((_config['address'] as String? ?? '').isEmpty) {
      throw const FormatException(
        'Carregue os adaptadores e selecione seu OBDII.',
      );
    }
    final config = _readVehicle();
    await _bridge.invokeMethod<void>('startTrip', config);
    if (mounted) setState(() => _config = config);
    await _refresh();
    _dashboardTop();
  });

  Future<void> _stop() => _action(() async {
    await _bridge.invokeMethod<void>('stopTrip');
    await _refresh();
  });

  String? _validarCampoVeiculo(TextEditingController campo, String? entrada) {
    final texto = (entrada ?? '').trim();
    if (campo == _vehicle) {
      return texto.isEmpty || texto.length > 80 ? 'Informe um nome de até 80 caracteres.' : null;
    }
    final numero = decimalInput(texto);
    if (numero == null) return 'Informe um número. Use ponto ou vírgula.';
    if (campo == _engine && (numero < 0.5 || numero > 8)) return 'A cilindrada deve estar entre 0,5 e 8,0 L.';
    if (campo == _ethanol && (numero < 0 || numero > 35)) return 'Informe de 0 a 35% de etanol.';
    if (campo == _efficiency && (numero < 0.5 || numero > 1.1)) return 'Use uma eficiência entre 0,50 e 1,10.';
    if (campo == _correction && (numero < 0.5 || numero > 2)) return 'Use uma correção entre 0,50 e 2,00.';
    return null;
  }

  Map<String, dynamic> _readVehicle() {
    final engine = decimalInput(_engine.text);
    final ethanol = decimalInput(_ethanol.text);
    final efficiency = decimalInput(_efficiency.text);
    final correction = decimalInput(_correction.text);
    for (final campo in [_vehicle, _engine, _ethanol, _efficiency, _correction]) {
      final erro = _validarCampoVeiculo(campo, campo.text);
      if (erro != null) throw FormatException(erro);
    }
    return {
      ..._config,
      'vehicle': _vehicle.text.trim(),
      'engineLiters': engine,
      'ethanolPercent': ethanol,
      'volumetricEfficiency': efficiency,
      'fuelCorrection': correction,
    };
  }

  Future<void> _saveSettings() => _action(() async {
    _formVeiculo.currentState?.validate();
    final config = _readVehicle();
    final saved = asObject(
      await _bridge.invokeMethod<Object?>('saveSettings', config),
    );
    if (!mounted) return;
    setState(() {
      _config = saved.isEmpty ? config : saved;
      _fillSettings();
    });
    _snack('Configuração salva para as próximas viagens.');
  });

  void _snack(String text) {
    if (mounted) {
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(text)));
    }
  }

  void _openDemo() {
    setState(() {
      _demo = true;
      _demoTick = 0;
      _state = demoDashboard(0);
      _error = null;
      _page = 0;
    });
    _dashboardTop();
  }

  void _dashboardTop() {
    if (_dashboardScroll.hasClients) _dashboardScroll.jumpTo(0);
  }

  Future<void> _leaveDemo() async {
    setState(() {
      _demo = false;
      _state = {};
    });
    await _bootstrap();
  }

  Widget _box(Widget child, {Color? color, EdgeInsets? padding}) => Material(
    color: color ?? _surface,
    shape: RoundedRectangleBorder(
      borderRadius: BorderRadius.circular(20),
      side: BorderSide(color: Colors.white.withValues(alpha: .055)),
    ),
    child: Padding(padding: padding ?? const EdgeInsets.all(18), child: child),
  );

  Widget _section(String title, String subtitle, {Widget? action}) => Padding(
    padding: const EdgeInsets.only(top: 25, bottom: 13),
    child: Row(
      children: [
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                title,
                style: const TextStyle(
                  fontSize: 19,
                  fontWeight: FontWeight.w600,
                ),
              ),
              const SizedBox(height: 5),
              Text(
                subtitle,
                style: const TextStyle(color: _muted, fontSize: 12),
              ),
            ],
          ),
        ),
        ?action,
      ],
    ),
  );

  Widget _headline() {
    final phase = _state['phase'];
    final label = _demo
        ? 'DADOS SIMULADOS'
        : phase == 'recording'
        ? 'CONECTADO'
        : phase == 'connecting'
        ? 'CONECTANDO'
        : 'AUTOSENSE';
    return Padding(
      padding: const EdgeInsets.fromLTRB(22, 16, 16, 12),
      child: Row(
        children: [
          Container(
            width: 42,
            height: 42,
            decoration: BoxDecoration(
              color: _vermelho,
              borderRadius: BorderRadius.circular(13),
            ),
            child: const Icon(Icons.insights_rounded, color: _background),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text(
                  'AutoSense',
                  style: TextStyle(
                    fontWeight: FontWeight.w700,
                    fontSize: 23,
                    letterSpacing: -.7,
                  ),
                ),
                Text(
                  label,
                  style: TextStyle(
                    color: _demo ? Colors.amber.shade200 : _muted,
                    fontSize: 9,
                    letterSpacing: 1.7,
                  ),
                ),
              ],
            ),
          ),
          IconButton(
            tooltip: 'Diagnóstico da conexão',
            onPressed: _diagnostic,
            icon: const Icon(Icons.receipt_long_outlined, color: _muted),
          ),
        ],
      ),
    );
  }

  Widget _connection() {
    if (_demo) {
      return _box(
        Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Text(
              'Demonstração visual',
              style: TextStyle(fontSize: 17, fontWeight: FontWeight.w600),
            ),
            const SizedBox(height: 8),
            const Text(
              'Os valores deste painel são simulados. A demonstração não grava viagens.',
              style: TextStyle(color: _muted, height: 1.5),
            ),
            const SizedBox(height: 12),
            OutlinedButton(
              onPressed: _leaveDemo,
              child: const Text('Sair da demonstração'),
            ),
          ],
        ),
        color: const Color(0xFF2C291B),
      );
    }
    if (_running) {
      return _box(
        Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                const Icon(Icons.bluetooth_connected, color: _vermelho, size: 18),
                const SizedBox(width: 9),
                Expanded(
                  child: Text(
                    _state['phase'] == 'connecting'
                        ? 'Estabelecendo comunicação'
                        : 'Viagem em andamento',
                    style: const TextStyle(fontWeight: FontWeight.w600),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 9),
            Text(
              _state['message']?.toString() ?? '',
              style: const TextStyle(color: _muted, height: 1.5, fontSize: 12),
            ),
            if (_state['protocolName'] != null)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(
                  _state['protocolName'].toString(),
                  style: const TextStyle(color: _vermelho, fontSize: 11),
                ),
              ),
            const SizedBox(height: 15),
            SizedBox(
              width: double.infinity,
              child: OutlinedButton.icon(
                onPressed: _busy ? null : _stop,
                icon: const Icon(Icons.stop_rounded),
                label: const Text('Encerrar e salvar viagem'),
              ),
            ),
          ],
        ),
      );
    }
    final selected = _devices.any((d) => d['address'] == _config['address'])
        ? _config['address'] as String
        : null;
    return _box(
      Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (_state['phase'] == 'error')
            Padding(
              padding: const EdgeInsets.only(bottom: 15),
              child: Text(
                _state['message']?.toString() ??
                    'A viagem foi encerrada por uma falha de leitura.',
                style: const TextStyle(color: Color(0xFFF1C49B), height: 1.5),
              ),
            ),
          const Text(
            'Pronto para o próximo percurso',
            style: TextStyle(fontWeight: FontWeight.w600, fontSize: 17),
          ),
          const SizedBox(height: 7),
          const Text(
            'Selecione o ELM327 pareado. Ao iniciar, o app conecta, grava e calcula os indicadores.',
            style: TextStyle(fontSize: 12, color: _muted, height: 1.5),
          ),
          const SizedBox(height: 16),
          DropdownButtonFormField<String>(
            key: ValueKey('device-$selected-${_devices.length}'),
            initialValue: selected,
            isExpanded: true,
            decoration: const InputDecoration(labelText: 'Adaptador Bluetooth'),
            items: _devices
                .map(
                  (d) => DropdownMenuItem(
                    value: d['address'].toString(),
                    child: Text(
                      '${d['name']} · ${d['address']}',
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                )
                .toList(),
            onChanged: _busy
                ? null
                : (value) => setState(() => _config['address'] = value ?? ''),
          ),
          const SizedBox(height: 10),
          Row(
            children: [
              Expanded(
                child: OutlinedButton(
                  onPressed: _busy ? null : _devicesLoad,
                  child: const Text('Carregar pareados'),
                ),
              ),
              const SizedBox(width: 8),
              IconButton(
                tooltip: 'Abrir Bluetooth',
                onPressed: _busy
                    ? null
                    : () => _action(() async {
                        await _bridge.invokeMethod<void>(
                          'openBluetoothSettings',
                        );
                      }),
                icon: const Icon(Icons.settings_bluetooth),
              ),
            ],
          ),
          const SizedBox(height: 9),
          SizedBox(
            width: double.infinity,
            child: FilledButton.icon(
              onPressed: _busy ? null : _start,
              icon: const Icon(Icons.play_arrow_rounded),
              label: const Text('Iniciar viagem'),
            ),
          ),
          const SizedBox(height: 7),
          Center(
            child: TextButton(
              onPressed: _busy ? null : _openDemo,
              child: const Text('Ver demonstração sem o carro'),
            ),
          ),
          Text(
            'Protocolo: ${protocolLabels[_config['protocol']] ?? _config['protocol']}',
            style: const TextStyle(fontSize: 10, color: _muted),
          ),
        ],
      ),
    );
  }

  Widget _fuelDashboard() {
    final average = finiteNumber(_state['averageKmL']);
    final instant = finiteNumber(_state['instantKmL']);
    final rate = finiteNumber(_state['fuelRate']);
    final source = _state['fuelSource']?.toString();
    final coverage = (finiteNumber(_state['fuelCoverage']) ?? 0) * 100;
    return _box(
      Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(Icons.local_gas_station_outlined, color: _vermelho, size: 19),
              const SizedBox(width: 8),
              const Expanded(
                child: Text(
                  'CONSUMO',
                  style: TextStyle(
                    color: _texto,
                    letterSpacing: 1.5,
                    fontSize: 11,
                    fontWeight: FontWeight.w700,
                  ),
                ),
              ),
              if (_state['estimated'] == true)
                const Text(
                  'ESTIMADO',
                  style: TextStyle(
                    color: _muted,
                    fontSize: 10,
                    fontWeight: FontWeight.w600,
                  ),
                ),
            ],
          ),
          const SizedBox(height: 21),
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Expanded(child: _fuelValue('Médio da viagem', average, 'km/L')),
              Container(
                height: 68,
                width: 1,
                color: _muted.withValues(alpha: .28),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: _fuelValue(
                  instant != null ? 'Instantâneo' : 'Taxa atual',
                  instant ?? rate,
                  instant != null ? 'km/L' : 'L/h',
                ),
              ),
            ],
          ),
          const SizedBox(height: 17),
          Text(
            source ??
                (_state['fuelNeedsSetup'] == true
                    ? 'Confirme o combustível em Veículo para habilitar a estimativa.'
                    : 'Aguardando uma leitura de combustível compatível.'),
            style: const TextStyle(
              color: _muted,
              fontSize: 11,
              height: 1.5,
            ),
          ),
          if (average != null)
            Padding(
              padding: const EdgeInsets.only(top: 6),
              child: Text(
                'Média sobre os trechos cobertos: ${formatNumber(coverage, 1)}% da viagem.',
                style: const TextStyle(color: _muted, fontSize: 10),
              ),
            ),
          if (_state['fuelNeedsSetup'] == true && !_demo)
            Padding(
              padding: const EdgeInsets.only(top: 10),
              child: OutlinedButton(
                onPressed: () => setState(() => _page = 3),
                child: const Text('Configurar combustível'),
              ),
            ),
        ],
      ),
    );
  }

  Widget _fuelValue(String title, double? value, String unit) => Padding(
    padding: const EdgeInsets.only(right: 5),
    child: Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          title,
          style: const TextStyle(fontSize: 11, color: _muted),
        ),
        const SizedBox(height: 6),
        Text(
          formatNumber(value),
          style: const TextStyle(
            color: _texto,
            fontSize: 37,
            fontWeight: FontWeight.w600,
            letterSpacing: -1.5,
          ),
        ),
        Text(
          unit,
          style: const TextStyle(color: _muted, fontSize: 11),
        ),
      ],
    ),
  );

  Widget _metric(String title, String value, IconData icon) => _box(
    Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Icon(icon, color: _muted, size: 18),
        const SizedBox(height: 13),
        Text(
          value,
          style: const TextStyle(fontSize: 20, fontWeight: FontWeight.w600),
        ),
        const SizedBox(height: 5),
        Text(title, style: const TextStyle(color: _muted, fontSize: 11)),
      ],
    ),
    padding: const EdgeInsets.all(16),
  );

  Widget _analysis() {
    final events = asObjects(_state['alerts']);
    final hasAlert = events.isNotEmpty;
    final count = (finiteNumber(_state['referenceSessions']) ?? 0).toInt();
    final status = _state['analysisStatus'];
    final title = hasAlert
        ? 'Desvio persistente registrado'
        : status == 'sem_desvio'
        ? 'Sem desvio nos indicadores avaliados'
        : count < 3
        ? 'Referência em formação'
        : 'Observando o comportamento';
    return _box(
      Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(
                hasAlert
                    ? Icons.warning_amber_rounded
                    : Icons.monitor_heart_outlined,
                color: hasAlert ? Colors.amber.shade200 : _vermelho,
                size: 20,
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Text(
                  title,
                  style: const TextStyle(
                    fontWeight: FontWeight.w600,
                    fontSize: 14,
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 10),
          Text(
            _demo
                ? 'Demonstração visual, sem diagnóstico ou gravação.'
                : _state['analysisReason']?.toString() ??
                      'Na aba Viagens, marque como referência três trajetos em que o carro funcionou normalmente.',
            style: const TextStyle(color: _muted, fontSize: 12, height: 1.6),
          ),
          const SizedBox(height: 10),
          Text(
            '$count viagens de referência · ${events.length} alertas por indicador',
            style: const TextStyle(color: _muted, fontSize: 10),
          ),
          if (hasAlert)
            ...events
                .take(3)
                .map(
                  (e) => Padding(
                    padding: const EdgeInsets.only(top: 12),
                    child: Text(
                      '${e['name']} · critério atingido aos ${formatDuration(e['detectedAtMs'])}',
                      style: TextStyle(
                        color: Colors.amber.shade200,
                        fontSize: 12,
                      ),
                    ),
                  ),
                ),
        ],
      ),
      color: hasAlert ? const Color(0xFF2E261B) : null,
    );
  }

  Widget _sensor(Map<String, dynamic> sensor) {
    final value = finiteNumber(sensor['value']);
    final historical = !_demo && !_running && _state['id'] != null;
    final last = value == null ? finiteNumber(sensor['lastValue']) : null;
    final age = finiteNumber(sensor['ageMs']);
    final stateText = value != null ? sensor['text']?.toString() : null;
    final trace = (sensor['trace'] as List? ?? [])
        .map(finiteNumber)
        .whereType<double>()
        .toList();
    final isRpm = sensor['unit'] == 'rpm';
    return _box(
      Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            sensor['name']?.toString() ?? '',
            style: const TextStyle(fontSize: 11, color: _muted),
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
          ),
          const SizedBox(height: 12),
          Text(
            stateText ??
                formatNumber(
                  value ?? last,
                  isRpm
                      ? 0
                      : sensor['unit'] == 'λ'
                      ? 3
                      : sensor['unit'] == 'V'
                      ? 2
                      : 1,
                ),
            maxLines: 3,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(
              fontSize: stateText != null ? 16 : 26,
              fontWeight: FontWeight.w500,
              letterSpacing: -.7,
              color: last != null || historical ? _muted : null,
            ),
          ),
          Text(
            '${sensor['unit'] ?? ''} · ${sensor['pid'] ?? ''}',
            style: const TextStyle(color: _muted, fontSize: 10),
          ),
          const SizedBox(height: 11),
          if (sensor['kind'] != 'state')
            SizedBox(
              height: 28,
              width: double.infinity,
              child: CustomPaint(painter: TracoSensor(trace, _vermelho)),
            ),
          if (sensor['kind'] != 'state' && trace.length >= 2)
            Align(
              alignment: Alignment.centerLeft,
              child: TextButton.icon(
                icon: const Icon(Icons.zoom_in, size: 18),
                label: const Text('Ampliar'),
                onPressed: () => Navigator.of(context).push(MaterialPageRoute<void>(
                  settings: const RouteSettings(name: '/sensores/grafico'),
                  builder: (_) => GraficoSensor(
                    nome: sensor['name']?.toString() ?? 'Sensor',
                    unidade: sensor['unit']?.toString() ?? '',
                    valores: List<double>.unmodifiable(trace), simulado: _demo,
                  ),
                )),
              ),
            ),
          const SizedBox(height: 7),
          Text(
            historical && value != null
                ? 'Ao fim da última coleta'
                : last != null
                ? 'Última leitura · ${formatDuration(age)} atrás'
                : value == null
                ? sensorStatus(sensor['status'])
                : age != null
                ? 'Há ${formatDuration(age)} · ${sensor['source'] ?? 'ECU'}'
                : 'Últimas ${trace.length} leituras',
            style: const TextStyle(color: _muted, fontSize: 9),
          ),
        ],
      ),
      padding: const EdgeInsets.all(15),
    );
  }

  double _larguraCartao(double largura, BuildContext context) {
    final textoGrande = MediaQuery.textScalerOf(context).scale(14) > 20;
    final colunas = largura < 320 || textoGrande ? 1 : (largura >= 680 ? 3 : 2);
    return (largura - 12 * (colunas - 1)) / colunas;
  }

  Widget _dashboard() {
    final sensors = asObjects(_state['sensors'])
        .where(
          (s) =>
              const ['010C', '010D', '0105', '0104', '0111'].contains(s['pid']),
        )
        .toList();
    return ListView(
      key: const PageStorageKey('dashboard'),
      controller: _dashboardScroll,
      padding: const EdgeInsets.fromLTRB(20, 10, 20, 30),
      children: [
        const Text(
          'Seu carro,\nem tempo real.',
          style: TextStyle(
            fontSize: 30,
            fontWeight: FontWeight.w500,
            height: 1.15,
            letterSpacing: -1,
          ),
        ),
        if (_config['vehicle'] != defaultVehicle['vehicle']) ...[
          const SizedBox(height: 10),
          Text(
            _config['vehicle'].toString(),
            style: const TextStyle(color: _muted, fontSize: 12),
          ),
        ],
        const SizedBox(height: 22),
        _connection(),
        const SizedBox(height: 16),
        _fuelDashboard(),
        const SizedBox(height: 12),
        Row(
          children: [
            Expanded(
              child: _metric(
                'Distância por velocidade',
                '${formatNumber(_state['distanceKm'], 2)} km',
                Icons.route_outlined,
              ),
            ),
            const SizedBox(width: 12),
            Expanded(
              child: _metric(
                'Tempo da viagem',
                formatDuration(_state['elapsedMs']),
                Icons.timer_outlined,
              ),
            ),
          ],
        ),
        const SizedBox(height: 12),
        Row(
          children: [
            Expanded(
              child: _metric(
                'Combustível disponível',
                '${formatNumber(_state['liters'], 3)} L',
                Icons.water_drop_outlined,
              ),
            ),
            const SizedBox(width: 12),
            Expanded(
              child: _metric(
                'Leituras válidas',
                formatNumber(_state['validRows'], 0),
                Icons.sensors_outlined,
              ),
            ),
          ],
        ),
        _section(
          'Comportamento do veículo',
          'Comparação por contexto e janelas de tempo',
        ),
        _analysis(),
        _section(
          'Leituras da central',
          'Atualizações conforme as respostas do ELM327',
        ),
        if (sensors.isEmpty)
          _box(
            const Text(
              'As leituras aparecerão após a conexão com o carro.',
              style: TextStyle(color: _muted, height: 1.5),
            ),
          ),
        if (sensors.isNotEmpty)
          LayoutBuilder(
            builder: (context, constraints) {
              final width = _larguraCartao(constraints.maxWidth, context);
              return Wrap(
                spacing: 12,
                runSpacing: 12,
                children: sensors
                    .map((s) => SizedBox(width: width, child: _sensor(s)))
                    .toList(),
              );
            },
          ),
        TextButton.icon(
          onPressed: () => setState(() => _page = 1),
          icon: const Icon(Icons.sensors_outlined),
          label: const Text('Ver todos os sensores e códigos'),
        ),
      ],
    );
  }

  Future<void> _export(Map<String, dynamic> trip, String kind) =>
      _action(() async {
        final done = await _bridge.invokeMethod<bool>('export', {
          'id': trip['id'],
          'kind': kind,
        });
        if (done == true) {
          _snack(kind == 'html' ? 'Relatório salvo.' : 'CSV salvo.');
        }
      });

  Future<void> _reference(Map<String, dynamic> trip) async {
    final approved = trip['approvedReference'] == true;
    final yes = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text(
          approved ? 'Retirar da referência?' : 'Funcionamento verificado?',
        ),
        content: Text(
          approved
              ? 'A viagem continuará no histórico. A referência das próximas viagens será recalculada.'
              : 'Confirme que esta viagem representa funcionamento verificado do veículo. O app não comprova essa condição. O aquecimento é filtrado; são necessárias três viagens com trechos elegíveis.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('Cancelar'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: Text(approved ? 'Retirar' : 'Confirmar referência'),
          ),
        ],
      ),
    );
    if (yes != true) return;
    await _action(() async {
      await _bridge.invokeMethod<void>('reference', {
        'id': trip['id'],
        'approved': !approved,
      });
      await _loadHistory();
    });
  }

  String _tripDate(Object? raw) {
    final date = DateTime.tryParse(raw?.toString() ?? '')?.toLocal();
    if (date == null) return 'Coleta anterior';
    return '${date.day.toString().padLeft(2, '0')}/${date.month.toString().padLeft(2, '0')}/${date.year} · ${date.hour.toString().padLeft(2, '0')}:${date.minute.toString().padLeft(2, '0')}';
  }

  Widget _historyPage() => ListView(
    key: const PageStorageKey('history'),
    padding: const EdgeInsets.fromLTRB(20, 5, 20, 30),
    children: [
      _section(
        'Suas viagens',
        'Resumos e arquivos salvos neste celular',
        action: IconButton(
          tooltip: 'Atualizar histórico',
          onPressed: _busy || _demo ? null : () => _action(_loadHistory),
          icon: const Icon(Icons.refresh),
        ),
      ),
      if (_demo)
        _box(
          const Text(
            'A demonstração não cria viagens nem arquivos.',
            style: TextStyle(color: _muted),
          ),
        ),
      if (_history.isEmpty && !_demo)
        _box(
          const Text(
            'Ao encerrar uma viagem, você pode abrir o resumo e exportar o CSV por aqui.',
            style: TextStyle(color: _muted, height: 1.6),
          ),
        ),
      if (!_demo)
        ..._history.map((trip) {
          final legacy = trip['status'] == 'legacy';
          final active = trip['status'] == 'running';
          final eligible =
              (finiteNumber(trip['eligibleWindows']) ?? 0) > 0 &&
              trip['status'] == 'finished';
          return Padding(
            padding: const EdgeInsets.only(bottom: 14),
            child: _box(
              Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      Expanded(
                        child: Text(
                          _tripDate(trip['startedUtc']),
                          style: const TextStyle(
                            fontWeight: FontWeight.w600,
                            fontSize: 15,
                          ),
                        ),
                      ),
                      if (trip['approvedReference'] == true)
                        const Icon(
                          Icons.verified_outlined,
                          color: _vermelho,
                          size: 21,
                        ),
                    ],
                  ),
                  const SizedBox(height: 7),
                  Text(
                    tripStatus(trip['status']),
                    style: const TextStyle(color: _muted, fontSize: 11),
                  ),
                  const SizedBox(height: 11),
                  Text(
                    legacy
                        ? trip['name'].toString()
                        : '${formatNumber(trip['distanceKm'], 2)} km  ·  ${formatDuration(trip['elapsedMs'])}  ·  ${formatNumber(trip['averageKmL'])} km/L',
                    style: const TextStyle(fontSize: 13),
                  ),
                  if (trip['estimated'] == true)
                    const Padding(
                      padding: EdgeInsets.only(top: 6),
                      child: Text(
                        'Consumo inclui estimativa',
                        style: TextStyle(color: _muted, fontSize: 10),
                      ),
                    ),
                  const SizedBox(height: 13),
                  Wrap(
                    spacing: 8,
                    runSpacing: 7,
                    children: [
                      OutlinedButton(
                        onPressed: _busy || active
                            ? null
                            : () => _export(trip, 'csv'),
                        child: const Text('CSV'),
                      ),
                      OutlinedButton(
                        onPressed: _busy || active || legacy
                            ? null
                            : () => _export(trip, 'html'),
                        child: const Text('Relatório'),
                      ),
                      if (!legacy)
                        TextButton(
                          onPressed: _busy || _running || !eligible
                              ? null
                              : () => _reference(trip),
                          child: Text(
                            trip['approvedReference'] == true
                                ? 'Retirar referência'
                                : 'Usar como referência',
                          ),
                        ),
                    ],
                  ),
                  if (!legacy && !eligible)
                    const Text(
                      'Referência exige uma viagem encerrada e trechos com estabilidade térmica.',
                      style: TextStyle(
                        color: _muted,
                        fontSize: 10,
                        height: 1.5,
                      ),
                    ),
                ],
              ),
            ),
          );
        }),
    ],
  );

  Widget _diagnosticCodes() {
    final diagnostics = asObject(_state['diagnostics']);
    final stored = asObject(diagnostics['stored']);
    final pending = asObject(diagnostics['pending']);
    final mil = asObjects(
      _state['sensors'],
    ).where((s) => s['pid'] == '0101').firstOrNull;
    return _box(
      Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Text(
            'Códigos da ECU',
            style: TextStyle(fontSize: 17, fontWeight: FontWeight.w600),
          ),
          const SizedBox(height: 9),
          if (mil?['text'] != null)
            Text(
              mil!['text'].toString(),
              style: const TextStyle(color: _muted, fontSize: 12),
            ),
          const SizedBox(height: 8),
          Text(
            dtcSummary(stored, 'Armazenados'),
            style: const TextStyle(fontSize: 13, height: 1.5),
          ),
          Text(
            dtcSummary(pending, 'Pendentes'),
            style: const TextStyle(fontSize: 13, height: 1.5),
          ),
          if (diagnostics['checkedUtc'] != null)
            Padding(
              padding: const EdgeInsets.only(top: 7),
              child: Text(
                'Consulta: ${diagnostics['checkedUtc']}',
                style: const TextStyle(color: _muted, fontSize: 10),
              ),
            ),
          const SizedBox(height: 12),
          OutlinedButton.icon(
            onPressed:
                !_running ||
                    _demo ||
                    _busy ||
                    _state['phase'] != 'recording' ||
                    _state['diagnosticsPending'] == true
                ? null
                : () => _action(() async {
                    await _bridge.invokeMethod<void>('readDiagnostics');
                    await _refresh();
                    _snack('Consulta solicitada; aguarde a resposta da ECU.');
                  }),
            icon: const Icon(Icons.troubleshoot),
            label: Text(
              _state['diagnosticsPending'] == true
                  ? 'Consultando…'
                  : 'Consultar códigos',
            ),
          ),
          const Text(
            'Leitura genérica de emissões. A consulta é salva com a viagem.',
            style: TextStyle(color: _muted, fontSize: 11, height: 1.5),
          ),
        ],
      ),
    );
  }

  Widget _sensorsPage() {
    final observed = asObjects(_state['sensors']);
    final list = observed.isNotEmpty ? observed : _catalog;
    final known = observed.isNotEmpty;
    final supported = list.where((s) => s['supported'] == true).length;
    final selected = filterSensors(
      list,
      _sensorQuery,
      showUnavailable: _showUnavailable || !known,
    );
    final groups = selected
        .map((s) => s['group']?.toString() ?? 'Motor')
        .toSet();
    final suspended = (_state['disabledPids'] as List? ?? []).join(', ');
    return ListView(
      key: const PageStorageKey('sensors'),
      padding: const EdgeInsets.fromLTRB(20, 5, 20, 30),
      children: [
        _section(
          'Sensores disponíveis',
          known
              ? '$supported leituras anunciadas ou verificadas · ${collectionProfileLabel(_config['collectionProfile'])}'
              : 'Conecte ao carro para verificar o catálogo',
        ),
        _box(
          Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              TextField(
                onChanged: (v) => setState(() => _sensorQuery = v),
                decoration: const InputDecoration(
                  labelText: 'Buscar nome ou PID',
                  prefixIcon: Icon(Icons.search),
                ),
              ),
              SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text(
                  'Mostrar catálogo completo',
                  style: TextStyle(fontSize: 13),
                ),
                value: _showUnavailable,
                onChanged: (v) => setState(() => _showUnavailable = v),
              ),
              const Text(
                'O suporte vem da ECU. Leituras complementares se alternam; cada cartão informa a idade do dado.',
                style: TextStyle(color: _muted, fontSize: 11, height: 1.5),
              ),
              if (suspended.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.only(top: 9),
                  child: Text(
                    'Suspensos após falhas: $suspended. Uma nova viagem tenta novamente.',
                    style: const TextStyle(
                      color: Color(0xFFF1C49B),
                      fontSize: 11,
                    ),
                  ),
                ),
            ],
          ),
        ),
        const SizedBox(height: 16),
        _diagnosticCodes(),
        if (selected.isEmpty)
          const Padding(
            padding: EdgeInsets.only(top: 20),
            child: Text(
              'Nenhuma leitura para este filtro.',
              style: TextStyle(color: _muted),
            ),
          ),
        for (final group in groups) ...[
          _section(group, ''),
          LayoutBuilder(
            builder: (context, constraints) {
              final width = _larguraCartao(constraints.maxWidth, context);
              return Wrap(
                spacing: 12,
                runSpacing: 12,
                children: selected
                    .where((s) => (s['group']?.toString() ?? 'Motor') == group)
                    .map((s) => SizedBox(width: width, child: _sensor(s)))
                    .toList(),
              );
            },
          ),
        ],
      ],
    );
  }

  Widget _field(
    TextEditingController controller,
    String label, {
    String? helper,
  }) => Padding(
    padding: const EdgeInsets.only(bottom: 15),
    child: TextFormField(
      key: PageStorageKey<String>(label),
      controller: controller,
      validator: (texto) => _validarCampoVeiculo(controller, texto),
      enabled: !_running && !_busy && !_demo,
      keyboardType: controller == _vehicle
          ? TextInputType.text
          : const TextInputType.numberWithOptions(decimal: true),
      decoration: InputDecoration(
        labelText: label,
        helperText: helper,
        helperMaxLines: 3,
      ),
    ),
  );

  Widget _settingsPage() => Form(
    key: _formVeiculo,
    autovalidateMode: AutovalidateMode.onUserInteraction,
    child: ListView(
      key: const PageStorageKey('settings'),
      padding: const EdgeInsets.fromLTRB(20, 5, 20, 30),
      children: [
        _section('Seu veículo', 'Configuração inicial para as próximas viagens'),
        if (_running)
          Padding(
            padding: const EdgeInsets.only(bottom: 15),
            child: _box(
              const Text(
                'Encerre a viagem para alterar os parâmetros. O resumo preserva a configuração usada.',
                style: TextStyle(color: _muted, height: 1.5),
              ),
            ),
          ),
        _field(_vehicle, 'Nome do veículo'),
        _field(
          _engine,
          'Cilindrada (L)',
          helper: 'Cilindrada do motor usada na estimativa por MAP.',
        ),
        DropdownButtonFormField<String>(
          key: ValueKey('collection-${_config['collectionProfile']}'),
          initialValue: _config['collectionProfile'].toString(),
          isExpanded: true,
          decoration: const InputDecoration(labelText: 'Perfil de coleta'),
          items: const [
            DropdownMenuItem(
              value: 'essential',
              child: Text('Essencial · dados prioritários'),
            ),
            DropdownMenuItem(
              value: 'balanced',
              child: Text('Equilibrado · recomendado'),
            ),
            DropdownMenuItem(
              value: 'complete',
              child: Text('Completo · mais sensores'),
            ),
          ],
          onChanged: _running || _demo || _busy
              ? null
              : (v) => setState(
                  () => _config['collectionProfile'] = v ?? 'balanced',
                ),
        ),
        const Padding(
          padding: EdgeInsets.symmetric(vertical: 12),
          child: Text(
            'O perfil completo alterna mais consultas e pode reduzir a frequência dos dados principais.',
            style: TextStyle(color: _muted, fontSize: 11, height: 1.5),
          ),
        ),
        DropdownButtonFormField<String>(
          key: ValueKey('protocol-${_config['protocol']}'),
          initialValue: _config['protocol'].toString(),
          decoration: const InputDecoration(labelText: 'Protocolo do carro'),
          isExpanded: true,
          items: protocolLabels.entries
              .map(
                (e) => DropdownMenuItem(
                  value: e.key,
                  child: Text(e.value, overflow: TextOverflow.ellipsis),
                ),
              )
              .toList(),
          onChanged: _running || _demo
              ? null
              : (v) => setState(() => _config['protocol'] = v ?? '3'),
        ),
        _section(
          'Consumo automático',
          'A taxa direta tem preferência quando a central a disponibiliza.',
        ),
        _box(
          Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              CheckboxListTile(
                contentPadding: EdgeInsets.zero,
                value: _config['fuelConfigured'] == true,
                onChanged: _running || _demo
                    ? null
                    : (v) =>
                          setState(() => _config['fuelConfigured'] = v ?? false),
                title: const Text(
                  'Habilitar estimativa por MAF/MAP',
                  style: TextStyle(fontSize: 14),
                ),
                subtitle: const Text(
                  'Confirme a mistura de combustível abaixo uma vez. O app escolhe o método disponível.',
                  style: TextStyle(color: _muted, fontSize: 11),
                ),
              ),
              const SizedBox(height: 12),
              _field(
                _ethanol,
                'Etanol na gasolina (%)',
                helper:
                    'Informe a mistura utilizada, de 0 a 35%. O valor sugerido de 30% não é uma leitura da central.',
              ),
              const Text(
                'As estimativas usam propriedades aproximadas do combustível e podem errar no enriquecimento e na desaceleração. Compare com abastecimentos para calibrar.',
                style: TextStyle(fontSize: 11, color: _muted, height: 1.6),
              ),
            ],
          ),
        ),
        const SizedBox(height: 14),
        _box(
          ExpansionTile(
            key: const PageStorageKey<String>('ajustes-estimativa'),
            tilePadding: EdgeInsets.zero,
            title: const Text(
              'Ajustes da estimativa',
              style: TextStyle(fontSize: 14),
            ),
            subtitle: const Text(
              'Parâmetros experimentais e calibração',
              style: TextStyle(color: _muted, fontSize: 11),
            ),
            children: [
              const SizedBox(height: 12),
              _field(
                _efficiency,
                'Eficiência volumétrica (0,50 a 1,10)',
                helper:
                    'Usada somente no método MAP. O padrão 0,85 é uma hipótese inicial.',
              ),
              _field(
                _correction,
                'Correção das estimativas (0,50 a 2,00)',
                helper:
                    'Multiplica o combustível estimado por MAF/MAP. O padrão é 1,00.',
              ),
            ],
          ),
        ),
        _section('Condição informada', 'Ajuda a comparar situações semelhantes'),
        DropdownButtonFormField<String>(
          key: ValueKey('ac-${_config['ac']}'),
          initialValue: _config['ac'].toString(),
          decoration: const InputDecoration(
            labelText: 'Ar-condicionado durante a viagem',
          ),
          isExpanded: true,
          items: const [
            DropdownMenuItem(
              value: 'unknown',
              child: Text('Não informado / pode variar'),
            ),
            DropdownMenuItem(
              value: 'on',
              child: Text('Ligado durante toda a viagem'),
            ),
            DropdownMenuItem(
              value: 'off',
              child: Text('Desligado durante toda a viagem'),
            ),
          ],
          onChanged: _running || _demo
              ? null
              : (v) => setState(() => _config['ac'] = v ?? 'unknown'),
        ),
        const SizedBox(height: 22),
        FilledButton.icon(
          onPressed: _running || _busy || _demo ? null : _saveSettings,
          icon: const Icon(Icons.save_outlined),
          label: const Text('Salvar configuração'),
        ),
        const SizedBox(height: 22),
        const Text(
          'A viagem continua em um serviço Android, com notificação para encerrar. A frequência dos indicadores depende da central e do ELM327. A configuração é mantida no celular.',
          style: TextStyle(color: _muted, fontSize: 11, height: 1.6),
        ),
        TextButton(
          onPressed: _demo
              ? null
              : () => _action(() async {
                  await _bridge.invokeMethod<void>('openAppSettings');
                }),
          child: const Text('Permissões e notificações do aplicativo'),
        ),
      ],
    ),
  );

  Future<void> _diagnostic() async {
    final logs = (_state['logs'] as List? ?? []).join('\n');
    final supported = (_state['supported'] as List? ?? []).join(', ');
    final text =
        'AutoSense 4.1\nVeículo: ${_config['vehicle']}\nPerfil: ${collectionProfileLabel(_config['collectionProfile'])}\nProtocolo: ${_state['protocolName'] ?? _config['protocol']}\nPIDs: $supported\n${_state['message'] ?? ''}\n\n$logs';
    await showDialog<void>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Diagnóstico da conexão'),
        content: SizedBox(
          width: 550,
          child: SingleChildScrollView(
            child: SelectableText(
              logs.isEmpty
                  ? 'Nenhuma tentativa registrada nesta execução.'
                  : text,
              style: const TextStyle(fontSize: 11, height: 1.5),
            ),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () async {
              await Clipboard.setData(ClipboardData(text: text));
              if (context.mounted) Navigator.pop(context);
            },
            child: const Text('Copiar diagnóstico'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('Fechar'),
          ),
        ],
      ),
    );
  }

  static const _abas = [
    (nome: 'Painel', icone: Icons.space_dashboard_outlined, ativo: Icons.space_dashboard),
    (nome: 'Sensores', icone: Icons.sensors_outlined, ativo: Icons.sensors),
    (nome: 'Viagens', icone: Icons.route_outlined, ativo: Icons.route),
    (nome: 'Veículo', icone: Icons.tune_outlined, ativo: Icons.tune),
    (nome: 'Posto', icone: Icons.local_gas_station_outlined, ativo: Icons.local_gas_station),
  ];

  void _abrirAba(int index) {
    setState(() => _page = index);
    if (index == 2 && !_demo) unawaited(_action(_loadHistory));
  }

  @override
  Widget build(BuildContext context) {
    final largura = MediaQuery.sizeOf(context).width;
    final lateral = largura >= 600;
    final expandida = largura >= 1000;
    final conteudo = Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 980),
        child: Column(
          children: [
            _headline(),
            if (_busy) const LinearProgressIndicator(minHeight: 2),
            if (_error != null)
              Padding(
                padding: const EdgeInsets.fromLTRB(20, 5, 20, 10),
                child: _box(
                  Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      const Icon(
                        Icons.info_outline,
                        color: Color(0xFFF1C49B),
                        size: 19,
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Text(
                          _error!,
                          style: const TextStyle(
                            color: Color(0xFFF1C49B),
                            fontSize: 12,
                            height: 1.5,
                          ),
                        ),
                      ),
                      IconButton(
                        tooltip: 'Fechar aviso',
                        onPressed: () => setState(() => _error = null),
                        icon: const Icon(Icons.close, size: 16),
                      ),
                    ],
                  ),
                  color: const Color(0xFF30251B),
                ),
              ),
            Expanded(
              child: switch (_page) {
                1 => _sensorsPage(),
                2 => _historyPage(),
                3 => _settingsPage(),
                4 => PaginaPosto(veiculoInicial: _config['vehicle']?.toString() ?? ''),
                _ => _dashboard(),
              },
            ),
          ],
        ),
      ),
    );
    return Scaffold(
      body: SafeArea(
        child: lateral
            ? Row(children: [
                NavigationRail(
                  extended: expandida, scrollable: true,
                  labelType: expandida ? NavigationRailLabelType.none : NavigationRailLabelType.all,
                  backgroundColor: _background, selectedIndex: _page,
                  onDestinationSelected: _abrirAba,
                  destinations: [for (final aba in _abas) NavigationRailDestination(
                    icon: Icon(aba.icone), selectedIcon: Icon(aba.ativo), label: Text(aba.nome),
                  )],
                ),
                const VerticalDivider(width: 1),
                Expanded(child: conteudo),
              ])
            : conteudo,
      ),
      bottomNavigationBar: lateral ? null : NavigationBar(
        labelBehavior: largura < 360 || MediaQuery.textScalerOf(context).scale(12) > 16
            ? NavigationDestinationLabelBehavior.onlyShowSelected
            : NavigationDestinationLabelBehavior.alwaysShow,
        backgroundColor: _background, selectedIndex: _page,
        onDestinationSelected: _abrirAba,
        destinations: [for (final aba in _abas) NavigationDestination(
          icon: Icon(aba.icone), selectedIcon: Icon(aba.ativo), label: aba.nome,
        )],
      ),
    );
  }
}
