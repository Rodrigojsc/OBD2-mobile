// ignore_for_file: avoid_print
import '../lib/dashboard_models.dart';

void main() {
  var passed = 0;
  void check(String name, bool value) {
    if (!value) throw StateError(name);
    passed++;
    print('OK $name');
  }

  check(
    'Ausência preservada',
    finiteNumber(null) == null && formatNumber(null) == '—',
  );
  check('Zero real', finiteNumber(0) == 0 && formatNumber(0) == '0,0');
  check('Não finito rejeitado', finiteNumber(double.nan) == null);
  check('Vírgula decimal', decimalInput('1,6') == 1.6);
  check('Texto inválido', decimalInput('35 litros') == null);
  check('Duração longa', formatDuration(3661000) == '1:01:01');
  check('Perfil padrão', defaultVehicle['collectionProfile'] == 'balanced');
  check('Protocolo padrão ISO 9141-2', defaultVehicle['protocol'] == '3');
  final data = <Map<String, dynamic>>[
    {'pid': '010E', 'name': 'Ignição', 'group': 'Motor', 'supported': true},
    {'pid': '015C', 'name': 'Óleo', 'group': 'Motor', 'supported': false},
  ];
  check('Oculta não disponíveis', filterSensors(data, '').length == 1);
  check('Filtro não força suporte', filterSensors(data, '015C').isEmpty);
  check(
    'Catálogo por PID',
    filterSensors(data, '015c', showUnavailable: true).single['name'] == 'Óleo',
  );
  check(
    'DTC não consultado',
    dtcSummary({}, 'DTC').contains('ainda não consultados'),
  );
  check(
    'Sem resposta não significa sem DTC',
    !dtcSummary({
      'status': 'sem_dados',
      'codes': [],
    }, 'DTC').contains('nenhum código'),
  );
  check(
    'Resposta vazia válida',
    dtcSummary({
      'status': 'ok',
      'codes': [],
    }, 'DTC').contains('nenhum código informado'),
  );
  check(
    'Código preservado',
    dtcSummary({
      'status': 'ok',
      'codes': ['P0300'],
    }, 'DTC').contains('P0300'),
  );
  final demo = demoDashboard(3);
  check('Demo tem 11 sensores', asObjects(demo['sensors']).length == 11);
  check(
    'Demo não inventa DTC',
    demo['diagnostics'] == null && demo['phase'] == 'demo',
  );
  check(
    'Demo separa adaptador',
    asObjects(
          demo['sensors'],
        ).firstWhere((s) => s['pid'] == 'ATRV')['source'] ==
        'ELM327',
  );
  print('PASSED $passed model checks');
}
