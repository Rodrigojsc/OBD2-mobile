import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

const _posto = MethodChannel('autosense/posto');

int? unidadesDecimais(String entrada, int casas) {
  final partes = entrada.trim().replaceAll(',', '.').split('.');
  if (partes.length > 2 || partes.first.length > 9 ||
      partes.any((s) => !RegExp(r'^[0-9]+$').hasMatch(s))) {
    return null;
  }
  final fracao = partes.length == 2 ? partes.last : '';
  if (fracao.length > casas) return null;
  return int.tryParse(partes.first + fracao.padRight(casas, '0'));
}

String decimalFixo(int valor, int casas) {
  final texto = valor.toString().padLeft(casas + 1, '0');
  final pos = texto.length - casas;
  return '${texto.substring(0, pos)},${texto.substring(pos)}';
}

String _iso(DateTime d) =>
    '${d.year.toString().padLeft(4, '0')}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';

String _dia(String iso) => iso.split('-').reversed.join('/');

class Abastecimento {
  final int id, km, mililitros, centavos;
  final String veiculo, data;

  Abastecimento.fromMap(Map<Object?, Object?> m)
      : id = m['id'] as int,
        veiculo = m['veiculo'] as String,
        data = m['data'] as String,
        km = m['km'] as int,
        mililitros = m['mililitros'] as int,
        centavos = m['centavos'] as int;

  int get centavosPorLitro => (centavos * 1000 + mililitros ~/ 2) ~/ mililitros;
}

Future<List<Abastecimento>> _lerRegistros() async {
  final linhas = await _posto.invokeListMethod<Object?>('listar') ?? [];
  return linhas.map((r) => Abastecimento.fromMap(r as Map<Object?, Object?>)).toList();
}

String _falha(Object e) {
  if (e is PlatformException) return e.message ?? 'Falha ao acessar os abastecimentos.';
  if (e is MissingPluginException) return 'Abra a versão Android para acessar o banco do aparelho.';
  return 'Não foi possível acessar o banco do aparelho.';
}

class PaginaPosto extends StatefulWidget {
  final String veiculoInicial;
  const PaginaPosto({super.key, required this.veiculoInicial});

  @override
  State<PaginaPosto> createState() => _PaginaPostoState();
}

class _PaginaPostoState extends State<PaginaPosto> {
  late Future<List<Abastecimento>> _registros;
  bool _ocupado = false;

  @override
  void initState() {
    super.initState();
    _registros = _lerRegistros();
  }

  void _reler() {
    setState(() {
      _registros = _lerRegistros();
    });
  }

  Future<void> _abrir([Abastecimento? registro]) async {
    if (_ocupado) return;
    setState(() => _ocupado = true);
    try {
      final salvo = await Navigator.of(context).push<bool>(MaterialPageRoute(
        settings: RouteSettings(name: registro == null ? '/posto/novo' : '/posto/editar'),
        builder: (_) => FormularioAbastecimento(
          inicial: registro, veiculoInicial: widget.veiculoInicial,
        ),
      ));
      if (!mounted || salvo != true) return;
      _reler();
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Abastecimento salvo.')));
    } finally {
      if (mounted) setState(() => _ocupado = false);
    }
  }

