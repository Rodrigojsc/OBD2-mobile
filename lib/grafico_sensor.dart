import 'dart:math' as math;

import 'package:flutter/material.dart';

import 'dashboard_models.dart';

class GraficoSensor extends StatefulWidget {
  final String nome, unidade;
  final List<double> valores;
  final bool simulado;
  const GraficoSensor({
    super.key, required this.nome, required this.unidade,
    required this.valores, required this.simulado,
  });

  @override
  State<GraficoSensor> createState() => _GraficoSensorState();
}

class _GraficoSensorState extends State<GraficoSensor> {
  final _camera = TransformationController();

  @override
  void dispose() {
    _camera.dispose();
    super.dispose();
  }

  void _zoom(double fator, Size area) {
    final escala = (_camera.value.getMaxScaleOnAxis() * fator).clamp(1.0, 4.0).toDouble();
    final centro = area.center(Offset.zero);
    final ponto = _camera.toScene(centro);
    final x = (centro.dx - ponto.dx * escala).clamp(area.width * (1 - escala), 0.0).toDouble();
    final y = (centro.dy - ponto.dy * escala).clamp(area.height * (1 - escala), 0.0).toDouble();
    _camera.value = Matrix4.diagonal3Values(escala, escala, 1)..setTranslationRaw(x, y, 0);
  }

  @override
  Widget build(BuildContext context) {
    final dados = widget.valores;
    final cor = Theme.of(context).colorScheme.primary;
    return Scaffold(
      appBar: AppBar(title: Text(widget.nome)),
      body: SafeArea(child: Center(child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 920),
        child: ListView(padding: const EdgeInsets.all(20), children: [
          Text(widget.simulado ? 'Amostras da demonstração' : 'Amostras capturadas ao abrir',
              style: Theme.of(context).textTheme.titleMedium),
          const SizedBox(height: 6),
          Text('${dados.length} leituras em ordem de chegada · ${widget.unidade}'),
          const SizedBox(height: 14),
          if (dados.length >= 2)
            LayoutBuilder(builder: (context, c) {
              final area = Size(c.maxWidth, (c.maxWidth * .5).clamp(150.0, 330.0).toDouble());
              return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
                Semantics(
                  image: true,
                  label: 'Gráfico de ${widget.nome}. Mínimo ${formatNumber(dados.reduce(math.min))}, máximo ${formatNumber(dados.reduce(math.max))} ${widget.unidade}.',
                  child: ClipRRect(
                    borderRadius: BorderRadius.circular(14),
                    child: ColoredBox(
                      color: Theme.of(context).colorScheme.surfaceContainerHigh,
                      child: SizedBox.fromSize(size: area, child: InteractiveViewer(
                        transformationController: _camera, minScale: 1, maxScale: 4,
                        child: Padding(
                          padding: const EdgeInsets.all(12),
                          child: CustomPaint(painter: TracoSensor(dados, cor, grade: true)),
                        ),
                      )),
                    ),
                  ),
                ),
                const SizedBox(height: 8),
                Text('Mín. ${formatNumber(dados.reduce(math.min))} · Máx. ${formatNumber(dados.reduce(math.max))} ${widget.unidade}'),
                Row(children: [
                  IconButton(tooltip: 'Diminuir zoom', icon: const Icon(Icons.zoom_out),
                    onPressed: () => _zoom(1 / 1.5, area)),
                  AnimatedBuilder(animation: _camera, builder: (_, __) =>
                    Text('${formatNumber(_camera.value.getMaxScaleOnAxis(), 1)}×')),
                  IconButton(tooltip: 'Aumentar zoom', icon: const Icon(Icons.zoom_in),
                    onPressed: () => _zoom(1.5, area)),
                ]),
                Align(alignment: Alignment.centerLeft, child: TextButton(
                  onPressed: () => _camera.value = Matrix4.identity(), child: const Text('Redefinir zoom'),
                )),
              ]);
            }),
          const Text('Aproxime dois dedos para reduzir ou afaste-os para ampliar. Com zoom, arraste para percorrer o gráfico.'),
        ]),
      ))),
    );
  }
}

class TracoSensor extends CustomPainter {
  final List<double> valores;
  final Color cor;
  final bool grade;
  TracoSensor(this.valores, this.cor, {this.grade = false});

  @override
  void paint(Canvas canvas, Size size) {
    if (valores.length < 2 || size.isEmpty) return;
    if (grade) {
      final guia = Paint()..color = cor.withValues(alpha: .17);
      for (var i = 0; i <= 4; i++) {
        final y = (size.height - 1) * i / 4;
        canvas.drawLine(Offset(0, y), Offset(size.width, y), guia);
      }
    }
    final minimo = valores.reduce(math.min);
    final amplitude = valores.reduce(math.max) - minimo;
    final path = Path();
    for (var i = 0; i < valores.length; i++) {
      final x = i / (valores.length - 1) * size.width;
      final altura = amplitude == 0 ? .5 : (valores[i] - minimo) / amplitude;
      final y = size.height - 2 - altura * (size.height - 4);
      if (i == 0) { path.moveTo(x, y); } else { path.lineTo(x, y); }
    }
    canvas.drawPath(path, Paint()
      ..color = cor
      ..strokeWidth = grade ? 2.2 : 1.6
      ..style = PaintingStyle.stroke);
  }

  @override
  bool shouldRepaint(TracoSensor anterior) =>
      anterior.valores != valores || anterior.cor != cor || anterior.grade != grade;
}
