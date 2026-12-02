CREATE TABLE abastecimentos (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    veiculo TEXT NOT NULL CHECK (length(trim(veiculo)) BETWEEN 1 AND 80),
    data TEXT NOT NULL CHECK (
        length(data) = 10 AND data GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]'
        AND date(data, '+0 days') IS NOT NULL AND date(data, '+0 days') = data
    ),
    km INTEGER NOT NULL CHECK (typeof(km) = 'integer' AND km BETWEEN 0 AND 9999999),
    mililitros INTEGER NOT NULL CHECK (typeof(mililitros) = 'integer' AND mililitros BETWEEN 1 AND 1000000),
    centavos INTEGER NOT NULL CHECK (typeof(centavos) = 'integer' AND centavos BETWEEN 1 AND 99999999)
);
