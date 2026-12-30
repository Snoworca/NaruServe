package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A guard in front of files, over real sockets with the request target as the client wrote it. */
// @req SEC-ROUTE-001
public class CoveringMiddlewareSocketTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();
    private final RestApp app = Http.app(new TinyHttpdAdapter(), new RecordingLogger());
    private File root;

    @Before
    public void files() throws Exception {
        root = folder.newFolder("nas");
        for (String name : new String[] {"private", "public", "비공개"}) {
            File dir = new File(root, name);
            dir.mkdir();
            try (OutputStream out = new FileOutputStream(new File(dir, "x.txt"))) {
                out.write("content".getBytes(StandardCharsets.UTF_8));
            }
        }
        app.use("/files/private", (req, res, next) -> res.status(401).end());
        app.use("/files/비공개", (req, res, next) -> res.status(401).end());
    }

    @After
    public void stop() throws Exception {
        app.shutdown(2, TimeUnit.SECONDS);
    }

    private static int status(int port, String target) throws Exception {
        return Http.status(Http.send(port, Http.get(target)));
    }

    // SEC-ROUTE-001 AC-1
    @Test(timeout = 30000)
    public void aStaticMountIsBehindTheGuardInEverySpelling() throws Exception {
        app.staticFiles("/files", root);
        int port = app.listen(0).port();
        for (String path : Arrays.asList("/files/private/x.txt", "/files/%70rivate/x.txt", "/files/privat%65/x.txt",
                "/files/%EB%B9%84%EA%B3%B5%EA%B0%9C/x.txt", "/files/%eb%b9%84%ea%b3%b5%ea%b0%9c/x.txt")) {
            assertEquals(path, 401, status(port, path));
        }
        assertEquals(200, status(port, "/files/public/x.txt"));
        assertEquals(200, status(port, "/files/%70ublic/x.txt"));
    }

    // SEC-ROUTE-001 AC-1 AC-3
    @Test(timeout = 30000)
    public void aWildcardHandlerIsBehindTheGuardInEverySpelling() throws Exception {
        app.get("/files/*path", (req, res) -> {
            File file = root;
            for (String part : req.paramValues("path")) {
                file = new File(file, part);
            }
            boolean inside = file.getCanonicalPath().startsWith(root.getCanonicalPath() + File.separator);
            res.status(inside && file.isFile() ? 200 : 404).end();
        });
        int port = app.listen(0).port();
        for (String path : Arrays.asList("/files/%70rivate/x.txt", "/files//private/x.txt",
                "/files/%EB%B9%84%EA%B3%B5%EA%B0%9C/x.txt")) {
            assertEquals(path, 401, status(port, path));
        }
        for (String path : Arrays.asList("/files/public/../private/x.txt", "/files/public/%2e%2e/private/x.txt",
                "/files/..%2Fnas/private/x.txt", "/files/private%2Fx.txt", "/files/%2e/private/x.txt")) {
            assertEquals(path, 400, status(port, path));
        }
        assertEquals(200, status(port, "/files/public/x.txt"));
        assertEquals(200, status(port, "/files//public/./x.txt"));
    }
}
