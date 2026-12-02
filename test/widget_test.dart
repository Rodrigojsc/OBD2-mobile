import 'dart:io';
import 'dart:ui' as ui;

import 'package:autosense_mobile/main.dart';
import 'package:autosense_mobile/dashboard_models.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('autosense/obd');
  final calls = <MethodCall>[];
  bool running = false;
  String? runtimeError;
  setUp(() {
    calls.clear();
    running = false;
    runtimeError = null;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
          calls.add(call);
          if (call.method == 'startTrip' || call.method == 'stopTrip') {
            running = call.method == 'startTrip';
            return null;
          }
          return switch (call.method) {
            'settings' => Map.of(defaultVehicle),
            'state' => {
              'phase': runtimeError != null
                  ? 'error'
                  : running
                  ? 'recording'
                  : 'idle',
              'running': running,
              'message':
                  runtimeError ??
                  (running ? 'Coleta em andamento.' : 'Pronto.'),
            },
            'history' => <Object?>[],
            'listDevices' => [
              {'name': 'OBDII', 'address': '02:00:00:00:00:01'},
            ],
            'saveSettings' => call.arguments,
            'catalog' => [
              {
                'pid': '010E',
                'name': 'Avanço de ignição',
                'group': 'Motor',
                'unit': '°',
                'source': 'ECU',
                'supported': null,
                'status': 'conecte para verificar',
              },
              {
                'pid': '015C',
                'name': 'Temperatura do óleo',
                'group': 'Motor',
                'unit': '°C',
                'source': 'ECU',
                'supported': null,
                'status': 'conecte para verificar',
              },
            ],
            _ => null,
          };
        });
  });
  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null);
  });
  Future<void> open(WidgetTester tester) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(390, 844);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final font = Platform.environment['AUTOSENSE_TEST_FONT'];
    if (font != null) {
      await tester.runAsync(() async {
        final faces = {
          'Roboto': font,
          'MaterialIcons':
              '${File(font).parent.path}/MaterialIcons-Regular.otf',
        };
        for (final face in faces.entries) {
          final bytes = await File(face.value).readAsBytes();
          final loader = FontLoader(face.key)
            ..addFont(Future.value(ByteData.sublistView(bytes)));
          await loader.load();
        }
      });
    }
    await tester.pumpWidget(
      const RepaintBoundary(key: ValueKey('capture'), child: AutoSenseApp()),
    );
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 1200));
    await tester.pumpAndSettle();
  }

  Future<void> capture(WidgetTester tester, String name) async {
    final out = Platform.environment['AUTOSENSE_SCREENSHOT_DIR'];
    if (out == null) return;
    final boundary = tester.renderObject<RenderRepaintBoundary>(
      find.byKey(const ValueKey('capture')),
    );
    await tester.runAsync(() async {
      final image = await boundary.toImage(pixelRatio: 1);
      final data = await image.toByteData(format: ui.ImageByteFormat.png);
      await Directory(out).create(recursive: true);
      await File('$out/$name.png').writeAsBytes(data!.buffer.asUint8List());
      image.dispose();
    });
  }

  testWidgets(
    'Dashboard começa sem inventar consumo e preserva os três espaços',
    (tester) async {
      await open(tester);
      expect(find.text('AutoSense'), findsOneWidget);
      expect(find.text('Painel'), findsOneWidget);
      expect(find.text('Viagens'), findsOneWidget);
      expect(find.text('Veículo'), findsOneWidget);
      expect(find.text('—'), findsWidgets);
      await capture(tester, 'inicio');
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox.shrink());
    },
  );
  testWidgets('Demonstração é explícita e não inicia coleta nativa', (
    tester,
  ) async {
    await open(tester);
    await tester.ensureVisible(find.text('Ver demonstração sem o carro'));
    await tester.tap(find.text('Ver demonstração sem o carro'));
    await tester.pump();
    expect(find.text('Demonstração visual'), findsOneWidget);
    expect(find.text('DADOS SIMULADOS'), findsOneWidget);
    expect(calls.where((c) => c.method == 'startTrip'), isEmpty);
    await tester.drag(find.byType(ListView).first, const Offset(0, -430));
    await tester.pump();
    await capture(tester, 'painel_demo');
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox.shrink());
  });
  testWidgets(
    'Iniciar viagem usa o adaptador e ISO9141, sem etapas de exportação',
    (tester) async {
      await open(tester);
      await tester.ensureVisible(find.text('Carregar pareados'));
      await tester.tap(find.text('Carregar pareados'));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 100));
      await tester.ensureVisible(find.text('Iniciar viagem'));
      await tester.tap(find.text('Iniciar viagem'));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 100));
      final start = calls.firstWhere((c) => c.method == 'startTrip');
      final m = asObject(start.arguments);
      expect(m['protocol'], '3');
      expect(m['address'], '02:00:00:00:00:01');
      expect(find.text('Encerrar e salvar viagem'), findsOneWidget);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox.shrink());
    },
  );
  testWidgets('Pausar interface não encerra o serviço de aquisição', (
    tester,
  ) async {
    await open(tester);
    calls.clear();
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    await tester.pump(const Duration(seconds: 2));
    expect(
      calls.where((c) => c.method == 'stopTrip' || c.method == 'disconnect'),
      isEmpty,
    );
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pump();
    expect(calls.where((c) => c.method == 'state'), isNotEmpty);
    await tester.pumpWidget(const SizedBox.shrink());
  });
  testWidgets('Configuração mostra parâmetros e rejeita campo numérico vazio', (
    tester,
  ) async {
    await open(tester);
    await tester.tap(find.text('Veículo'));
    await tester.pump();
    expect(find.text('Consumo automático'), findsOneWidget);
    final field = find.widgetWithText(TextFormField, 'Cilindrada (L)');
    await tester.enterText(field, '');
    await tester.scrollUntilVisible(
      find.text('Salvar configuração'),
      350,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.tap(find.text('Salvar configuração'));
    await tester.pump();
    expect(find.textContaining('Informe um número'), findsWidgets);
    expect(calls.where((c) => c.method == 'saveSettings'), isEmpty);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox.shrink());
  });
  testWidgets('Histórico vazio tem instrução e não indica viagem saudável', (
    tester,
  ) async {
    await open(tester);
    await tester.tap(find.text('Viagens'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 100));
    expect(find.text('Suas viagens'), findsOneWidget);
    expect(find.textContaining('Ao encerrar uma viagem'), findsOneWidget);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox.shrink());
  });
  testWidgets('Falha assíncrona da conexão fica visível no painel', (
    tester,
  ) async {
    runtimeError = 'A central não respondeu ao protocolo selecionado.';
    await open(tester);
    expect(find.text(runtimeError!), findsOneWidget);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox.shrink());
  });
  testWidgets(
    'Sensores mostra catálogo sem afirmar suporte e DTC exige conexão',
    (tester) async {
      await open(tester);
      await tester.tap(find.text('Sensores'));
      await tester.pump();
      expect(
        find.text('Conecte ao carro para verificar o catálogo'),
        findsOneWidget,
      );
      expect(find.text('Armazenados: ainda não consultados'), findsOneWidget);
      final button = tester.widget<OutlinedButton>(
        find
            .ancestor(
              of: find.text('Consultar códigos'),
              matching: find.byWidgetPredicate(
                (widget) => widget is OutlinedButton,
              ),
            )
            .first,
      );
      expect(button.onPressed, isNull);
      expect(calls.where((c) => c.method == 'readDiagnostics'), isEmpty);
      await capture(tester, 'sensores_sem_conexao');
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox.shrink());
    },
  );
  testWidgets(
    'Demonstração apresenta sensores complementares sem consulta de códigos',
    (tester) async {
      await open(tester);
      await tester.ensureVisible(find.text('Ver demonstração sem o carro'));
      await tester.tap(find.text('Ver demonstração sem o carro'));
      await tester.pump();
      await tester.tap(find.text('Sensores'));
      await tester.pump();
      expect(find.textContaining('11 leituras anunciadas'), findsOneWidget);
      expect(find.text('DADOS SIMULADOS'), findsOneWidget);
      await capture(tester, 'sensores_demo');
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox.shrink());
    },
  );
}
