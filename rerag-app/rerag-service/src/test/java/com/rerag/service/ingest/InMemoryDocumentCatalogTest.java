package com.rerag.service.ingest;

class InMemoryDocumentCatalogTest extends DocumentCatalogContract {

    private final InMemoryDocumentCatalog catalog = new InMemoryDocumentCatalog();

    @Override
    protected DocumentCatalog catalog() {
        return catalog;
    }
}
