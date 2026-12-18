package com.cloudogu.ces.dogubuildlib

import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import static org.junit.Assert.*

/**
 * Runs resources/.../coder-delete-workspace.sh against fake coder, make and yq commands.
 * The fake coder answers each delete call with FAKE_DELETE_<n>: "ok" (prints Destroying... and keeps running),
 * "fail" or "conflict" (409 already active). The fake yq prints the next line of the file "statuses".
 */
class CoderDeleteWorkspaceScriptTest {

    static final File SCRIPT = new File("resources/com/cloudogu/ces/dogubuildlib/coder-delete-workspace.sh")

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder()

    File dir
    File bin

    @Before
    void setUp() {
        dir = tmp.getRoot()
        bin = tmp.newFolder("fakebin")
        tmp.newFolder(".bin")
        executable(new File(bin, "coder"), '''#!/bin/sh
case "$1" in
    show)
        if test -n "${FAKE_SHOW_NOT_FOUND:-}"; then
            echo "Resource not found or you do not have access to this resource"
            exit 1
        fi
        ;;
    delete)
        n=$(( $(cat delete_count 2>/dev/null || echo 0) + 1 ))
        echo "${n}" > delete_count
        eval "mode=\\${FAKE_DELETE_${n}:-ok}"
        case "${mode}" in
            ok) echo "Destroying..."; exec sleep 30 ;;
            fail) echo "error: something broke"; exit 1 ;;
            conflict) echo "error: 409 Conflict: A workspace build is already active."; exit 1 ;;
        esac
        ;;
    list)
        echo "[]"
        ;;
esac
''')
        executable(new File(bin, "make"), "#!/bin/sh\n")
        executable(new File(dir, ".bin/yq"), '''#!/bin/sh
cat > /dev/null
head -n 1 statuses
sed -i 1d statuses
''')
    }

    @Test
    void skipsWorkspaceThatDoesNotExist() {
        Map result = run([FAKE_SHOW_NOT_FOUND: "1"])

        assertEquals(result.output, 0, result.exit)
        assertTrue(result.output.contains("does not exist, nothing to delete"))
        assertEquals(0, deleteCalls())
    }

    @Test
    void detachesOnceTheDeletionRuns() {
        Map result = run([:])

        assertEquals(result.output, 0, result.exit)
        assertTrue(result.output.contains("deletion confirmed underway, detaching"))
        assertEquals(1, deleteCalls())
    }

    @Test
    void failsRightAwayWhenTheDeleteFails() {
        long start = System.currentTimeMillis()
        Map result = run([FAKE_DELETE_1: "fail"])

        assertNotEquals(result.output, 0, result.exit)
        assertTrue(result.output.contains("something broke"))
        assertTrue("took ${System.currentTimeMillis() - start} ms", System.currentTimeMillis() - start < 10_000)
        assertEquals(1, deleteCalls())
    }

    @Test
    void succeedsOnConflictWhenTheWorkspaceIsAlreadyBeingDeleted() {
        Map result = run([FAKE_DELETE_1: "conflict"], ["deleting"])

        assertEquals(result.output, 0, result.exit)
        assertTrue(result.output.contains("is already being deleted (deleting)"))
        assertEquals(1, deleteCalls())
    }

    @Test
    void retriesOnConflictOnceTheRunningBuildFinished() {
        Map result = run([FAKE_DELETE_1: "conflict"], ["stopping", "stopping", "stopped"])

        assertEquals(result.output, 0, result.exit)
        assertTrue(result.output.contains("has a running build (stopping), waiting for it to finish"))
        assertTrue(result.output.contains("retrying the delete of coder workspace test-ws (status: stopped)"))
        assertEquals(2, deleteCalls())
    }

    @Test
    void failsWhenTheRetryFails() {
        Map result = run([FAKE_DELETE_1: "conflict", FAKE_DELETE_2: "fail"], ["failed"])

        assertNotEquals(result.output, 0, result.exit)
        assertEquals(2, deleteCalls())
    }

    private Map run(Map<String, String> env, List<String> statuses = []) {
        new File(dir, "statuses").text = statuses.collect { it + "\n" }.join()
        ProcessBuilder pb = new ProcessBuilder("sh", SCRIPT.getAbsolutePath())
                .directory(dir)
                .redirectErrorStream(true)
        pb.environment().put("PATH", "${bin.getAbsolutePath()}:${System.getenv("PATH")}".toString())
        pb.environment().put("CODER_TOKEN", "token")
        pb.environment().put("CODER_WS", "test-ws")
        pb.environment().put("CODER_DELETE_POLL_SECONDS", "0")
        pb.environment().putAll(env)
        Process process = pb.start()
        String output = process.inputStream.text
        return [exit: process.waitFor(), output: output]
    }

    private int deleteCalls() {
        File count = new File(dir, "delete_count")
        return count.exists() ? count.text.trim() as int : 0
    }

    private static void executable(File file, String content) {
        file.text = content
        file.setExecutable(true)
    }
}