  Future<void> _excluir(Abastecimento registro) async {
    if (_ocupado) return;
    setState(() => _ocupado = true);
    try {
      final confirma = await showDialog<bool>(
        context: context,
        builder: (ctx) => AlertDialog(
          title: const Text('Excluir abastecimento?'),
          content: Text('${registro.veiculo} · ${_dia(registro.data)}\n'
              '${registro.km} km · R\$ ${decimalFixo(registro.centavos, 2)}'),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('Cancelar')),
            FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('Excluir')),
          ],
        ),
      );
      if (confirma != true || !mounted) return;
      await _posto.invokeMethod<void>('excluir', {'id': registro.id});
      if (!mounted) return;
      _reler();
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Abastecimento excluído.')));
    } catch (e) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(_falha(e))));
    } finally {
      if (mounted) setState(() => _ocupado = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(20, 8, 20, 10),
          child: Wrap(
            spacing: 16, runSpacing: 6,
            alignment: WrapAlignment.spaceBetween,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              Text('Abastecimentos', style: Theme.of(context).textTheme.headlineSmall),
              FilledButton.icon(
                onPressed: _ocupado ? null : () => _abrir(),
                icon: const Icon(Icons.add), label: const Text('Novo'),
              ),
            ],
          ),
        ),
        Expanded(
          child: FutureBuilder<List<Abastecimento>>(
            future: _registros,
            builder: (context, snap) {
              if (snap.connectionState != ConnectionState.done) {
                return const Center(child: CircularProgressIndicator());
              }
              if (snap.hasError) {
                return ListView(padding: const EdgeInsets.all(20), children: [
                  Text(_falha(snap.error!)),
                  TextButton(onPressed: _reler, child: const Text('Tentar novamente')),
                ]);
              }
              final lista = snap.requireData;
              if (lista.isEmpty) {
                return ListView(padding: const EdgeInsets.all(20), children: const [
                  Text('Nenhum abastecimento registrado.'),
                  SizedBox(height: 6),
                  Text('Toque em Novo para anotar os litros, o odômetro e o valor pago.'),
                ]);
              }
              return ListView.separated(
                key: const PageStorageKey('abastecimentos'),
                padding: const EdgeInsets.fromLTRB(16, 0, 16, 20),
                itemCount: lista.length,
                separatorBuilder: (_, __) => const SizedBox(height: 6),
                itemBuilder: (_, i) {
                  final r = lista[i];
                  return Card(
                    key: ValueKey('registro-${r.id}'),
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(16, 14, 12, 6),
                      child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
                        Text(r.veiculo, style: Theme.of(context).textTheme.titleMedium),
                        Text('${_dia(r.data)} · ${r.km} km'),
                        const SizedBox(height: 6),
                        Text('${decimalFixo(r.mililitros, 3)} L · R\$ ${decimalFixo(r.centavos, 2)}'),
                        Text('R\$ ${decimalFixo(r.centavosPorLitro, 2)} por litro'),
                        Wrap(alignment: WrapAlignment.end, children: [
                          TextButton.icon(
                            onPressed: _ocupado ? null : () => _abrir(r),
                            icon: const Icon(Icons.edit_outlined), label: const Text('Editar'),
                          ),
                          TextButton.icon(
                            onPressed: _ocupado ? null : () => _excluir(r),
                            icon: const Icon(Icons.delete_outline), label: const Text('Excluir'),
                          ),
                        ]),
                      ]),
                    ),
                  );
                },
              );
            },
          ),
        ),
      ],
    );
  }
}

class FormularioAbastecimento extends StatefulWidget {
  final Abastecimento? inicial;
  final String veiculoInicial;
  const FormularioAbastecimento({super.key, this.inicial, required this.veiculoInicial});

  @override
  State<FormularioAbastecimento> createState() => _FormularioAbastecimentoState();
}

class _FormularioAbastecimentoState extends State<FormularioAbastecimento> {
  final _form = GlobalKey<FormState>();
  late final TextEditingController _veiculo, _km, _litros, _total;
  late DateTime _data;
  bool _salvando = false;
  String? _erro;

  @override
  void initState() {
    super.initState();
    final r = widget.inicial;
    _veiculo = TextEditingController(text: r?.veiculo ?? widget.veiculoInicial);
    _km = TextEditingController(text: r?.km.toString() ?? '');
    _litros = TextEditingController(text: r == null ? '' : decimalFixo(r.mililitros, 3));
    _total = TextEditingController(text: r == null ? '' : decimalFixo(r.centavos, 2));
    _data = r == null ? DateTime.now() : DateTime.parse(r.data);
  }

  @override
  void dispose() {
    for (final c in [_veiculo, _km, _litros, _total]) { c.dispose(); }
    super.dispose();
  }

