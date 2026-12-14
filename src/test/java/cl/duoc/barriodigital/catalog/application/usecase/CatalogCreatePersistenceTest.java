package cl.duoc.barriodigital.catalog.application.usecase;

import cl.duoc.barriodigital.catalog.infrastructure.config.ClockConfig;
import cl.duoc.barriodigital.catalog.domain.ProcedureType;
import cl.duoc.barriodigital.catalog.adapter.out.messaging.AuditEventFactory;
import cl.duoc.barriodigital.catalog.adapter.out.messaging.AuditOutboxRecorder;
import cl.duoc.barriodigital.catalog.adapter.out.persistence.ProcedureTypeRepository;
import cl.duoc.barriodigital.catalog.adapter.in.web.dto.CreateProcedureRequest;
import cl.duoc.barriodigital.catalog.adapter.in.web.dto.ProcedureView;
import cl.duoc.barriodigital.catalog.adapter.in.web.dto.UpdateProcedureRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * H2 de verdad: el segundo insert del mismo código responde 409 y deja la fila original.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.ANY)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CatalogService.class, ClockConfig.class, AuditEventFactory.class})
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.globally_quoted_identifiers=true"
})
class CatalogCreatePersistenceTest {

    @Autowired
    CatalogService service;

    @Autowired
    ProcedureTypeRepository repository;

    @MockitoBean
    AuditOutboxRecorder auditOutbox;

    @BeforeEach
    void limpiar() {
        repository.deleteAll();
    }

    @Test
    void unaColisionNoSobrescribeLaFilaYElGetMuestraLaOriginal() {
        service.create(new CreateProcedureRequest("semaforo", "Semáforo original", true, null), "Admin");

        ProcedureType repetido = new ProcedureType(
                "semaforo",
                "Nombre nuevo",
                false,
                null,
                LocalDate.now(ZoneOffset.UTC)
        );
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.insertOnly(repetido));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());

        List<ProcedureView> listed = service.listProcedures();
        assertEquals(List.of("semaforo"), listed.stream().map(ProcedureView::value).toList());
        assertEquals("Semáforo original", listed.get(0).label());
        assertTrue(listed.get(0).active());
        assertNull(listed.get(0).slaBusinessDays());
    }

    @Test
    void altaYEdicionDelPlazoPersistenYSinPlazoQuedaNull() {
        service.create(new CreateProcedureRequest("bache", "Bache", true, 5), "Admin");
        assertEquals(5, service.listProcedures().get(0).slaBusinessDays());

        service.update("bache", new UpdateProcedureRequest("Bache", true, null, 10, null), "Admin");
        assertEquals(10, repository.findById("bache").orElseThrow().getSlaBusinessDays());

        service.update("bache", new UpdateProcedureRequest("Bache", true, null, null, null), "Admin");
        assertNull(repository.findById("bache").orElseThrow().getSlaBusinessDays());
        assertNull(service.listProcedures().get(0).slaBusinessDays());
    }
}
