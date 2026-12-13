import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.*;

class KumaOnlineTest {
    @Test
    @EnabledIfSystemProperty(named = "finassist.test.kuma", matches = "true")
    void hostedKumaGeneratesCaseAndSavesJudgeReport() throws Exception {
        requireCredential("KUMA_API_KEY");
        requireCredential("OPENAI_API_KEY");

        Path target = Files.createDirectories(Path.of("target").toAbsolutePath());
        Path results = Files.createTempDirectory(target, "kuma-live-");
        Path log = results.resolve("evaluation.log");
        String image = System.getProperty("finassist.test.image", "finassist-eval");
        Process process = new ProcessBuilder("docker", "run", "--rm",
            "-e", "KUMA_API_KEY", "-e", "OPENAI_API_KEY", "-e", "OPENAI_MODEL",
            "-e", "KUMA_MAX_STEPS=2",
            "--mount", "type=bind,source=" + results + ",target=/results",
            image)
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();

        try {
            assertTrue(process.waitFor(10, TimeUnit.MINUTES), "Hosted run timed out. See " + log);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }

        String output = Files.readString(log);
        assertEquals(0, process.exitValue(), output);
        assertTrue(output.contains("Run state: report_ready"), output);
        String reportName = output.lines().filter(line -> line.startsWith("Report: "))
            .map(line -> line.substring("Report: ".length()).trim()).findFirst().orElseThrow();
        assertEquals(Path.of(reportName).getFileName().toString(), reportName);
        JSONObject report = new JSONObject(Files.readString(results.resolve(reportName)));
        String runId = report.getString("run_id");
        assertTrue(Files.isRegularFile(results.resolve(runId + "-case.json")));
        assertFalse(report.getString("status").isBlank());
    }

    private static void requireCredential(String name) {
        String value = System.getenv(name);
        assertTrue(value != null && !value.isBlank(), "Set " + name + " for the hosted test");
    }
}
