package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.TransferRoutes;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Paced and reported transfers over a socket: every kind of answer and both kinds of upload. */
public class TransferSocketTest {

    @Rule
    public final TemporaryFolder dir = new TemporaryFolder();

    // FR-HTTP-040 AC-1, FR-HTTP-040 AC-2, FR-HTTP-040 AC-4, FR-HTTP-040 AC-7, FR-HTTP-040 AC-9
    @Test(timeout = 120000)
    public void FR_HTTP_040_AC1_AC4_AC7_everyTransferIsLimitedReportedAndOtherwiseTheSame() throws Exception {
        RecordingLogger log = new RecordingLogger();
        RestApp app = Http.app(new TinyHttpdAdapter(), log);
        TransferRoutes routes = new TransferRoutes(dir.getRoot());
        routes.define(app);
        TransferRoutes.Client client = TransferRoutes.http(app.listen(0).port());
        try {
            routes.exercise(client);
            routes.exerciseUploads(client);
            routes.verify();
        } finally {
            app.shutdown(5, TimeUnit.SECONDS);
        }
        assertEquals(log.lines.toString(), 0, log.count("ERROR"));
    }
}
