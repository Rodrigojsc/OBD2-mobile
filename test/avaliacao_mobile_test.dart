import 'package:autosense_mobile/abastecimentos.dart';
import 'package:autosense_mobile/dashboard_models.dart';
import 'package:autosense_mobile/grafico_sensor.dart';
import 'package:autosense_mobile/main.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const obd = MethodChannel('autosense/obd');
  const posto = MethodChannel('autosense/posto');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late Map<int, Map<String, Object?>> registros;
  late int proximoId;

  setUp(() {
    registros = {};
    proximoId = 1;
    messenger.setMockMethodCallHandler(obd, (call) async {
      return switch (call.method) {
        'settings' => Map.of(defaultVehicle),
        'state' => {'phase': 'idle', 'running': false},
        'history' || 'catalog' => [],
        _ => null,
      };
    });
    messenger.setMockMethodCallHandler(posto, (call) async {
      final argumentos = (call.arguments as Map?)?.cast<String, Object?>() ?? <String, Object?>{};
      switch (call.method) {
        case 'listar':
          return registros.values.toList();
        case 'criar':
          final id = proximoId++;
          registros[id] = {...argumentos, 'id': id};
          return id;
        case 'atualizar':
          registros[argumentos['id'] as int] = argumentos;
          return null;
        case 'excluir':
          registros.remove(argumentos['id']);
          return null;
        default:
          throw MissingPluginException(call.method);
      }
    });
  });

  tearDown(() {
    messenger.setMockMethodCallHandler(obd, null);
    messenger.setMockMethodCallHandler(posto, null);
  });

  Future<void> abrir(WidgetTester tester, Size size) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = size;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(const AutoSenseApp());
    expect(find.text('Telemetria veicular'), findsOneWidget);
    await tester.pump(const Duration(milliseconds: 1200));
    await tester.pumpAndSettle();
    expect(find.text('Painel'), findsOneWidget);
  }

  Future<void> tocar(WidgetTester tester, Finder alvo) async {
    await tester.ensureVisible(alvo);
    await tester.tap(alvo);
    await tester.pumpAndSettle();
  }

  test('Litros e reais usam inteiros e aceitam ponto ou vírgula', () {
    expect(unidadesDecimais('20', 3), 20000);
    expect(unidadesDecimais('0,001', 3), 1);
    expect(unidadesDecimais('120.05', 2), 12005);
    for (final entrada in ['', '1.000,20', '2,121', 'NaN', '-4', '1e9']) {
      expect(unidadesDecimais(entrada, 2), isNull, reason: entrada);
    }
    expect(decimalFixo(1, 2), '0,01');
    expect(Abastecimento.fromMap({
      'id': 1, 'km': 100, 'veiculo': 'Meu veículo', 'data': '2024-02-29',
      'mililitros': 20000, 'centavos': 12600,
    }).centavosPorLitro, 630);
  });

  for (final size in [const Size(360, 780), const Size(800, 1280), const Size(1280, 800), const Size(800, 360)]) {
    testWidgets('Splash e cinco destinos em ${size.width} × ${size.height}', (tester) async {
      await abrir(tester, size);
      final lateral = size.width >= 600;
      expect(find.byType(NavigationBar), lateral ? findsNothing : findsOneWidget);
      expect(find.byType(NavigationRail), lateral ? findsOneWidget : findsNothing);
      if (lateral) expect(tester.widget<NavigationRail>(find.byType(NavigationRail)).extended, size.width >= 1000);
      final nav = find.byType(lateral ? NavigationRail : NavigationBar);
      await tocar(tester, find.descendant(of: nav, matching: find.text('Posto')));
      expect(find.text('Nenhum abastecimento registrado.'), findsOneWidget);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox.shrink());
    });
  }

  for (final size in [const Size(360, 780), const Size(1280, 800)]) {
    testWidgets('Veículo mantém os ajustes abertos ao voltar na demonstração (${size.width})', (tester) async {
      await abrir(tester, size);
      await tocar(tester, find.text('Ver demonstração sem o carro'));
      await tocar(tester, find.text('Veículo'));

      final lista = find.byKey(const PageStorageKey('settings'));
      final rolagem = find.descendant(of: lista, matching: find.byType(Scrollable)).first;
      final ajustes = find.text('Ajustes da estimativa');
      await tester.scrollUntilVisible(ajustes, 220, scrollable: rolagem);
      await tocar(tester, ajustes);
      final campo = find.byKey(const PageStorageKey<String>('Eficiência volumétrica (0,50 a 1,10)'));
      expect(tester.widget<TextFormField>(campo).enabled, isFalse);
      expect(tester.takeException(), isNull);

      await tocar(tester, find.text('Sensores'));
      await tester.pump(const Duration(milliseconds: 1400));
      await tocar(tester, find.text('Veículo'));
      await tester.ensureVisible(campo);
      expect(tester.widget<TextFormField>(campo).controller!.text, '0,85');
      expect(tester.takeException(), isNull);

      await tocar(tester, ajustes);
      expect(campo, findsNothing);
      await tester.pumpWidget(const SizedBox.shrink());
    });
  }

  testWidgets('Demonstração do CRUD com validação e ambas as escolhas da exclusão', (tester) async {
    await abrir(tester, const Size(390, 844));
    await tocar(tester, find.text('Posto'));
    await tocar(tester, find.text('Novo'));
    Finder campo(String nome) => find.byKey(ValueKey(nome));
    await tester.enterText(campo('Veículo'), 'Carro da apresentação');
    await tester.enterText(campo('Odômetro (km)'), '150000');
    await tester.enterText(campo('Litros'), '0');
    await tester.enterText(campo('Total pago (R\$)'), '120,00');
    await tocar(tester, find.text('Salvar'));
    expect(find.textContaining('0,001 a 1000'), findsOneWidget);
    expect(registros, isEmpty);
    await tester.enterText(campo('Litros'), '20');
    await tocar(tester, find.text('Salvar'));
    expect(find.text('R\$ 6,00 por litro'), findsOneWidget);
    await tocar(tester, find.text('Editar'));
    await tester.enterText(campo('Total pago (R\$)'), '126');
    await tocar(tester, find.text('Salvar'));
    expect(find.text('R\$ 6,30 por litro'), findsOneWidget);
    await tocar(tester, find.text('Excluir'));
    await tocar(tester, find.text('Cancelar'));
    expect(registros.length, 1);
    await tocar(tester, find.text('Excluir'));
    await tocar(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Excluir')));
    expect(find.text('Nenhum abastecimento registrado.'), findsOneWidget);
    expect(registros, isEmpty);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox.shrink());
  });

  testWidgets('Girar o tablet preserva os dados digitados durante a edição', (tester) async {
    await abrir(tester, const Size(800, 1280));
    await tocar(tester, find.text('Posto'));
    await tocar(tester, find.text('Novo'));
    Finder campo(String nome) => find.byKey(ValueKey(nome));
    await tester.enterText(campo('Odômetro (km)'), '100');
    await tester.enterText(campo('Litros'), '2,500');
    await tester.enterText(campo('Total pago (R\$)'), '15');
    tester.view.physicalSize = const Size(1280, 800);
    await tester.pumpAndSettle();
    expect(tester.widget<TextFormField>(campo('Litros')).controller!.text, '2,500');
    await tocar(tester, find.text('Salvar'));
    expect(find.text('R\$ 6,00 por litro'), findsOneWidget);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox.shrink());
  });

  testWidgets('O gráfico controla o zoom e volta à escala inicial', (tester) async {
    await tester.pumpWidget(const MaterialApp(home: GraficoSensor(
      nome: 'Rotação', unidade: 'rpm', valores: [800, 1200, 1100], simulado: true,
    )));
    final viewer = tester.widget<InteractiveViewer>(find.byType(InteractiveViewer));
    final camera = viewer.transformationController!;
    expect(camera.value.getMaxScaleOnAxis(), 1);
    await tocar(tester, find.byTooltip('Aumentar zoom'));
    expect(camera.value.getMaxScaleOnAxis(), closeTo(1.5, .001));
    await tocar(tester, find.text('Redefinir zoom'));
    expect(camera.value.getMaxScaleOnAxis(), 1);
    expect(find.text('Amostras da demonstração'), findsOneWidget);
  });
}
