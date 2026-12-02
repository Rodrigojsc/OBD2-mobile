import 'package:flutter_test/flutter_test.dart';
import 'package:autosense_mobile/dashboard_models.dart';

void main() {
  test('Catálogo filtra suporte e permite buscar o PID', () {
    final data = <Map<String, dynamic>>[
      {
        'pid': '010E',
        'name': 'Avanço de ignição',
        'group': 'Motor',
        'supported': true,
      },
      {
        'pid': '015C',
        'name': 'Temperatura do óleo',
        'group': 'Motor',
        'supported': false,
      },
    ];
    expect(filterSensors(data, '').length, 1);
    expect(filterSensors(data, '015c'), isEmpty);
    expect(
      filterSensors(data, '015c', showUnavailable: true).single['pid'],
      '015C',
    );
  });
  test('Sem resposta DTC não vira ausência de códigos', () {
    expect(dtcSummary({}, 'Pendentes'), contains('ainda não consultados'));
    expect(
      dtcSummary({'status': 'sem_dados', 'codes': []}, 'Pendentes'),
      isNot(contains('nenhum código')),
    );
    expect(
      dtcSummary({'status': 'ok', 'codes': []}, 'Pendentes'),
      contains('nenhum código informado'),
    );
    expect(
      dtcSummary({
        'status': 'ok',
        'codes': ['P0300'],
      }, 'Pendentes'),
      contains('P0300'),
    );
  });
  test('Perfil equilibrado é o padrão e demo não inventa DTC', () {
    expect(defaultVehicle['collectionProfile'], 'balanced');
    expect(collectionProfileLabel('complete'), 'Completo');
    expect(demoDashboard(1)['diagnostics'], isNull);
  });
  test('Valor ausente não vira zero e zero real é preservado', () {
    expect(finiteNumber(null), isNull);
    expect(finiteNumber(0), 0);
    expect(finiteNumber(double.nan), isNull);
    expect(formatNumber(null), '—');
    expect(formatNumber(0), '0,0');
  });
  test('Entrada decimal aceita vírgula sem confundir texto', () {
    expect(decimalInput('1,6'), 1.6);
    expect(decimalInput('0.85'), .85);
    expect(decimalInput(''), isNull);
    expect(decimalInput('35 litros'), isNull);
  });
  test('Tempo mantém horas, minutos e segundos', () {
    expect(formatDuration(215000), '3:35');
    expect(formatDuration(3661000), '1:01:01');
    expect(formatDuration(null), '0:00');
  });
  test(
    'Configuração preserva protocolo confirmado e exige perfil de combustível',
    () {
      expect(defaultVehicle['protocol'], '3');
      expect(defaultVehicle['fuelConfigured'], false);
    },
  );
  test(
    'Mapas nativos e listas são convertidos sem transformar ausência em leitura',
    () {
      expect(asObject(null), isEmpty);
      expect(
        asObjects([
          {'pid': '010D', 'value': 0},
          null,
        ]).single['value'],
        0,
      );
    },
  );
  test('Prévia é sempre identificada como simulação, sem viagem ativa', () {
    final demo = demoDashboard(20);
    expect(demo['phase'], 'demo');
    expect(demo['running'], false);
    expect(demo['fuelSource'], 'Dados simulados');
  });
}