  Future<void> _escolherDia() async {
    final hoje = DateUtils.dateOnly(DateTime.now());
    final dia = await showDatePicker(
      context: context, initialDate: _data.isAfter(hoje) ? hoje : _data,
      firstDate: DateTime(1900), lastDate: hoje,
    );
    if (dia != null && mounted) setState(() => _data = dia);
  }

  String? _validarNumero(String? valor, int casas, int min, int max, String mensagem) {
    final n = unidadesDecimais(valor ?? '', casas);
    return n == null || n < min || n > max ? mensagem : null;
  }

  Future<void> _salvar() async {
    if (_salvando) return;
    if (!_form.currentState!.validate()) {
      setState(() => _erro = 'Confira os campos destacados.');
      return;
    }
    FocusScope.of(context).unfocus();
    setState(() { _salvando = true; _erro = null; });
    final id = widget.inicial?.id;
    final dados = {
      if (id != null) 'id': id,
      'veiculo': _veiculo.text.trim(), 'data': _iso(_data),
      'km': unidadesDecimais(_km.text, 0)!,
      'mililitros': unidadesDecimais(_litros.text, 3)!,
      'centavos': unidadesDecimais(_total.text, 2)!,
    };
    try {
      if (id == null) {
        await _posto.invokeMethod<int>('criar', dados);
      } else {
        await _posto.invokeMethod<void>('atualizar', dados);
      }
      if (mounted) Navigator.of(context).pop(true);
    } catch (e) {
      if (mounted) setState(() { _erro = _falha(e); _salvando = false; });
    }
  }

  Widget _campo(TextEditingController c, String rotulo, String? Function(String?) validar, {
    bool decimal = false, bool numero = true,
  }) => Padding(
    padding: const EdgeInsets.only(bottom: 14),
    child: TextFormField(
      key: ValueKey(rotulo),
      controller: c, enabled: !_salvando,
      validator: validar,
      textInputAction: TextInputAction.next,
      keyboardType: numero ? TextInputType.numberWithOptions(decimal: decimal) : TextInputType.text,
      decoration: InputDecoration(labelText: rotulo, errorMaxLines: 3),
    ),
  );

  @override
  Widget build(BuildContext context) {
    return PopScope(
      canPop: !_salvando,
      child: Scaffold(
        appBar: AppBar(title: Text(widget.inicial == null ? 'Novo abastecimento' : 'Editar abastecimento')),
        body: SafeArea(
          child: Center(
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 600),
              child: Form(
                key: _form,
                autovalidateMode: AutovalidateMode.onUserInteraction,
                child: ListView(padding: const EdgeInsets.all(20), children: [
                  _campo(_veiculo, 'Veículo', (v) {
                    final nome = (v ?? '').trim();
                    return nome.isEmpty || nome.length > 80 ? 'Informe um veículo de até 80 caracteres.' : null;
                  }, numero: false),
                  _campo(_km, 'Odômetro (km)', (v) => _validarNumero(
                    v, 0, 0, 9999999, 'Use um inteiro de 0 a 9999999, sem separadores.')),
                  _campo(_litros, 'Litros', (v) => _validarNumero(
                    v, 3, 1, 1000000, 'Informe de 0,001 a 1000 L, com até três casas decimais.'), decimal: true),
                  _campo(_total, 'Total pago (R\$)', (v) => _validarNumero(
                    v, 2, 1, 99999999, 'Informe um valor positivo de até R\$ 999999,99, com até duas casas decimais.'), decimal: true),
                  OutlinedButton.icon(
                    onPressed: _salvando ? null : _escolherDia,
                    icon: const Icon(Icons.calendar_today_outlined),
                    label: Text('Data · ${_dia(_iso(_data))}'),
                  ),
                  if (_erro != null) Padding(
                    padding: const EdgeInsets.only(top: 12),
                    child: Semantics(liveRegion: true, child: Text(_erro!, style: TextStyle(color: Theme.of(context).colorScheme.error))),
                  ),
                  const SizedBox(height: 16),
                  FilledButton(onPressed: _salvando ? null : _salvar, child: Text(_salvando ? 'Salvando…' : 'Salvar')),
                ]),
              ),
            ),
          ),
        ),
      ),
    );
  }
}
