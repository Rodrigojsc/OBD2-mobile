"""Teste local do esquema SQL usado pelo app. Execute com Python 3."""

import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path


ESQUEMA = Path(__file__).resolve().parents[1] / "android/app/src/main/assets/abastecimentos_v1.sql"
INSERIR = "INSERT INTO abastecimentos(veiculo, data, km, mililitros, centavos) VALUES (?, ?, ?, ?, ?)"


class BancoDoPosto(unittest.TestCase):
    def test_crud_persiste_entre_conexoes(self):
        with tempfile.TemporaryDirectory() as pasta:
            caminho = Path(pasta) / "autosense_posto.db"
            with closing(sqlite3.connect(caminho)) as banco, banco:
                banco.execute(ESQUEMA.read_text(encoding="utf-8"))
                primeiro = banco.execute(INSERIR, ("Veículo de teste", "2024-02-29", 150000, 20000, 12000)).lastrowid
                outro = banco.execute(INSERIR, ("Outro carro", "2024-03-01", 20, 2000, 1000)).lastrowid

            with closing(sqlite3.connect(caminho)) as banco, banco:
                ids = banco.execute("SELECT id FROM abastecimentos ORDER BY data DESC, id DESC").fetchall()
                self.assertEqual(ids, [(outro,), (primeiro,)])
                total = "SELECT centavos FROM abastecimentos WHERE id = ?"
                self.assertEqual(banco.execute(total, (primeiro,)).fetchone(), (12000,))
                atualizados = banco.execute("UPDATE abastecimentos SET centavos = ? WHERE id = ?", (12600, primeiro))
                self.assertEqual(atualizados.rowcount, 1)
                self.assertEqual(banco.execute(total, (primeiro,)).fetchone(), (12600,))
                excluidos = banco.execute("DELETE FROM abastecimentos WHERE id = ?", (primeiro,))
                self.assertEqual(excluidos.rowcount, 1)

            with closing(sqlite3.connect(caminho)) as banco:
                self.assertEqual(banco.execute("SELECT id FROM abastecimentos").fetchall(), [(outro,)])
                self.assertEqual(banco.execute("PRAGMA integrity_check").fetchone(), ("ok",))

    def test_rejeita_campos_invalidos(self):
        invalidos = {
            "veiculo": ["", "   ", "A" * 81],
            "data": ["2023-02-29", "2024-02-31", "2024-2-5", "2024-13-20"],
            "km": [-1, 10000000, "x"],
            "mililitros": [0, 1000001, 1.5],
            "centavos": [0, 100000000, None],
        }
        with closing(sqlite3.connect(":memory:")) as banco:
            banco.execute(ESQUEMA.read_text(encoding="utf-8"))
            for campo, valores in invalidos.items():
                for valor in valores:
                    with self.subTest(campo=campo, valor=valor):
                        linha = dict(veiculo="Veículo de teste", data="2024-02-29", km=150000, mililitros=20000, centavos=12000)
                        linha[campo] = valor
                        with self.assertRaises(sqlite3.IntegrityError):
                            banco.execute(INSERIR, tuple(linha.values()))
            self.assertEqual(banco.execute("SELECT count(*) FROM abastecimentos").fetchone(), (0,))


if __name__ == "__main__":
    unittest.main()
