package net.gofferje.takx.matrix.share;

import gov.tak.api.comms.commo.IContactManager;
import gov.tak.api.cot.ICotEventReceiver;
import gov.tak.api.cot.event.CotEvent;
import gov.tak.api.cot.importer.ImportResult;
import gov.takx.api.mapobject.IMapObjectManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"PMD.UnitTestContainsTooManyAsserts", "PMD.AvoidDuplicateLiterals"})
class MapCotImportServiceTest
{
    private static final String COT = "<event version=\"2.0\" uid=\"map-1\" type=\"a-f-G\" "
        + "time=\"2026-12-27T10:00:00.000Z\" start=\"2026-12-27T10:00:00.000Z\" "
        + "stale=\"2026-12-27T10:10:00.000Z\" how=\"h-e\">"
        + "<point lat=\"60.169857\" lon=\"24.938379\" hae=\"0\" ce=\"10\" le=\"10\"/>"
        + "<detail><contact callsign=\"ALPHA\" endpoint=\"*:-1:stcp\"/>"
        + "<remarks>original</remarks><link url=\"https://example.invalid\"/></detail></event>";

    @Test
    void explicitImportPrunesAttributesAndDispatchesOnlyInternally() throws Exception
    {
        ICotEventReceiver receiver = mock(ICotEventReceiver.class);
        IMapObjectManager mapObjects = mock(IMapObjectManager.class);
        IContactManager contacts = mock(IContactManager.class);
        when(receiver.cotEventReceived(any())).thenReturn(CompletableFuture.completedFuture(ImportResult.SUCCESS));
        try (MapCotImportService service = new MapCotImportService(receiver, mapObjects, contacts))
        {
            MapCotImportService.Outcome outcome = service.importNow(
                COT, "@bob:gofferje.net", "Bob", "@alice:gofferje.net");
            assertThat(outcome.imported()).isTrue();
            assertThat(outcome.uid()).isEqualTo("map-1");
            ArgumentCaptor<CotEvent> captor = ArgumentCaptor.forClass(CotEvent.class);
            verify(receiver).cotEventReceived(captor.capture());
            CotEvent sent = captor.getValue();
            assertThat(sent.getUID()).isEqualTo("map-1");
            assertThat(sent.getDetail().getChildren().stream()
                .map(child -> child.getElementName()).toList())
                .contains("remarks", "contact")
                .doesNotContain("link");
            assertThat(sent.getDetail().getFirstChildByName("contact").hasAttribute("endpoint"))
                .isFalse();
            assertThat(sent.getDetail().getFirstChildByName("remarks").getInnerText())
                .startsWith("Shared by Bob (@bob:gofferje.net) over Matrix\noriginal");
        }
    }

    @Test
    void ownMapItemThatWasRemovedStillReturnsItsSharedPosition()
    {
        ICotEventReceiver receiver = mock(ICotEventReceiver.class);
        IMapObjectManager mapObjects = mock(IMapObjectManager.class);
        IContactManager contacts = mock(IContactManager.class);
        try (MapCotImportService service = new MapCotImportService(receiver, mapObjects, contacts))
        {
            MapCotImportService.Outcome outcome = service.showOwnNow(COT);
            assertThat(outcome.imported()).isFalse();
            assertThat(outcome.latitude()).isEqualTo(60.169857);
            assertThat(outcome.longitude()).isEqualTo(24.938379);
            assertThat(outcome.message()).contains("showing its shared position");
        }
    }

    @Test
    void importRejectsOtherServerAndInvalidMarkup()
    {
        ICotEventReceiver receiver = mock(ICotEventReceiver.class);
        IMapObjectManager mapObjects = mock(IMapObjectManager.class);
        IContactManager contacts = mock(IContactManager.class);
        try (MapCotImportService service = new MapCotImportService(receiver, mapObjects, contacts))
        {
            MapCotImportService.Outcome otherServer = service.importNow(
                COT, "@bob:other.net", "Bob", "@alice:gofferje.net");
            assertThat(otherServer.imported()).isFalse();
            assertThat(otherServer.message()).isEqualTo("Map items come in only from people on this server.");
            MapCotImportService.Outcome markup = service.importNow(
                "<!DOCTYPE event><event/>", "@bob:gofferje.net", "Bob", "@alice:gofferje.net");
            assertThat(markup.imported()).isFalse();
            when(receiver.cotEventReceived(any())).thenReturn(
                CompletableFuture.completedFuture(ImportResult.SUCCESS));
            MapCotImportService.Outcome override = service.importNow(
                COT, "@bob:other.net", "Bob", "@alice:gofferje.net", true);
            assertThat(override.imported()).isTrue();
        }
    }
}
