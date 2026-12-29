package com.urbanmove.incidents.infrastructure.out.persistence;

/** Índices secundarios de la tabla y sus atributos de clave. */
enum SecondaryIndex {
    GSI1("gsi1", Attribute.GSI1_PK, Attribute.GSI1_SK),
    GSI2("gsi2", Attribute.GSI2_PK, Attribute.GSI2_SK);

    private final String indexName;
    private final Attribute partitionKey;
    private final Attribute sortKey;

    SecondaryIndex(String indexName, Attribute partitionKey, Attribute sortKey) {
        this.indexName = indexName;
        this.partitionKey = partitionKey;
        this.sortKey = sortKey;
    }

    String indexName() {
        return indexName;
    }

    Attribute partitionKey() {
        return partitionKey;
    }

    Attribute sortKey() {
        return sortKey;
    }
}
