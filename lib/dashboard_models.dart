import 'dart:math' as math;

Map<String, dynamic> asObject(Object? value) => value is Map
    ? value.map((key, item) => MapEntry(key.toString(), item))
    : <String, dynamic>{};

List<Map<String, dynamic>> asObjects(Object? value) => value is List
    ? value.whereType<Map>().map(asObject).toList()
    : <Map<String, dynamic>>[];

double? finiteNumber(Object? value) =>
    value is num && value.toDouble().isFinite ? value.toDouble() : null;

double? decimalInput(String value) {
  final text = value.trim();
  if (!RegExp(r'^[+-]?(?:\d+(?:[.,]\d*)?|[.,]\d+)$').hasMatch(text)) {
    return null;
  }
  return finiteNumber(double.tryParse(text.replaceAll(',', '.')));
}

String formatNumber(Object? value, [int decimals = 1]) =>
    finiteNumber(value)?.toStringAsFixed(decimals).replaceAll('.', ',') ?? '—';

String formatDuration(Object? millis) {
  final seconds = ((finiteNumber(millis) ?? 0) / 1000).floor();
  final hours = seconds ~/ 3600;
  final minutes = (seconds % 3600) ~/ 60;
  final part = (seconds % 60).toString().padLeft(2, '0');
  return hours > 0
      ? '$hours:${minutes.toString().padLeft(2, '0')}:$part'
      : '$minutes:$part';
}

const protocolLabels = <String, String>{
  '3': 'ISO 9141-2',
  '0': 'Automático',
  '4': 'KWP2000 · lenta',
  '5': 'KWP2000 · rápida',
  '6': 'CAN · 11 bits · 500 kbit/s',
  '7': 'CAN · 29 bits · 500 kbit/s',
  '8': 'CAN · 11 bits · 250 kbit/s',
  '9': 'CAN · 29 bits · 250 kbit/s',
  '1': 'SAE J1850 PWM',
  '2': 'SAE J1850 VPW',
};

const defaultVehicle = <String, dynamic>{
  'vehicle': 'Meu veículo',
  'address': '',
  'protocol': '3',
  'fuelConfigured': false,
  'ethanolPercent': 30.0,
  'engineLiters': 1.6,
  'volumetricEfficiency': 0.85,
  'fuelCorrection': 1.0,
  'ac': 'unknown',
  'collectionProfile': 'balanced',
};

String collectionProfileLabel(Object? value) => switch (value) {
  'essential' => 'Essencial',
  'complete' => 'Completo',
  _ => 'Equilibrado',
};

String sensorStatus(Object? value) => switch (value) {
  'sem_dados' => 'ECU sem resposta para esta leitura',
  'resposta_invalida' => 'Resposta não interpretada',
  'respostas_multiplas' => 'Respostas conflitantes',
  'conecte para verificar' => 'Suporte ainda não verificado',
  _ => value?.toString() ?? 'Aguardando',
};

List<Map<String, dynamic>> filterSensors(
  List<Map<String, dynamic>> sensors,
  String query, {
  bool showUnavailable = false,
}) {
  final q = query.trim().toLowerCase();
  return sensors
      .where(
        (s) =>
            (showUnavailable || s['supported'] == true) &&
            (q.isEmpty ||
                '${s['name']} ${s['pid']} ${s['group']}'.toLowerCase().contains(
                  q,
                )),
      )
      .toList();
}

String dtcSummary(Map<String, dynamic> result, String title) {
  if (result.isEmpty) return '$title: ainda não consultados';
  if (result['status'] != 'ok')
    return '$title: ${sensorStatus(result['status'])}';
  final codes = (result['codes'] as List? ?? [])
      .map((v) => v.toString())
      .toList();
  return '$title: ${codes.isEmpty ? 'nenhum código informado' : codes.join(', ')}';
}

String tripStatus(Object? status) => switch (status) {
  'running' => 'Em andamento',
  'finished' => 'Encerrada',
  'error' => 'Encerrada com falha de leitura',
  'interrupted' => 'Interrompida · resumo recuperado',
  _ => 'Coleta anterior · CSV disponível',
};

/// Somente prévia visual. Não é gravada, exportada nem usada como referência.
Map<String, dynamic> demoDashboard(int tick) {
  final speed = 48 + math.sin(tick / 5) * 9;
  final rate = 4.5 + math.sin(tick / 7) * 0.6;
  final specs = [
    ('010C', 'Rotação', 'rpm', 1820.0, 230.0),
    ('010D', 'Velocidade', 'km/h', speed, 7.0),
    ('0105', 'Temperatura do líquido', '°C', 93.0, 0.8),
    ('0104', 'Carga calculada', '%', 25.0, 5.0),
    ('0111', 'Borboleta', '%', 11.0, 2.0),
    ('010F', 'Temperatura do ar', '°C', 34.0, 1.0),
    ('010B', 'Pressão de admissão MAP', 'kPa', 48.0, 5.0),
    ('010E', 'Avanço de ignição', '°', 18.0, 3.0),
    ('0106', 'Correção curta B1 (STFT)', '%', 1.5, 2.0),
    ('0107', 'Correção longa B1 (LTFT)', '%', 3.0, 0.1),
    ('ATRV', 'Tensão na tomada OBD', 'V', 13.9, 0.1),
  ];
  return {
    'phase': 'demo',
    'running': false,
    'message': 'Demonstração visual · dados simulados',
    'elapsedMs': 920000 + tick * 1000,
    'distanceKm': 13.2 + tick * 0.012,
    'liters': 1.08 + tick * 0.001,
    'averageKmL': 12.2,
    'instantKmL': speed / rate,
    'fuelRate': rate,
    'fuelSource': 'Dados simulados',
    'estimated': true,
    'fuelCoverage': 0.99,
    'validRows': 1620,
    'invalidRows': 0,
    'referenceSessions': 0,
    'thermalReady': true,
    'analysisStatus': 'referencia',
    'analysisReason': 'Prévia visual, sem avaliação mecânica ou gravação.',
    'alerts': <Map<String, dynamic>>[],
    'sensors': [
      for (final s in specs)
        {
          'pid': s.$1,
          'name': s.$2,
          'unit': s.$3,
          'value': s.$4 + math.sin(tick / 4) * s.$5,
          'status': 'demonstração',
          'supported': true,
          'source': s.$1 == 'ATRV' ? 'ELM327' : 'ECU',
          'group': s.$1 == 'ATRV'
              ? 'Elétrica'
              : ['0106', '0107'].contains(s.$1)
              ? 'Mistura'
              : 'Motor',
          'ageMs': 1000,
          'trace': [
            for (int i = 0; i < 50; i++) s.$4 + math.sin((i + tick) / 6) * s.$5,
          ],
        },
    ],
  };
}
