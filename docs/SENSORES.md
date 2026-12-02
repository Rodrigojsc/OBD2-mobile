# Sensores OBD-II

O catálogo do AutoSense reúne 42 comandos. Nos dois trajetos de teste, 15 comandos receberam resposta da central do motor e um do próprio ELM327. O código de cada comando aparece na coluna `pid` do CSV.

## Leituras registradas nos dois trajetos

| Comando | Leitura | Unidade |
| --- | --- | --- |
| `0101` | Luz de injeção e contagem DTC | DTC |
| `0103` | Estado da malha de combustível | estado |
| `0104` | Carga calculada | % |
| `0105` | Temperatura do líquido | °C |
| `0106` | Correção curta B1 (STFT) | % |
| `0107` | Correção longa B1 (LTFT) | % |
| `010B` | Pressão de admissão MAP | kPa |
| `010C` | Rotação | rpm |
| `010D` | Velocidade | km/h |
| `010E` | Avanço de ignição | ° |
| `010F` | Temperatura do ar | °C |
| `0111` | Borboleta | % |
| `0114` | Sonda O2 1 · tensão | V |
| `0115` | Sonda O2 2 · tensão | V |
| `0121` | Distância com MIL acesa | km |
| `ATRV` | Tensão na tomada OBD | V |

`ATRV` mede a tensão na tomada OBD pelo adaptador. A tensão informada pela central tem outro comando, `0142`. Em `0101`, o app também interpreta o bit da luz de injeção. Para ver os códigos armazenados e pendentes, use **Consultar códigos** na aba **Sensores** durante uma viagem.

## Outros comandos do catálogo

Estes comandos estão implementados no app. A lista de leituras disponíveis em cada viagem depende do que a central anuncia e do que responde durante a coleta.

| Comando | Leitura | Unidade |
| --- | --- | --- |
| `010A` | Pressão de combustível | kPa |
| `0110` | Fluxo de ar MAF | g/s |
| `011F` | Tempo desde a partida | s |
| `0124` | Lambda O2 1 · sensor de tensão | λ |
| `012C` | EGR comandada | % |
| `012D` | Erro de EGR | % |
| `012E` | Purga do cânister comandada | % |
| `012F` | Nível do tanque | % |
| `0130` | Aquecimentos após apagar DTC | ciclos |
| `0131` | Distância após apagar DTC | km |
| `0132` | Pressão do sistema EVAP | Pa |
| `0133` | Pressão barométrica | kPa |
| `0134` | Lambda O2 1 · sensor de corrente | λ |
| `013C` | Catalisador B1 S1 | °C |
| `013E` | Catalisador B1 S2 | °C |
| `0142` | Tensão da central | V |
| `0143` | Carga absoluta | % |
| `0144` | Lambda comandado | λ |
| `0145` | Borboleta relativa | % |
| `0146` | Temperatura ambiente da ECU | °C |
| `014C` | Atuador da borboleta comandado | % |
| `014D` | Tempo com MIL acesa | min |
| `014E` | Tempo após apagar DTC | min |
| `0152` | Etanol informado pela ECU | % |
| `015C` | Temperatura do óleo | °C |
| `015E` | Taxa de combustível da ECU | L/h |

## Ordem das consultas

O app consulta `0100` para descobrir o primeiro grupo de parâmetros aceitos. Quando a central indica outros grupos, segue com `0120` e `0140`. O adaptador responde a `ATRV` separadamente.

Os três perfis priorizam rotação, velocidade, temperatura do líquido, carga e posição da borboleta, além dos sinais necessários ao cálculo de consumo. O perfil **Essencial** se limita a esse grupo. O **Equilibrado** acrescenta até uma consulta complementar por ciclo e o **Completo**, até duas. O painel mostra a idade de cada leitura porque os comandos são enviados em sequência.

Se a ECU responder `NO DATA`, o CSV registra a consulta sem valor. A consulta de falhas usa os modos 03 (armazenadas) e 07 (pendentes). Uma resposta válida sem códigos e uma consulta sem resposta aparecem com estados diferentes.

As fórmulas, unidades e prioridades estão em [ObdProtocol.kt](../android/app/src/main/kotlin/br/com/autosense/autosense_mobile/ObdProtocol.kt). Consulte também o [manual do ELM327](https://www.elmelectronics.com/wp-content/uploads/2020/05/ELM327DSL.pdf) e a [tabela de PIDs](https://www.csselectronics.com/pages/obd2-pid-table-on-board-diagnostics-j1979).
