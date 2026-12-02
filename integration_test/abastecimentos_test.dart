import 'package:autosense_mobile/main.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('Android grava, consulta, edita e exclui um abastecimento pelo canal real', (tester) async {
    await tester.pumpWidget(const AutoSenseApp());
    const posto = MethodChannel('autosense/posto');
    final dados = <String, Object>{
      'veiculo': 'Teste SQLite ${DateTime.now().microsecondsSinceEpoch}',
      'data': '2024-02-29', 'km': 150000, 'mililitros': 20000, 'centavos': 12000,
    };
    Future<List<Map<Object?, Object?>>> ler() async {
      final linhas = await posto.invokeListMethod<Object?>('listar');
      return linhas!.cast<Map<Object?, Object?>>();
    }

    final id = (await posto.invokeMethod<int>('criar', dados))!;
    var excluido = false;
    try {
      expect((await ler()).singleWhere((r) => r['id'] == id)['centavos'], 12000);
      await posto.invokeMethod<void>('atualizar', {...dados, 'id': id, 'centavos': 12600});
      expect((await ler()).singleWhere((r) => r['id'] == id)['centavos'], 12600);
      await expectLater(
        posto.invokeMethod<void>('atualizar', {...dados, 'id': id, 'mililitros': 0}),
        throwsA(isA<PlatformException>()),
      );
      expect((await ler()).singleWhere((r) => r['id'] == id)['centavos'], 12600);
      await posto.invokeMethod<void>('excluir', {'id': id});
      excluido = true;
      expect((await ler()).where((r) => r['id'] == id), isEmpty);
    } finally {
      if (!excluido) await posto.invokeMethod<void>('excluir', {'id': id});
      await tester.pumpWidget(const SizedBox.shrink());
    }
  });
}
